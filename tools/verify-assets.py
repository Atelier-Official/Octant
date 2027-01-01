#!/usr/bin/env python3
"""资源包资产规范与预览门禁：每份日志必须同时包含启动期 Assets probe 与真实玩家
执行 `/probe assets` 触发的 Assets run probe，且清单、校验、预览与负样本 token
全为通过，resourcepack 模块与资产预算也正常就绪。

检查内容：
  1. 启动探针 `Assets probe: passed=true` 恰好一次、零次 passed=false；
  2. 玩家运行探针 `Assets run probe: passed=true` 恰好一次、零次 passed=false；
  3. 两行均包含精确的键值集合：manifest=3/3、valid=true、issues=0、errors=0、
     warnings=0、items=3、textures=3、types=16/32/64、preview=ok、
     previewCards=3、previewImages=3、missing=3、orphan=1、
     canvas=TEXTURE_CANVAS_SIZE、alpha=TEXTURE_NO_ALPHA、manifestInvalid=true
     （逐键比较并拒绝缺失、重复或多余 token，避免 manifestInvalid=true 被
     子串误判为 valid=true）；
  4. 日志包含 `Octant ready: N module(s)`、`Asset limits: maxTextureBytes=65536,
     maxPackBytes=8388608` 与 `Resource pack probe (runtime): resourcepack=BUILT`。

用法：
  python tools/verify-assets.py --logs a.log b.log --expected 2
  python tools/verify-assets.py --logs a.log,b.log,c.log,d.log --expected 4
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

EXPECTED = {
    "manifest": "3/3",
    "valid": "true",
    "issues": "0",
    "errors": "0",
    "warnings": "0",
    "items": "3",
    "textures": "3",
    "types": "16/32/64",
    "preview": "ok",
    "previewCards": "3",
    "previewImages": "3",
    "missing": "3",
    "orphan": "1",
    "canvas": "TEXTURE_CANVAS_SIZE",
    "alpha": "TEXTURE_NO_ALPHA",
    "manifestInvalid": "true",
}


def check_line(path, text: str, label: str, prefix: str, failures: list[str]) -> None:
    marker = f"{prefix}passed=true"
    passed = common.literal_count(text, marker)
    failed = common.literal_count(text, f"{prefix}passed=false")
    if passed != 1:
        failures.append(f"{path} : {label} passed=true count={passed}")
    if failed != 0:
        failures.append(f"{path} : {label} passed=false count={failed}")
    line = common.first_regex_line(text, f"{prefix}passed=true")
    if line is None:
        failures.append(f"{path} : {label} passed=true line not found")
        return
    at = line.find(marker)
    if at < 0:
        failures.append(f"{path} : {label} malformed passed token")
        return
    rest = line[at + len(marker):].strip()
    if not rest.startswith(","):
        failures.append(f"{path} : {label} missing token separator after passed=true")
        return
    body = rest[1:].strip()
    actual: dict[str, str] = {}
    for part in body.split(", "):
        if "=" not in part:
            failures.append(f"{path} : {label} malformed token {part!r}")
            continue
        key, value = part.split("=", 1)
        if key in actual:
            failures.append(f"{path} : {label} duplicate token {key}")
        actual[key] = value
    for key, expected in EXPECTED.items():
        if actual.get(key) != expected:
            failures.append(f"{path} : {label} token {key}={actual.get(key)} (expected {expected})")
    extra = sorted(set(actual) - set(EXPECTED))
    if extra:
        failures.append(f"{path} : {label} unexpected tokens {extra}")


def check_log(path) -> list[str]:
    failures: list[str] = []
    if not path.is_file():
        return [f"missing log: {path}"]
    text = common.read_text(path)

    check_line(path, text, "Assets probe", "Assets probe: ", failures)
    check_line(path, text, "Assets run probe", "Assets run probe: ", failures)

    if common.regex_search(text, r"Octant ready: \d+ module\(s\)") is None:
        failures.append(f"{path} : missing Octant ready line")
    if "Asset limits: maxTextureBytes=65536, maxPackBytes=8388608" not in text:
        failures.append(f"{path} : missing Asset limits line")
    if common.first_regex_line(text, r"Resource pack probe \(runtime\): resourcepack=BUILT") is None:
        failures.append(f"{path} : missing existing Resource pack probe BUILT line")
    return failures


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="资源包资产规范与预览日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2，Paper+Spigot）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")
    for raw in logs:
        failures.extend(check_log(common.resolve_input(raw)))
    return common.report("assets-probe", failures, f"assets-probe: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
