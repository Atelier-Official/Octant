#!/usr/bin/env python3
"""参考内容包门禁：离线 lint/simulate、配方与资产清单校验、真实加载日志校验。

默认对 `examples/reference-pack` 执行：
  1. `octant-lint.py lint --strict --json`：0 ERROR / 0 WARNING；lint 同时覆盖
     recipes/*.yml 与 resourcepack/manifest.yml 及其资源包文件（10 个配置文件、
     5 条配方、5 件资产）；
  2. 7 个技能（三职业各 E/Q + 1 个 `timeline` 演出演示 `astral/resonance`）的 `simulate --json` 数值、事件、时间线、分支与失败码断言；
  3. 3 条动画时间线的 `--animation-step 5` 采样断言；
  4. `recipes/reference.yml` 配方结构、金额/概率/品质、与资产清单的交叉引用；
  5. `resourcepack/manifest.yml` v1 清单、5 件资产的三条派生路径、JSON 模型引用、
     PNG 画布/色彩类型/透明像素/单图与整包预算、孤儿贴图检查；
  6. 同一请求重复 simulate 的确定性。

`--self-test` 先跑基线，再对临时副本注入负样本（清单/配方/PNG/技能/动画变异，
以及 octant-lint 对坏配方/坏清单/坏贴图的独立拒绝），要求每例都被真实拒绝。
`--logs` 校验真实四端启动日志（可选，配合 `--expected N`）。

配方与资产清单的 YAML 由本脚本内置的严格块式子集解析器读取（纯标准库，不引入
PyYAML）；只支持块映射/块列表/标量，不支持 flow/锚点/多文档/块标量，超出子集直接报错。
技能/时间线/模块配置/配方/资产清单的 YAML 由 SnakeYAML（octant-lint）与内置解析器
各自独立校验，两份实现互为对照。
"""

from __future__ import annotations

import argparse
import copy
import json
import pathlib
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib

import verify_common as common

PACK = "reference-pack"
EXPECTED_SKILLS = [
    "warden/cleave",
    "warden/oathwall",
    "astral/starfire",
    "astral/meteor",
    "astral/resonance",
    "ranger/pierce",
    "ranger/thornvolley",
]
EXPECTED_ANIMATIONS = ["warden_bulwark", "astral_meteor", "ranger_volley"]
EXPECTED_ITEMS = ["warden_blade", "astral_focus", "ranger_bow", "field_salve", "star_essence"]
EXPECTED_TEXTURE_SIZES = {
    "warden_blade": 32,
    "astral_focus": 32,
    "ranger_bow": 32,
    "field_salve": 16,
    "star_essence": 16,
}
MAX_TEXTURE_BYTES = 65536
MAX_PACK_BYTES = 8388608
ALLOWED_RARITIES = {"common", "uncommon", "rare", "epic", "legendary"}
ASSET_ID_RE = re.compile(r"^([a-z0-9_.-]{1,64}):([a-z][a-z0-9_]{0,63})$")
RECIPE_ITEM_RE = re.compile(r"^[a-z0-9_.-]{1,64}:[A-Za-z0-9_.:/-]{1,128}$")
DURATION_RE = re.compile(r"^\d+(ms|s|m|h|t|d)$")


class YamlError(ValueError):
    pass


class _Tok:
    __slots__ = ("indent", "content", "line")

    def __init__(self, indent: int, content: str, line: int):
        self.indent = indent
        self.content = content
        self.line = line


def _strip_comment(line: str, lineno: int) -> str:
    out = []
    quote = None
    i = 0
    while i < len(line):
        ch = line[i]
        if quote:
            out.append(ch)
            if ch == "\\" and quote == '"' and i + 1 < len(line):
                out.append(line[i + 1])
                i += 2
                continue
            if ch == quote:
                quote = None
        else:
            if ch in "'\"":
                quote = ch
                out.append(ch)
            elif ch == "#" and (i == 0 or line[i - 1].isspace()):
                break
            else:
                out.append(ch)
        i += 1
    if quote:
        raise YamlError(f"line {lineno}: unterminated quote")
    return "".join(out).rstrip()


def _tokens(text: str):
    toks = []
    for lineno, raw in enumerate(text.replace("\r\n", "\n").replace("\r", "\n").split("\n"), 1):
        if "\t" in raw[: len(raw) - len(raw.lstrip())]:
            raise YamlError(f"line {lineno}: tab indentation is not supported")
        cleaned = _strip_comment(raw, lineno)
        if not cleaned.strip():
            continue
        stripped = cleaned.lstrip(" ")
        indent = len(cleaned) - len(stripped)
        if stripped in ("---", "..."):
            raise YamlError(f"line {lineno}: multi-document markers are not supported")
        toks.append(_Tok(indent, stripped, lineno))
    return toks


def _split_mapping(text: str, lineno: int):
    quote = None
    for i, ch in enumerate(text):
        if quote:
            if ch == "\\" and quote == '"':
                continue
            if ch == quote:
                quote = None
            continue
        if ch in "'\"":
            quote = ch
        elif ch == ":" and (i + 1 == len(text) or text[i + 1] == " "):
            key = text[:i].strip()
            value = text[i + 1:].strip()
            if not key:
                raise YamlError(f"line {lineno}: empty mapping key")
            if key[0] in "{}[]&*!|>%@`":
                raise YamlError(f"line {lineno}: unsupported YAML construct in key {key!r}")
            return key, value
    raise YamlError(f"line {lineno}: expected 'key: value'")


def _scalar(text: str, lineno: int):
    if text == "":
        return None
    if text[0] in "{[]}&*!|>%@`":
        raise YamlError(f"line {lineno}: flow/anchored/block scalars are not supported: {text!r}")
    if text.startswith('"'):
        if len(text) < 2 or not text.endswith('"'):
            raise YamlError(f"line {lineno}: unterminated double-quoted string")
        try:
            return json.loads(text)
        except json.JSONDecodeError as exc:
            raise YamlError(f"line {lineno}: invalid double-quoted string: {exc}") from None
    if text.startswith("'"):
        if len(text) < 2 or not text.endswith("'"):
            raise YamlError(f"line {lineno}: unterminated single-quoted string")
        return text[1:-1].replace("''", "'")
    if text in ("true", "True", "TRUE"):
        return True
    if text in ("false", "False", "FALSE"):
        return False
    if text in ("null", "Null", "NULL", "~"):
        return None
    if re.fullmatch(r"-?\d+", text):
        return int(text)
    if re.fullmatch(r"-?\d+\.\d+", text):
        return float(text)
    if re.search(r":\s", text):
        raise YamlError(f"line {lineno}: unquoted colon-space in scalar {text!r}")
    return text


class _Parser:
    def __init__(self, toks):
        self.toks = toks
        self.pos = 0

    def _peek(self):
        return self.toks[self.pos] if self.pos < len(self.toks) else None

    def parse(self):
        if not self.toks:
            raise YamlError("empty YAML document")
        value = self._block(self.toks[0].indent)
        if self.pos != len(self.toks):
            tok = self.toks[self.pos]
            raise YamlError(f"line {tok.line}: unexpected content or indentation")
        return value

    def _block(self, indent: int):
        tok = self._peek()
        if tok is None or tok.indent != indent:
            raise YamlError(f"line {tok.line if tok else 0}: expected block at indent {indent}")
        if tok.content == "-" or tok.content.startswith("- "):
            return self._list(indent)
        return self._map(indent)

    def _map(self, indent: int, initial=None):
        result = {}
        if initial is not None:
            key, value, lineno = initial
            result[key] = value
            lineno_first = lineno
        else:
            lineno_first = self._peek().line
        while True:
            tok = self._peek()
            if tok is None or tok.indent < indent:
                break
            if tok.indent > indent:
                raise YamlError(f"line {tok.line}: unexpected extra indentation")
            if tok.content == "-" or tok.content.startswith("- "):
                break
            key, raw = _split_mapping(tok.content, tok.line)
            if key in result:
                raise YamlError(f"line {tok.line}: duplicate key {key!r}")
            if raw == "":
                self.pos += 1
                nxt = self._peek()
                if nxt is None or nxt.indent <= indent:
                    raise YamlError(f"line {tok.line}: key {key!r} has no value")
                result[key] = self._block(nxt.indent)
            else:
                result[key] = _scalar(raw, tok.line)
                self.pos += 1
        return result

    def _list(self, indent: int):
        result = []
        while True:
            tok = self._peek()
            if tok is None or tok.indent < indent:
                break
            if tok.indent > indent:
                raise YamlError(f"line {tok.line}: unexpected extra indentation in list")
            if not (tok.content == "-" or tok.content.startswith("- ")):
                break
            rest = tok.content[1:].strip()
            if rest == "":
                self.pos += 1
                nxt = self._peek()
                if nxt is None or nxt.indent <= indent:
                    raise YamlError(f"line {tok.line}: empty list item")
                result.append(self._block(nxt.indent))
                continue
            first = None
            try:
                key, raw = _split_mapping(rest, tok.line)
            except YamlError:
                key = None
            if key is not None:
                self.pos += 1
                nxt = self._peek()
                if raw == "":
                    if nxt is None or nxt.indent <= indent:
                        raise YamlError(f"line {tok.line}: list mapping key {key!r} has no value")
                    first_val = self._block(nxt.indent)
                else:
                    first_val = _scalar(raw, tok.line)
                item = {key: first_val}
                nxt = self._peek()
                if nxt is not None and nxt.indent > indent:
                    continuation = self._map(nxt.indent)
                    for ck, cv in continuation.items():
                        if ck in item:
                            raise YamlError(f"line {tok.line}: duplicate key {ck!r} in list item")
                        item[ck] = cv
                result.append(item)
            else:
                self.pos += 1
                result.append(_scalar(rest, tok.line))
                nxt = self._peek()
                if nxt is not None and nxt.indent > indent:
                    raise YamlError(f"line {nxt.line}: scalar list item cannot have children")
        return result


def load_yaml_subset(path: pathlib.Path):
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise YamlError(f"cannot read {path.name}: {exc}") from None
    return _Parser(_tokens(text)).parse()


class Checker:
    def __init__(self):
        self.checks = 0
        self.failures: list[str] = []

    def check(self, cond: bool, message: str) -> bool:
        self.checks += 1
        if not cond:
            self.failures.append(message)
        return bool(cond)

    def eq(self, actual, expected, message: str) -> bool:
        return self.check(actual == expected, f"{message}: got {actual!r}, expected {expected!r}")

    def near(self, actual, expected, message: str, tol: float = 1e-6) -> bool:
        ok = isinstance(actual, (int, float)) and not isinstance(actual, bool) and abs(actual - expected) <= tol
        return self.check(ok, f"{message}: got {actual!r}, expected {expected!r}")


# ---------------------------------------------------------------- YAML data validators


def validate_manifest_data(data, errors: list[str]) -> list[str]:
    if not isinstance(data, dict):
        errors.append("manifest: root must be a mapping")
        return []
    allowed = {"schema-version", "manifest", "title", "items"}
    extra = sorted(set(data) - allowed)
    if extra:
        errors.append(f"manifest: unknown top-level keys {extra}")
    if data.get("schema-version") != 1 or isinstance(data.get("schema-version"), bool):
        errors.append("manifest: schema-version must be integer 1")
    mid = data.get("manifest")
    if not isinstance(mid, str) or not re.fullmatch(r"[a-z0-9_.-]{1,64}", mid):
        errors.append(f"manifest: invalid manifest id {mid!r}")
    title = data.get("title")
    if not isinstance(title, str) or not title.strip() or len(title.strip()) > 128:
        errors.append("manifest: title must be non-empty and <=128 chars")
    items = data.get("items")
    if not isinstance(items, list) or not items:
        errors.append("manifest: items must be a non-empty list")
        return []
    ids = []
    seen = set()
    for idx, item in enumerate(items):
        where = f"manifest.items[{idx}]"
        if not isinstance(item, dict):
            errors.append(f"{where}: must be a mapping")
            continue
        extra_item = sorted(set(item) - {"id", "display-name", "rarity"})
        if extra_item:
            errors.append(f"{where}: unknown keys {extra_item}")
        missing = [k for k in ("id", "display-name", "rarity") if k not in item]
        if missing:
            errors.append(f"{where}: missing keys {missing}")
            continue
        aid = item["id"]
        m = ASSET_ID_RE.fullmatch(aid) if isinstance(aid, str) else None
        if not m:
            errors.append(f"{where}.id: invalid asset id {aid!r}")
        else:
            if aid in seen:
                errors.append(f"{where}.id: duplicate asset id {aid}")
            seen.add(aid)
            ids.append(aid)
        name = item["display-name"]
        if not isinstance(name, str) or not name.strip() or len(name.strip()) > 64:
            errors.append(f"{where}.display-name: must be non-empty and <=64 chars")
        rarity = item["rarity"]
        if not isinstance(rarity, str) or rarity.strip().lower() not in ALLOWED_RARITIES:
            errors.append(f"{where}.rarity: invalid rarity {rarity!r}")
    return ids


def _parse_png(data: bytes):
    """返回 (width, height, bit_depth, color_type, rgba_alpha_stats)；只接受标准结构。"""
    if len(data) < 33 or data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("invalid PNG signature or truncated file")
    pos = 8
    ihdr = None
    idat = bytearray()
    seen_iend = False
    first = True
    while pos < len(data):
        if pos + 8 > len(data):
            raise ValueError("truncated chunk header")
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        tag = data[pos + 4:pos + 8]
        if pos + 12 + length > len(data):
            raise ValueError(f"chunk {tag!r} length out of bounds")
        body = data[pos + 8:pos + 8 + length]
        crc = struct.unpack(">I", data[pos + 8 + length:pos + 12 + length])[0]
        if zlib.crc32(tag + body) & 0xFFFFFFFF != crc:
            raise ValueError(f"chunk {tag!r} CRC mismatch")
        if first and tag != b"IHDR":
            raise ValueError("first chunk must be IHDR")
        first = False
        if tag == b"IHDR":
            if length != 13:
                raise ValueError("IHDR length must be 13")
            ihdr = struct.unpack(">IIBBBBB", body)
        elif tag == b"IDAT":
            idat.extend(body)
        elif tag == b"IEND":
            if length != 0:
                raise ValueError("IEND must be empty")
            seen_iend = True
            pos += 12
            break
        pos += 12 + length
    if ihdr is None or not seen_iend:
        raise ValueError("missing IHDR or IEND")
    if pos != len(data):
        raise ValueError("trailing bytes after IEND")
    width, height, bit_depth, color_type, compression, filter_method, interlace = ihdr
    if width == 0 or height == 0 or width > 4096 or height > 4096:
        raise ValueError(f"invalid canvas {width}x{height}")
    if bit_depth != 8 or color_type != 6 or compression != 0 or filter_method != 0 or interlace != 0:
        raise ValueError(f"unsupported PNG format depth={bit_depth} color={color_type}")
    try:
        raw = zlib.decompress(bytes(idat))
    except zlib.error as exc:
        raise ValueError(f"IDAT decompress failed: {exc}") from None
    row_len = 1 + width * 4
    if len(raw) != row_len * height:
        raise ValueError("decompressed pixel payload size mismatch")
    transparent = 0
    opaque = 0
    partial = 0
    for y in range(height):
        row = raw[y * row_len:(y + 1) * row_len]
        if row[0] != 0:
            raise ValueError(f"row {y} filter {row[0]} unsupported (placeholder textures must use filter 0)")
        for x in range(width):
            alpha = row[1 + x * 4 + 3]
            if alpha == 0:
                transparent += 1
            elif alpha == 255:
                opaque += 1
            else:
                partial += 1
    return width, height, bit_depth, color_type, (transparent, opaque, partial, width * height)


def validate_resourcepack(root: pathlib.Path, manifest_items: list[str], errors: list[str],
                          max_texture_bytes: int = MAX_TEXTURE_BYTES, max_pack_bytes: int = MAX_PACK_BYTES) -> dict:
    stats = {"files": 0, "bytes": 0, "textures": 0, "minTexture": 10**9, "maxTexture": 0,
             "transparentPixels": 0, "opaquePixels": 0}
    pack_root = root / "resourcepack"
    assets_root = pack_root / "assets"
    if not pack_root.is_dir():
        errors.append("resourcepack: directory missing")
        return stats
    all_files = [p for p in pack_root.rglob("*") if p.is_file()]
    pack_bytes = sum(p.stat().st_size for p in all_files)
    stats["files"] = len(all_files)
    stats["bytes"] = pack_bytes
    if pack_bytes > max_pack_bytes:
        errors.append(f"resourcepack: PACK_TOO_LARGE bytes={pack_bytes} max={max_pack_bytes}")
    elif pack_bytes * 100 >= max_pack_bytes * 80:
        errors.append(f"resourcepack: PACK_NEAR_BUDGET bytes={pack_bytes} max={max_pack_bytes}")
    mcmeta = pack_root / "pack.mcmeta"
    if not mcmeta.is_file():
        errors.append("resourcepack: pack.mcmeta missing")
    else:
        try:
            meta = json.loads(mcmeta.read_text(encoding="utf-8"))
            pack = meta.get("pack") if isinstance(meta, dict) else None
            if not isinstance(pack, dict):
                errors.append("resourcepack/pack.mcmeta: missing pack object")
            else:
                if pack.get("min_format") != [75, 0] or pack.get("max_format") != 99:
                    errors.append("resourcepack/pack.mcmeta: expected min_format [75,0] and max_format 99")
                if not isinstance(pack.get("description"), str) or not pack["description"].strip():
                    errors.append("resourcepack/pack.mcmeta: description must be non-empty")
        except (OSError, json.JSONDecodeError) as exc:
            errors.append(f"resourcepack/pack.mcmeta: invalid JSON: {exc}")
    expected_files = set()
    for aid in manifest_items:
        m = ASSET_ID_RE.fullmatch(aid)
        if not m:
            continue
        ns, path = m.groups()
        item_rel = f"assets/{ns}/items/{path}.json"
        model_rel = f"assets/{ns}/models/item/{path}.json"
        tex_rel = f"assets/{ns}/textures/item/{path}.png"
        expected_files.update({item_rel, model_rel, tex_rel})
        item_file = pack_root / item_rel
        model_file = pack_root / model_rel
        tex_file = pack_root / tex_rel
        if not item_file.is_file():
            errors.append(f"resourcepack: MISSING_ITEM_DEFINITION {item_rel}")
        else:
            try:
                obj = json.loads(item_file.read_text(encoding="utf-8"))
                model = obj.get("model") if isinstance(obj, dict) else None
                if not (isinstance(model, dict) and model.get("type") == "minecraft:model"
                        and model.get("model") == f"{ns}:item/{path}"):
                    errors.append(f"resourcepack: {item_rel} must reference {ns}:item/{path}")
            except (OSError, json.JSONDecodeError) as exc:
                errors.append(f"resourcepack: {item_rel} invalid JSON: {exc}")
        if not model_file.is_file():
            errors.append(f"resourcepack: MISSING_MODEL {model_rel}")
        else:
            try:
                obj = json.loads(model_file.read_text(encoding="utf-8"))
                textures = obj.get("textures") if isinstance(obj, dict) else None
                if not (isinstance(obj, dict) and obj.get("parent") == "minecraft:item/generated"
                        and isinstance(textures, dict) and textures.get("layer0") == f"{ns}:item/{path}"):
                    errors.append(f"resourcepack: {model_rel} must be generated model with layer0 {ns}:item/{path}")
            except (OSError, json.JSONDecodeError) as exc:
                errors.append(f"resourcepack: {model_rel} invalid JSON: {exc}")
        if not tex_file.is_file():
            errors.append(f"resourcepack: MISSING_TEXTURE {tex_rel}")
            continue
        stats["textures"] += 1
        data = tex_file.read_bytes()
        size = len(data)
        stats["minTexture"] = min(stats["minTexture"], size)
        stats["maxTexture"] = max(stats["maxTexture"], size)
        if size > max_texture_bytes:
            errors.append(f"resourcepack: TEXTURE_TOO_LARGE {tex_rel} bytes={size} max={max_texture_bytes}")
            continue
        try:
            width, height, depth, ctype, alpha = _parse_png(data)
        except ValueError as exc:
            errors.append(f"resourcepack: TEXTURE_INVALID_PNG {tex_rel}: {exc}")
            continue
        if width != height or width not in (16, 32, 64):
            errors.append(f"resourcepack: TEXTURE_CANVAS_SIZE {tex_rel} {width}x{height}")
        expected_size = EXPECTED_TEXTURE_SIZES.get(path)
        if expected_size is not None and width != expected_size:
            errors.append(f"resourcepack: {tex_rel} expected {expected_size}x{expected_size}, got {width}x{height}")
        if ctype not in (2, 3, 4, 6):
            errors.append(f"resourcepack: TEXTURE_COLOR_TYPE {tex_rel} color_type={ctype}")
        if ctype != 6:
            errors.append(f"resourcepack: {tex_rel} placeholder must be RGBA color_type=6")
        transparent, opaque, partial, total = alpha
        stats["transparentPixels"] += transparent
        stats["opaquePixels"] += opaque
        if transparent == 0 or opaque == 0:
            errors.append(f"resourcepack: {tex_rel} must contain both transparent and opaque pixels "
                          f"(transparent={transparent}, opaque={opaque})")
        if transparent * 100 < total * 25:
            errors.append(f"resourcepack: {tex_rel} transparent area below 25% ({transparent}/{total})")
    actual_assets = set()
    if assets_root.is_dir():
        for p in assets_root.rglob("*"):
            if p.is_file():
                actual_assets.add(p.relative_to(pack_root).as_posix())
    for rel in sorted(actual_assets - expected_files):
        if rel.startswith("assets/") and "/textures/" in rel and rel.endswith(".png"):
            errors.append(f"resourcepack: ORPHAN_TEXTURE {rel}")
        else:
            errors.append(f"resourcepack: unexpected asset file {rel}")
    for rel in sorted(expected_files - actual_assets):
        if rel.endswith(".png") and not (pack_root / rel).is_file():
            continue
        if not (pack_root / rel).is_file():
            errors.append(f"resourcepack: unexpected missing asset {rel}")
    return stats


def validate_recipes_data(data, manifest_ids: list[str], errors: list[str]) -> dict:
    stats = {"recipes": 0, "byStation": {}}
    if not isinstance(data, dict):
        errors.append("recipes: root must be a mapping")
        return stats
    allowed_top = {"schema-version", "module", "namespace", "recipes"}
    extra = sorted(set(data) - allowed_top)
    if extra:
        errors.append(f"recipes: unknown top-level keys {extra}")
    if data.get("schema-version") != 1 or isinstance(data.get("schema-version"), bool):
        errors.append("recipes: schema-version must be integer 1")
    if data.get("module") != "craft":
        errors.append("recipes: module must be craft")
    ns = data.get("namespace")
    if not isinstance(ns, str) or not re.fullmatch(r"[a-z0-9_.-]{1,64}", ns):
        errors.append(f"recipes: invalid namespace {ns!r}")
        ns = "reference"
    recipes = data.get("recipes")
    if not isinstance(recipes, dict) or not recipes:
        errors.append("recipes: recipes must be a non-empty mapping")
        return stats
    manifest_set = set(manifest_ids)
    outputs_seen = set()
    allowed_recipe = {"station", "duration", "duration-ticks", "ingredients", "results", "required-level",
                      "permission", "fee", "success-chance", "experience", "quality", "quality-results"}

    def check_item_list(value, where: str, role: str):
        if not isinstance(value, list) or not value:
            errors.append(f"{where}: {role} must be a non-empty list")
            return
        for i, entry in enumerate(value):
            at = f"{where}.{role}[{i}]"
            if isinstance(entry, str):
                item, amount = entry, 1
            elif isinstance(entry, dict):
                extra_e = sorted(set(entry) - {"item", "amount"})
                if extra_e:
                    errors.append(f"{at}: unknown keys {extra_e}")
                item = entry.get("item")
                amount = entry.get("amount", 1)
            else:
                errors.append(f"{at}: must be string or mapping")
                continue
            if not isinstance(item, str) or not RECIPE_ITEM_RE.fullmatch(item):
                errors.append(f"{at}: invalid item id {item!r}")
            if not isinstance(amount, int) or isinstance(amount, bool) or amount < 1:
                errors.append(f"{at}: amount must be integer >=1, got {amount!r}")
            if isinstance(item, str) and item.startswith("reference:") and item not in manifest_set:
                errors.append(f"{at}: item {item} not declared in asset manifest")
            if role == "results" and isinstance(item, str) and item.startswith("reference:"):
                outputs_seen.add(item)

    for raw_key, body in recipes.items():
        rid = raw_key if ":" in raw_key else f"{ns}:{raw_key}"
        where = f"recipes.{raw_key}"
        if not isinstance(raw_key, str) or not RECIPE_ITEM_RE.fullmatch(rid):
            errors.append(f"{where}: invalid recipe id {rid!r}")
            continue
        if not isinstance(body, dict):
            errors.append(f"{where}: recipe body must be a mapping")
            continue
        stats["recipes"] += 1
        extra_r = sorted(set(body) - allowed_recipe)
        if extra_r:
            errors.append(f"{where}: unknown keys {extra_r}")
        station = body.get("station")
        if not isinstance(station, str) or not RECIPE_ITEM_RE.fullmatch(station):
            errors.append(f"{where}.station: invalid station {station!r}")
        else:
            stats["byStation"][station] = stats["byStation"].get(station, 0) + 1
        if "duration" in body and "duration-ticks" in body:
            errors.append(f"{where}: duration and duration-ticks are mutually exclusive")
        if "duration" in body:
            if not isinstance(body["duration"], str) or not DURATION_RE.fullmatch(body["duration"]):
                errors.append(f"{where}.duration: invalid duration {body['duration']!r}")
        if "duration-ticks" in body:
            dt = body["duration-ticks"]
            if not isinstance(dt, int) or isinstance(dt, bool) or dt < 0:
                errors.append(f"{where}.duration-ticks: must be non-negative integer")
        check_item_list(body.get("ingredients"), where, "ingredients")
        check_item_list(body.get("results"), where, "results")
        required_level = body.get("required-level", 0)
        if not isinstance(required_level, int) or isinstance(required_level, bool) or required_level < 0:
            errors.append(f"{where}.required-level: must be non-negative integer")
        if "permission" in body and (not isinstance(body["permission"], str) or not body["permission"].strip()):
            errors.append(f"{where}.permission: must be non-empty string")
        fee = body.get("fee", 0)
        if not isinstance(fee, (int, float)) or isinstance(fee, bool) or fee != 0:
            errors.append(f"{where}.fee: FeeJournal unsupported, reference recipes must set fee 0, got {fee!r}")
        chance = body.get("success-chance", 1.0)
        if not isinstance(chance, (int, float)) or isinstance(chance, bool) or not (0 <= chance <= 1):
            errors.append(f"{where}.success-chance: must be within 0..1, got {chance!r}")
        exp = body.get("experience", 0)
        if not isinstance(exp, int) or isinstance(exp, bool) or exp < 0:
            errors.append(f"{where}.experience: must be non-negative integer")
        quality = body.get("quality")
        quality_keys = set()
        if quality is not None:
            if not isinstance(quality, dict) or not quality:
                errors.append(f"{where}.quality: must be a non-empty mapping")
            else:
                total_weight = 0.0
                for qk, qv in quality.items():
                    quality_keys.add(qk)
                    if not isinstance(qv, (int, float)) or isinstance(qv, bool) or qv < 0:
                        errors.append(f"{where}.quality.{qk}: weight must be non-negative number")
                    else:
                        total_weight += qv
                if total_weight <= 0:
                    errors.append(f"{where}.quality: weight sum must be > 0")
        qres = body.get("quality-results")
        if qres is not None:
            if not isinstance(qres, dict) or not qres:
                errors.append(f"{where}.quality-results: must be non-empty mapping")
            else:
                for qk, qv in qres.items():
                    if qk not in quality_keys:
                        errors.append(f"{where}.quality-results.{qk}: tier not present in quality")
                    check_item_list(qv, f"{where}.quality-results.{qk}", "results")
    # cross-check every manifest item is produced by at least one recipe
    for aid in manifest_ids:
        if aid not in outputs_seen:
            errors.append(f"recipes: asset {aid} is never produced by a recipe")
    return stats


# ---------------------------------------------------------------- octant-lint / simulate


def lint_pack(root: pathlib.Path) -> tuple[int, dict | None, str, str]:
    cmd = [sys.executable, str(common.REPO_ROOT / "tools" / "octant-lint.py"),
           "lint", "--strict", "--json", str(root)]
    proc = subprocess.run(cmd, cwd=common.REPO_ROOT, capture_output=True, text=True,
                          encoding="utf-8", errors="replace")
    data = None
    try:
        data = json.loads(proc.stdout)
    except json.JSONDecodeError:
        pass
    return proc.returncode, data, proc.stdout, proc.stderr


def run_sim(root: pathlib.Path, skill: str, args: list[str]) -> tuple[int, dict | None, str]:
    cmd = [sys.executable, str(common.REPO_ROOT / "tools" / "octant-lint.py"),
           "simulate", "--root", str(root), "--skill", skill, "--json", *args]
    proc = subprocess.run(cmd, cwd=common.REPO_ROOT, capture_output=True, text=True,
                          encoding="utf-8", errors="replace")
    try:
        data = json.loads(proc.stdout)
    except json.JSONDecodeError:
        data = None
    return proc.returncode, data, proc.stderr


def _event_types(data: dict, tick: int | None = None) -> list[str]:
    out = []
    for sample in data.get("timeline", []):
        if tick is not None and sample.get("tick") != tick:
            continue
        out.extend(e.get("type") for e in sample.get("events", []))
    return out


def _events(data: dict, etype: str | None = None) -> list[dict]:
    out = []
    for sample in data.get("timeline", []):
        for e in sample.get("events", []):
            if etype is None or e.get("type") == etype:
                out.append(e)
    return out


def _ticks(data: dict) -> list[int]:
    return [s.get("tick") for s in data.get("timeline", [])]


def check_simulations(root: pathlib.Path, v: Checker, run_animations: bool = True) -> None:
    def expect(name: str, skill: str, args: list[str], rc: int, fields: dict) -> dict | None:
        code, data, err = run_sim(root, skill, args)
        v.check(code == rc, f"sim {name}: exit {code} (expected {rc}) stderr={err[:200]}")
        if data is None:
            v.check(False, f"sim {name}: invalid JSON output")
            return None
        for key, expected in fields.items():
            if isinstance(expected, float):
                v.near(data.get(key), expected, f"sim {name}.{key}")
            else:
                v.eq(data.get(key), expected, f"sim {name}.{key}")
        return data

    # 1. warden/cleave success + energy failure
    d = expect("cleave", "warden/cleave", ["--targets", "2"], 0,
               {"success": True, "failure": "NONE", "hits": 2, "energyCost": 20,
                "cooldownTicks": 80, "cooldownSet": True, "damageDealt": 12, "healDone": 0})
    if d:
        v.eq(d.get("energy"), {"initial": 100, "cost": 20, "remaining": 80}, "cleave.energy")
        v.eq(_ticks(d), [0], "cleave.ticks")
        v.eq(_event_types(d), ["sound", "particle", "damage", "damage", "knockback", "actionbar"],
             "cleave.eventTypes")
        parts = _events(d, "particle")
        v.eq(len(parts), 1, "cleave.particle.count")
        if parts:
            p = parts[0]
            v.eq((p.get("preset"), p.get("shape"), p.get("particle"), p.get("count"), p.get("centers")),
                 ("octant:warden-slash", "ring", "sweep_attack", 18, 2), "cleave.particle.fields")
        kb = _events(d, "knockback")
        if kb:
            v.eq((kb[0].get("strength"), kb[0].get("up"), kb[0].get("targets")), (0.4, 0.15, 2),
                 "cleave.knockback.fields")
        v.eq([t.get("health") for t in d.get("targets", [])], [14, 14], "cleave.targets.health")
    expect("cleave-energy", "warden/cleave", ["--energy", "10"], 1,
           {"success": False, "failure": "ENERGY", "hits": 0, "energyCost": 0, "cooldownSet": False,
            "damageDealt": 0})
    # 2. warden/oathwall branches + pre-require
    d = expect("oathwall-low", "warden/oathwall", ["--hp", "8", "--max-hp", "20"], 0,
               {"success": True, "failure": "NONE", "hits": 1, "energyCost": 55, "cooldownTicks": 600,
                "cooldownSet": True, "damageDealt": 0, "healDone": 8})
    if d:
        v.eq(d.get("caster"), {"health": 16, "maxHealth": 20}, "oathwall-low.caster")
        v.eq(_event_types(d), ["require", "set-var", "condition", "heal", "particle", "title"],
             "oathwall-low.eventTypes")
        v.eq(d["timeline"][0].get("vars"), {"oath_rank": 32}, "oathwall-low.vars")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:warden-bulwark", "sphere", 40), "oathwall-low.particle.fields")
        conds = _events(d, "condition")
        v.eq(conds[0].get("result") if conds else None, True, "oathwall-low.condition")
    d = expect("oathwall-mid", "warden/oathwall", ["--hp", "12", "--max-hp", "20"], 0,
               {"success": True, "failure": "NONE", "hits": 1, "energyCost": 55, "healDone": 4})
    if d:
        v.eq(d.get("caster"), {"health": 16, "maxHealth": 20}, "oathwall-mid.caster")
        v.eq(_event_types(d), ["require", "set-var", "condition", "heal", "particle", "actionbar"],
             "oathwall-mid.eventTypes")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:warden-bulwark", "sphere", 24), "oathwall-mid.particle.fields")
        conds = _events(d, "condition")
        v.eq(conds[0].get("result") if conds else None, False, "oathwall-mid.condition")
    d = expect("oathwall-blocked", "warden/oathwall", ["--hp", "19", "--max-hp", "20"], 1,
               {"success": False, "failure": "REQUIREMENT_NOT_MET", "hits": 0, "energyCost": 0,
                "cooldownSet": False})
    if d:
        v.eq(_event_types(d), ["fail"], "oathwall-blocked.eventTypes")
        msg = d.get("message") or ""
        v.check("生命高于 75%" in msg, f"oathwall-blocked.message missing text: {msg!r}")
        v.eq(d.get("cooldownTicks"), 600, "oathwall-blocked.cooldownTicksConfigured")
    # 3. astral/starfire + meteor loop/condition/require
    d = expect("starfire", "astral/starfire", ["--targets", "1"], 0,
               {"success": True, "failure": "NONE", "hits": 1, "energyCost": 18, "cooldownTicks": 60,
                "cooldownSet": True, "damageDealt": 8, "healDone": 0})
    if d:
        v.eq(_event_types(d), ["sound", "particle", "damage", "actionbar"], "starfire.eventTypes")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:astral-star", "point", 24), "starfire.particle.fields")
        v.eq(d.get("targets", [{}])[0].get("health"), 12, "starfire.target.health")
    d = expect("meteor", "astral/meteor",
               ["--targets", "2", "--target-hp", "30", "--target-max-hp", "30"], 0,
               {"success": True, "failure": "NONE", "hits": 2, "energyCost": 60, "cooldownTicks": 480,
                "cooldownSet": True, "damageDealt": 38, "healDone": 0})
    if d:
        v.eq(_ticks(d), [0, 5, 15, 25], "meteor.ticks")
        v.eq(d.get("energy"), {"initial": 100, "cost": 60, "remaining": 40}, "meteor.energy")
        v.eq(_event_types(d, 0), ["require", "set-var", "particle", "delay"], "meteor.tick0.events")
        v.eq(d["timeline"][0].get("vars"), {"combo": 31}, "meteor.vars")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:astral-meteor", "helix", 64), "meteor.particle.fields")
        v.eq(len(_events(d, "damage")), 10, "meteor.total.damageEvents")
        conds = [e.get("result") for e in _events(d, "condition")]
        v.eq(conds, [True, True, False], "meteor.condition.results")
        v.eq([t.get("health") for t in d.get("targets", [])], [11, 11], "meteor.targets.health")
    d = expect("meteor-blocked", "astral/meteor", ["--targets", "2", "--energy", "10"], 1,
               {"success": False, "failure": "REQUIREMENT_NOT_MET", "hits": 0, "energyCost": 0,
                "cooldownSet": False})
    if d:
        v.eq(_event_types(d), ["fail"], "meteor-blocked.eventTypes")
        v.check("星能或目标不足" in (d.get("message") or ""), "meteor-blocked.message text")
    # 3b. astral/resonance：timeline 阶段逐帧绑定 astral_meteor 非循环时间线（radius/height）
    d = expect("resonance", "astral/resonance", ["--targets", "2"], 0,
               {"success": True, "failure": "NONE", "hits": 2, "energyCost": 30, "cooldownTicks": 240,
                "cooldownSet": True, "damageDealt": 8, "healDone": 0})
    if d:
        v.eq(_ticks(d), [0, 50], "resonance.ticks")
        v.eq(d.get("energy"), {"initial": 100, "cost": 30, "remaining": 70}, "resonance.energy")
        v.eq(_event_types(d, 0), ["timeline", "sound"], "resonance.tick0.events")
        v.eq(_event_types(d, 50), ["sound", "damage", "damage", "actionbar"], "resonance.tick50.events")
        tl = _events(d, "timeline")
        if tl:
            v.eq((tl[0].get("animation"), tl[0].get("preset"), tl[0].get("every"), tl[0].get("bindings"),
                  tl[0].get("emissions"), tl[0].get("ticks")),
                 ("octant:astral_meteor", "octant:astral-meteor", 5, 2, 11, 50), "resonance.timeline.fields")
        sounds = _events(d, "sound")
        if sounds:
            v.eq([(s.get("key"), s.get("volume"), s.get("pitch"), s.get("timeline")) for s in sounds],
                 [("entity.blaze.shoot", 1.0, 0.8, "octant:astral_meteor"),
                  ("entity.generic.explode", 1.0, 1.0, "octant:astral_meteor")],
                 "resonance.sound.fields")
        else:
            v.check(False, "resonance.sound.fields missing sound events")
        v.eq([t.get("health") for t in d.get("targets", [])], [16, 16], "resonance.targets.health")
        trace = d.get("trace") or []
        v.check("timeline animation=octant:astral_meteor preset=octant:astral-meteor bindings=2 every=5 ticks=50 sounds=2"
                in trace, "resonance.trace.timelineStart")
        v.check("timeline sound key=entity.blaze.shoot tick=0 volume=1.0 pitch=0.8" in trace,
                "resonance.trace.soundTick0")
        v.check("timeline sound key=entity.generic.explode tick=50 volume=1.0 pitch=1.0" in trace,
                "resonance.trace.soundTick50")
        v.check("timeline finished animation=octant:astral_meteor ticks=50" in trace,
                "resonance.trace.timelineFinished")
    # 4. ranger/pierce threshold + volley branches/failures
    d = expect("pierce-low", "ranger/pierce", ["--target-hp", "8"], 0,
               {"success": True, "failure": "NONE", "hits": 1, "energyCost": 14, "cooldownTicks": 40,
                "cooldownSet": True, "damageDealt": 8, "healDone": 0})
    if d:
        v.eq(_event_types(d), ["sound", "particle", "damage", "condition", "damage", "actionbar"],
             "pierce-low.eventTypes")
        v.eq(d.get("targets", [{}])[0], {"id": d["targets"][0].get("id"), "health": 0, "maxHealth": 20,
                                        "alive": False}, "pierce-low.target")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:ranger-arrow", "point", 12), "pierce.particle.fields")
    d = expect("pierce-full", "ranger/pierce", ["--target-hp", "20"], 0,
               {"success": True, "failure": "NONE", "hits": 1, "energyCost": 14, "damageDealt": 5})
    if d:
        v.eq(_event_types(d), ["sound", "particle", "damage", "condition", "actionbar"],
             "pierce-full.eventTypes")
        v.eq(d.get("targets", [{}])[0].get("health"), 15, "pierce-full.target.health")
        v.eq(d.get("targets", [{}])[0].get("alive"), True, "pierce-full.target.alive")
    d = expect("thorn-20", "ranger/thornvolley",
               ["--targets", "3", "--target-hp", "20", "--target-max-hp", "20"], 0,
               {"success": True, "failure": "NONE", "hits": 3, "energyCost": 45, "cooldownTicks": 400,
                "cooldownSet": True, "damageDealt": 42, "healDone": 0})
    if d:
        v.eq(_ticks(d), [0, 5, 10, 15], "thorn-20.ticks")
        v.eq(d.get("energy"), {"initial": 100, "cost": 45, "remaining": 55}, "thorn-20.energy")
        v.eq(d["timeline"][0].get("vars"), {"volley_marks": 31}, "thorn-20.vars")
        v.eq(len(_events(d, "damage")), 18, "thorn-20.total.damageEvents")
        v.eq([e.get("result") for e in _events(d, "condition")], [True, True, False, False],
             "thorn-20.condition.results")
        v.eq([t.get("health") for t in d.get("targets", [])], [6, 6, 6], "thorn-20.targets.health")
        parts = _events(d, "particle")
        if parts:
            v.eq((parts[0].get("preset"), parts[0].get("shape"), parts[0].get("count")),
                 ("octant:ranger-thorns", "ring", 36), "thorn-20.particle.fields")
    d = expect("thorn-9", "ranger/thornvolley",
               ["--targets", "3", "--target-hp", "9", "--target-max-hp", "9"], 0,
               {"success": True, "failure": "NONE", "hits": 3, "energyCost": 45,
                "damageDealt": 27})
    if d:
        v.eq([(t.get("health"), t.get("alive")) for t in d.get("targets", [])],
             [(0, False), (0, False), (0, False)], "thorn-9.targets")
        v.eq([e.get("result") for e in _events(d, "condition")], [True, False, False, False],
             "thorn-9.condition.results")
    expect("thorn-permission", "ranger/thornvolley", ["--targets", "3", "--permission", "false"], 1,
           {"success": False, "failure": "PERMISSION", "hits": 0, "energyCost": 0, "cooldownSet": False})
    expect("thorn-cooldown", "ranger/thornvolley", ["--targets", "3", "--cooldown-remaining", "10"], 1,
           {"success": False, "failure": "COOLDOWN", "hits": 0, "energyCost": 0, "cooldownSet": False})

    # 5. animation samples
    if run_animations:
        args = []
        for anim in EXPECTED_ANIMATIONS:
            args += ["--animation", anim]
        args += ["--animation-step", "5", "--targets", "2"]
        code, data, err = run_sim(root, "warden/cleave", args)
        v.check(code == 0 and data is not None and "animations" in data,
                f"animations: simulate failed exit={code} stderr={err[:200]}")
        if data and "animations" in data:
            anims = data["animations"]
            v.eq(sorted(anims.keys()), sorted(f"octant:{a}" for a in EXPECTED_ANIMATIONS),
                 "animations.keys")
            specs = {
                "octant:warden_bulwark": (40, False, 10, 9, {
                    (0, "shield"): 0.2, (5, "shield"): 0.644444, (15, "shield"): 1.0,
                    (30, "shield"): 1.0, (40, "shield"): 0.0, (20, "radius"): 2.2,
                    (40, "radius"): 0.5, (20, "glow"): 0.9, (40, "glow"): 0.1}),
                "octant:astral_meteor": (50, False, 20, 11, {
                    (0, "radius"): 0.2, (30, "radius"): 3.5, (50, "radius"): 5.0,
                    (0, "intensity"): 0.0, (35, "intensity"): 1.0, (50, "intensity"): 0.2,
                    (0, "height"): 6.0, (30, "height"): 0.0}),
                "octant:ranger_volley": (30, False, 15, 7, {
                    (0, "spread"): 0.0, (10, "spread"): 2.5, (30, "spread"): 0.4,
                    (0, "arc"): 0.0, (15, "arc"): 1.6, (30, "arc"): 0.0,
                    (0, "glow"): 0.1, (30, "glow"): 0.8}),
            }
            for aid, (duration, loop, priority, count, points) in specs.items():
                a = anims.get(aid) or {}
                v.eq((a.get("id"), a.get("durationTicks"), a.get("loop"), a.get("priority"),
                      a.get("step"), len(a.get("samples", []))),
                     (aid, duration, loop, priority, 5, count), f"{aid}.meta")
                samples = {s.get("tick"): s.get("values", {}) for s in a.get("samples", [])}
                for (tick, track), expected in points.items():
                    v.near(samples.get(tick, {}).get(track), expected, f"{aid}.t{tick}.{track}")
                v.eq(sorted(a.get("samples", [{}])[0].get("values", {}).keys()),
                     sorted({t for _, t in points}), f"{aid}.tracks")
    # 6. determinism
    code1, a1, _ = run_sim(root, "astral/meteor", ["--targets", "2", "--target-hp", "30",
                                                    "--target-max-hp", "30"])
    code2, a2, _ = run_sim(root, "astral/meteor", ["--targets", "2", "--target-hp", "30",
                                                    "--target-max-hp", "30"])
    v.check(code1 == code2 == 0 and a1 == a2, "determinism: repeated meteor simulate differs")


# ---------------------------------------------------------------- main gate


def verify_pack(root: pathlib.Path, v: Checker) -> dict:
    root = root.resolve()
    v.check(root.is_dir(), f"pack root missing: {root}")
    if not root.is_dir():
        return {}
    # structure
    expected_files = {
        "octant.yml", "modules/action.yml", "modules/script.yml", "modules/animation.yml",
        "action/skills/warden.yml", "action/skills/astral.yml", "action/skills/ranger.yml",
        "animations/reference.yml", "recipes/reference.yml", "resourcepack/manifest.yml",
        "resourcepack/pack.mcmeta",
    }
    for rel in sorted(expected_files):
        v.check((root / rel).is_file(), f"structure: missing {rel}")
    skills = sorted(p.name for p in (root / "action/skills").glob("*.yml")) if (root / "action/skills").is_dir() else []
    anims = sorted(p.name for p in (root / "animations").glob("*.yml")) if (root / "animations").is_dir() else []
    recipes_files = sorted(p.name for p in (root / "recipes").glob("*.yml")) if (root / "recipes").is_dir() else []
    v.eq(skills, ["astral.yml", "ranger.yml", "warden.yml"], "structure.skillFiles")
    v.eq(anims, ["reference.yml"], "structure.animationFiles")
    v.eq(recipes_files, ["reference.yml"], "structure.recipeFiles")
    # config sanity via subset parser
    try:
        octant = load_yaml_subset(root / "octant.yml")
        modules = octant.get("modules") if isinstance(octant, dict) else None
        v.check(isinstance(modules, dict) and len(modules) == 17 and all(modules.get(k) is True for k in [
            "kernel", "config", "data", "text", "action", "ui", "item", "datapack", "resourcepack",
            "stat", "craft", "tx", "work", "economy", "display", "script", "animation"]),
            f"octant.yml: expected 17 enabled modules, got {modules!r}")
        script = load_yaml_subset(root / "modules/script.yml")
        wl = ((script or {}).get("variables") or {}).get("whitelist")
        v.check(isinstance(wl, list) and {"oath_rank", "volley_marks", "combo"}.issubset(set(wl)),
                "modules/script.yml: custom whitelist variables missing")
        anim_cfg = load_yaml_subset(root / "modules/animation.yml")
        presets = (anim_cfg or {}).get("presets") if isinstance(anim_cfg, dict) else None
        expected_presets = ["warden-slash", "warden-bulwark", "astral-star", "astral-meteor",
                            "ranger-arrow", "ranger-thorns"]
        v.check(isinstance(presets, dict) and sorted(presets.keys()) == sorted(expected_presets),
                f"modules/animation.yml: presets mismatch {list(presets.keys()) if isinstance(presets, dict) else presets!r}")
    except YamlError as exc:
        v.check(False, f"config parse error: {exc}")

    # 1. lint --strict
    code, lint, stdout, stderr = lint_pack(root)
    v.eq(code, 0, f"lint exit code (stderr={stderr[:200]})")
    if lint:
        v.eq(lint.get("ok"), True, "lint.ok")
        v.eq(lint.get("errors"), 0, "lint.errors")
        v.eq(lint.get("warnings"), 0, "lint.warnings")
        v.eq(lint.get("files"), 10, "lint.files")
        v.eq(lint.get("skills"), 7, "lint.skills")
        v.eq(lint.get("animations"), 3, "lint.animations")
        v.eq(lint.get("presets"), 11, "lint.presets")
        v.eq(lint.get("recipes"), 5, "lint.recipes")
        v.eq(lint.get("assets"), 5, "lint.assets")
        v.eq(lint.get("issues"), [], "lint.issues")
    else:
        v.check(False, f"lint did not return JSON: {stdout[:200]}")

    # 2. skills simulate assertions
    check_simulations(root, v)

    # 3. recipes + assets
    errors: list[str] = []
    manifest_items: list[str] = []
    try:
        manifest = load_yaml_subset(root / "resourcepack/manifest.yml")
        manifest_items = validate_manifest_data(manifest, errors)
    except YamlError as exc:
        errors.append(f"manifest parse: {exc}")
    v.eq(errors, [], "manifest errors")
    for e in errors:
        v.check(False, e)
    errors = []
    title = manifest.get("title") if isinstance(manifest, dict) else None
    v.eq(manifest_items, [f"reference:{n}" for n in EXPECTED_ITEMS], "manifest.itemIds")
    v.check(isinstance(title, str) and title.strip(), "manifest.title non-empty")

    asset_errors: list[str] = []
    stats = validate_resourcepack(root, manifest_items, asset_errors)
    v.eq(asset_errors, [], "resourcepack errors")
    for e in asset_errors:
        v.check(False, e)
    v.eq(stats.get("textures"), 5, "resourcepack.textureCount")
    v.eq(stats.get("files"), 17, "resourcepack.fileCount")  # manifest + mcmeta + 15 asset files
    v.check(0 < stats.get("bytes", 0) < 200_000, f"resourcepack bytes sane: {stats.get('bytes')}")
    v.check(stats.get("transparentPixels", 0) > 0 and stats.get("opaquePixels", 0) > 0,
            "resourcepack alpha pixel totals")

    recipe_errors: list[str] = []
    try:
        recipes = load_yaml_subset(root / "recipes/reference.yml")
        rstats = validate_recipes_data(recipes, manifest_items, recipe_errors)
    except YamlError as exc:
        recipe_errors.append(f"recipes parse: {exc}")
        rstats = {"recipes": 0, "byStation": {}}
    v.eq(recipe_errors, [], "recipes errors")
    for e in recipe_errors:
        v.check(False, e)
    v.eq(rstats.get("recipes"), 5, "recipes.count")
    v.check(len(rstats.get("byStation", {})) >= 4, "recipes.stationDiversity")
    return {"lint": lint, "stats": stats, "recipes": rstats}


def verify_logs(paths: list[pathlib.Path], expected: int, v: Checker,
                probe_fixtures: bool = False) -> None:
    v.eq(len(paths), expected, "logs.count")
    if probe_fixtures:
        anim_marker = r"Animation module enabled: animations=5, failed=0, presets=12"
    else:
        anim_marker = r"Animation module enabled: animations=3, failed=0, presets=11"
    markers = [
        ("Done", r"Done \([0-9.]+s\)!"),
        ("Config loaded", r"Config loaded: 17/17 module\(s\) enabled in octant\.yml"),
        ("Octant ready", r"Octant ready: 17 module\(s\)"),
        ("Action skills loaded", r"Action skills loaded: 7 ok, 0 failed"),
        ("Action module enabled", r"Action module enabled: 7 skill\(s\), 24 stage\(s\)"),
        ("Animation module enabled", anim_marker),
        ("Craft recipes", r"Craft module enabled: recipes=5, .*config-recipes=5, problems=0, stations=\d+, journal="),
        ("ProbeAlpha enabled", r"\[ProbeAlpha\] Enabling ProbeAlpha v1\.4\.0"),
    ]
    if probe_fixtures:
        markers.append(("Animation probe", r"\[ProbeAlpha\] Animation probe: passed=true"))
    ansi = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
    color = re.compile(r"§.")
    for path in paths:
        if not path.is_file():
            v.check(False, f"logs: missing {path}")
            continue
        text = color.sub("", ansi.sub("", common.read_text(path)))
        for label, pattern in markers:
            v.check(re.search(pattern, text) is not None, f"logs {path.name}: missing {label}")
        v.check("passed=false" not in text, f"logs {path.name}: probe reported passed=false")


# ---------------------------------------------------------------- self-test


def _write_png(path: pathlib.Path, width: int, height: int, color_type: int) -> None:
    if color_type == 6:
        row = bytes([0]) + bytes([255, 0, 0, 0] * width)
        raw = row * height
        ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    else:
        row = bytes([0]) + bytes([255, 0, 0] * width)
        raw = row * height
        ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
                     + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def self_test(base_root: pathlib.Path) -> int:
    v = Checker()
    verify_pack(base_root, v)
    if v.failures:
        print(f"reference-pack: FAIL baseline ({len(v.failures)} failures)", file=sys.stderr)
        for f in v.failures[:20]:
            print(f"  {f}", file=sys.stderr)
        return 1
    print(f"reference-pack: self-test baseline OK ({v.checks} checks)")
    negatives = 0
    rejected = 0

    manifest = load_yaml_subset(base_root / "resourcepack/manifest.yml")
    recipes = load_yaml_subset(base_root / "recipes/reference.yml")
    manifest_ids = [f"reference:{n}" for n in EXPECTED_ITEMS]

    def expect_reject(label: str, errors: list[str]) -> None:
        nonlocal negatives, rejected
        negatives += 1
        if errors:
            rejected += 1
        else:
            print(f"reference-pack: NEGATIVE ESCAPED: {label}", file=sys.stderr)

    # manifest mutations
    for label, mutate in [
        ("manifest-missing-schema", lambda d: d.pop("schema-version")),
        ("manifest-schema-2", lambda d: d.__setitem__("schema-version", 2)),
        ("manifest-unknown-key", lambda d: d.__setitem__("extra", 1)),
        ("manifest-duplicate-id", lambda d: d["items"].append(dict(d["items"][0]))),
        ("manifest-bad-id", lambda d: d["items"][0].__setitem__("id", "reference:Bad-Id")),
        ("manifest-missing-display-name", lambda d: d["items"][0].pop("display-name")),
        ("manifest-bad-rarity", lambda d: d["items"][0].__setitem__("rarity", "mythic")),
        ("manifest-empty-items", lambda d: d.__setitem__("items", [])),
    ]:
        d = copy.deepcopy(manifest)
        mutate(d)
        errs: list[str] = []
        validate_manifest_data(d, errs)
        expect_reject(label, errs)

    # recipe mutations
    for label, mutate in [
        ("recipe-fee-nonzero", lambda d: d["recipes"]["warden_blade"].__setitem__("fee", 10)),
        ("recipe-quality-zero-sum", lambda d: d["recipes"]["warden_blade"].__setitem__("quality", {"normal": 0.0})),
        ("recipe-quality-result-unknown-tier", lambda d: d["recipes"]["warden_blade"].__setitem__(
            "quality-results", {"perfect": [{"item": "reference:warden_blade", "amount": 1}]})),
        ("recipe-no-ingredients", lambda d: d["recipes"]["warden_blade"].__setitem__("ingredients", [])),
        ("recipe-bad-chance", lambda d: d["recipes"]["field_salve"].__setitem__("success-chance", 1.5)),
        ("recipe-unknown-item", lambda d: d["recipes"]["warden_blade"]["ingredients"][0].__setitem__(
            "item", "reference:missing_item")),
        ("recipe-unknown-key", lambda d: d["recipes"]["warden_blade"].__setitem__("mystery", True)),
        ("recipe-bad-duration", lambda d: d["recipes"]["warden_blade"].__setitem__("duration", "6")),
        ("recipe-bad-amount", lambda d: d["recipes"]["warden_blade"]["ingredients"][0].__setitem__("amount", 0)),
        ("recipe-schema-2", lambda d: d.__setitem__("schema-version", 2)),
        ("recipe-missing-output", lambda d: d["recipes"]["field_salve"].__setitem__(
            "results", [{"item": "reference:star_essence", "amount": 1}])),
    ]:
        d = copy.deepcopy(recipes)
        mutate(d)
        errs = []
        validate_recipes_data(d, manifest_ids, errs)
        expect_reject(label, errs)

    # asset filesystem mutations
    with tempfile.TemporaryDirectory(prefix="octant-refpack-") as tmp:
        tmp_path = pathlib.Path(tmp)

        def pack_copy(name: str) -> pathlib.Path:
            dst = tmp_path / name
            shutil.copytree(base_root, dst)
            return dst

        def asset_mut(label: str, mutate, max_tex=MAX_TEXTURE_BYTES, max_pack=MAX_PACK_BYTES):
            dst = pack_copy(label)
            mutate(dst)
            errs = []
            validate_resourcepack(dst, manifest_ids, errs, max_tex, max_pack)
            expect_reject(label, errs)

        asset_mut("asset-missing-texture", lambda r: (r / "resourcepack/assets/reference/textures/item/ranger_bow.png").unlink())
        asset_mut("asset-missing-item-def", lambda r: (r / "resourcepack/assets/reference/items/field_salve.json").unlink())
        asset_mut("asset-missing-model", lambda r: (r / "resourcepack/assets/reference/models/item/star_essence.json").unlink())
        asset_mut("asset-orphan-texture", lambda r: _write_png(
            r / "resourcepack/assets/reference/textures/item/orphan.png", 16, 16, 6))
        asset_mut("asset-canvas-8x8", lambda r: _write_png(
            r / "resourcepack/assets/reference/textures/item/star_essence.png", 8, 8, 6))
        asset_mut("asset-rgb-no-alpha", lambda r: _write_png(
            r / "resourcepack/assets/reference/textures/item/star_essence.png", 16, 16, 2))
        asset_mut("asset-fully-transparent", lambda r: _write_png(
            r / "resourcepack/assets/reference/textures/item/star_essence.png", 16, 16, 6))
        asset_mut("asset-truncated-png", lambda r: (r / "resourcepack/assets/reference/textures/item/star_essence.png").write_bytes(b"\x89PNG\r\n\x1a\nshort"))
        asset_mut("asset-texture-too-large", lambda r: (r / "resourcepack/assets/reference/textures/item/star_essence.png").write_bytes(
            b"\x89PNG\r\n\x1a\n" + b"\0" * 70000))
        asset_mut("asset-pack-too-large-budget", lambda r: None, max_pack=100)
        asset_mut("asset-model-wrong-layer", lambda r: (r / "resourcepack/assets/reference/models/item/star_essence.json").write_text(
            '{"parent":"minecraft:item/generated","textures":{"layer0":"reference:item/wrong"}}', encoding="utf-8"))
        asset_mut("asset-pack-meta-wrong-format", lambda r: (r / "resourcepack/pack.mcmeta").write_text(
            '{"pack":{"min_format":[1,0],"max_format":99,"description":"x"}}', encoding="utf-8"))

        # skill / animation / simulate mutations
        dst = pack_copy("skill-invalid-condition")
        sf = dst / "action/skills/warden.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace('health_percent <= 0.75', 'health_percent <='), encoding="utf-8")
        code, _, _, _ = lint_pack(dst)
        expect_reject("skill-invalid-condition", [] if code == 0 else ["lint failed"])

        dst = pack_copy("skill-unknown-preset")
        sf = dst / "action/skills/astral.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace("preset: astral-star", "preset: missing-star"), encoding="utf-8")
        code, _, _, _ = lint_pack(dst)
        expect_reject("skill-unknown-preset", [] if code == 0 else ["lint failed"])

        dst = pack_copy("simulate-damage-drift")
        sf = dst / "action/skills/warden.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace("amount: 6", "amount: 7"), encoding="utf-8")
        code, data, _ = run_sim(dst, "warden/cleave", ["--targets", "2"])
        bad = [] if (code == 0 and data and data.get("damageDealt") == 12) else ["damage mismatch"]
        expect_reject("simulate-damage-drift", bad)

        dst = pack_copy("animation-value-drift")
        sf = dst / "animations/reference.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace("          value: 1.0\n          easing: ease-out",
                                                              "          value: 1.2\n          easing: ease-out", 1),
                       encoding="utf-8")
        code, data, _ = run_sim(dst, "warden/cleave", ["--animation", "warden_bulwark", "--animation-step", "5"])
        ok_val = False
        if code == 0 and data and "animations" in data:
            for s in data["animations"]["octant:warden_bulwark"]["samples"]:
                if s["tick"] == 15:
                    ok_val = abs(s["values"]["shield"] - 1.0) <= 1e-6
        expect_reject("animation-value-drift", [] if ok_val else ["animation value mismatch"])

        # octant-lint 全包校验负样本：坏配方 / 坏资产清单 / 坏贴图应由 lint 直接拒绝。
        def lint_negative(label: str, dst: pathlib.Path, expected_code: str) -> None:
            code, data, _, _ = lint_pack(dst)
            issues = (data or {}).get("issues", []) if isinstance(data, dict) else []
            codes = sorted({issue.get("code") for issue in issues if isinstance(issue, dict)})
            ok = code == 1 and expected_code in codes
            expect_reject(label, ["lint rejected"] if ok else [])

        dst = pack_copy("lint-bad-recipe")
        rf = dst / "recipes/reference.yml"
        rf.write_text(rf.read_text(encoding="utf-8").replace("duration: 12s", "duration: 12x", 1),
                      encoding="utf-8")
        lint_negative("lint-bad-recipe", dst, "LINT_INVALID_VALUE")

        dst = pack_copy("lint-bad-manifest")
        mf = dst / "resourcepack/manifest.yml"
        mf.write_text(mf.read_text(encoding="utf-8").replace("rarity: rare", "rarity: mythic", 1),
                      encoding="utf-8")
        lint_negative("lint-bad-manifest", dst, "ASSET_MANIFEST_INVALID")

        dst = pack_copy("lint-bad-texture")
        (dst / "resourcepack/assets/reference/textures/item/star_essence.png").write_bytes(b"not a png")
        lint_negative("lint-bad-texture", dst, "TEXTURE_INVALID_PNG")

        dst = pack_copy("lint-timeline-loop")
        af = dst / "animations/reference.yml"
        af.write_text(af.read_text(encoding="utf-8").replace(
            "  astral_meteor:\n    duration-ticks: 50\n    loop: false",
            "  astral_meteor:\n    duration-ticks: 50\n    loop: true", 1), encoding="utf-8")
        lint_negative("lint-timeline-loop", dst, "LINT_INVALID_VALUE")

        dst = pack_copy("lint-timeline-range")
        af = dst / "animations/reference.yml"
        af.write_text(af.read_text(encoding="utf-8").replace(
            "          value: 6.0", "          value: 20.0", 1), encoding="utf-8")
        lint_negative("lint-timeline-range", dst, "PRESET_PARAMETER_INVALID")

        dst = pack_copy("lint-timeline-unknown-track")
        sf = dst / "action/skills/astral.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace(
            "            height: height", "            height: missing_track", 1), encoding="utf-8")
        lint_negative("lint-timeline-unknown-track", dst, "LINT_UNKNOWN_TRACK")

        dst = pack_copy("lint-timeline-sound-range")
        sf = dst / "action/skills/astral.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace(
            "            - at: 50", "            - at: 51", 1), encoding="utf-8")
        lint_negative("lint-timeline-sound-range", dst, "LINT_RANGE")

        dst = pack_copy("lint-timeline-sound-shape")
        sf = dst / "action/skills/astral.yml"
        sf.write_text(sf.read_text(encoding="utf-8").replace(
            "              key: entity.generic.explode", "              key: \" \"", 1), encoding="utf-8")
        lint_negative("lint-timeline-sound-shape", dst, "ACT003")

    if rejected != negatives:
        print(f"reference-pack: self-test FAILED ({rejected}/{negatives} rejected)", file=sys.stderr)
        return 1
    print(f"reference-pack: self-test OK ({negatives} negative cases rejected)")
    return 0


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant reference-pack gate")
    parser.add_argument("--root", default=str(common.REPO_ROOT / "examples" / PACK))
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--logs", nargs="+", default=None)
    parser.add_argument("--expected", type=int, default=0)
    parser.add_argument("--probe-fixtures", action="store_true",
                        help="logs 来自带 probe-alpha 夹具的四端演练（动画 5 / 预设 12）")
    args = parser.parse_args()
    root = pathlib.Path(args.root)
    if args.logs:
        v = Checker()
        verify_logs([pathlib.Path(x) for x in args.logs], args.expected, v, args.probe_fixtures)
        if v.failures:
            for f in v.failures:
                print(f"reference-pack: {f}", file=sys.stderr)
            return 1
        print(f"reference-pack logs: OK ({v.checks} checks, {len(args.logs)} logs)")
        return 0
    if args.self_test:
        return self_test(root)
    v = Checker()
    verify_pack(root, v)
    if v.failures:
        for f in v.failures[:40]:
            print(f"reference-pack: {f}", file=sys.stderr)
        print(f"reference-pack: FAILED ({len(v.failures)} failures / {v.checks} checks)", file=sys.stderr)
        return 1
    print(f"reference-pack: OK ({v.checks} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
