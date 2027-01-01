#!/usr/bin/env python3
"""octant-lint 离线门禁：验证 clean/bad 夹具、退出码、JSON 契约与模拟时间线。

运行前需要已经构建 octant-lint fat jar（`gradlew :octant-lint:jar` 或完整 build）。
纯标准库实现，跨平台（Windows / Linux），不启动服务端。
"""

from __future__ import annotations

import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

import verify_common as common

EXPECTED_LINT_KEYS = {
    "tool", "version", "command", "root", "strict", "files", "skills", "animations",
    "presets", "recipes", "assets", "errors", "warnings", "ok", "issues",
}
EXPECTED_ISSUE_KEYS = {"severity", "code", "file", "path", "line", "message", "suggestion"}
EXPECTED_SIMULATE_KEYS = {
    "tool", "version", "command", "skill", "success", "failure", "message", "hits",
    "energyCost", "cooldownTicks", "cooldownSet", "energy", "damageDealt", "healDone",
    "caster", "targets", "timeline", "trace", "truncated",
}


class Gate:
    def __init__(self) -> None:
        self.count = 0
        self.failures: list[str] = []

    def check(self, name: str, condition: bool, detail: object = "") -> None:
        self.count += 1
        if not condition:
            suffix = f": {detail}" if detail != "" else ""
            self.failures.append(f"{name}{suffix}")


def version_from_gradle_properties(root: pathlib.Path) -> str:
    match = re.search(r"^octantVersion=(.+)$", common.read_text(root / "gradle.properties"), re.MULTILINE)
    if not match:
        raise RuntimeError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


def locate_jar(root: pathlib.Path, version: str, override: str | None) -> pathlib.Path | None:
    candidates: list[pathlib.Path] = []
    if override:
        candidates.append(pathlib.Path(override).expanduser())
    name = f"octant-lint-{version}.jar"
    candidates.append(root / "octant-lint" / "build" / "libs" / name)
    candidates.append(root / "dist" / version / name)
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def run_jar(java: pathlib.Path, jar: pathlib.Path, args: list[str], timeout: int = 60) -> tuple[int, str, str]:
    command = [
        str(java),
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
        "-jar",
        str(jar),
        *args,
    ]
    result = subprocess.run(
        command,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        check=False,
    )
    return result.returncode, result.stdout, result.stderr


def parse_json(gate: Gate, name: str, text: str) -> dict | None:
    try:
        value = json.loads(text)
    except json.JSONDecodeError as error:
        gate.check(name, False, f"invalid JSON: {error}")
        return None
    gate.check(name, isinstance(value, dict), f"expected object, got {type(value).__name__}")
    return value if isinstance(value, dict) else None


def main() -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    version = version_from_gradle_properties(root)
    override = None
    if len(sys.argv) >= 3 and sys.argv[1] == "--jar":
        override = sys.argv[2]
    jar = locate_jar(root, version, override)
    if jar is None:
        return common.report("lint", [f"missing octant-lint-{version}.jar (run gradlew :octant-lint:jar)"], "")
    _, java = common.find_jdk()
    if java is None:
        return common.report("lint", ["no JDK 21 found (set JAVA_HOME_21 or JAVA_HOME)"], "")

    gate = Gate()
    examples = root / "examples" / "lint"
    clean = examples / "clean"
    bad = examples / "bad"

    # 1) 打包结构：单 jar 可执行，内嵌 Main-Class 与 SnakeYAML / API 类。
    with zipfile.ZipFile(jar) as archive:
        names = set(archive.namelist())
        manifest = archive.read("META-INF/MANIFEST.MF").decode("utf-8", "replace")
        gate.check("jar.manifest", "Main-Class: cc.wecraft.octant.cli.OctantLint" in manifest, manifest.strip())
        gate.check("jar.main-class", "cc/wecraft/octant/cli/OctantLint.class" in names)
        gate.check("jar.embedded-core", "cc/wecraft/octant/internal/action/ActionCompilerSupport.class" in names)
        gate.check("jar.embedded-yaml", "org/yaml/snakeyaml/Yaml.class" in names)
        gate.check("jar.no-sources", not any(name.endswith(".java") for name in names))

    # 2) clean 夹具：文本与 JSON 全绿，strict 通过。
    code, out, err = run_jar(java, jar, ["lint", str(clean)])
    gate.check("clean.text.exit0", code == 0, f"code={code} err={err.strip()} out={out.strip()}")
    gate.check("clean.text.summary", "files=7 skills=3 animations=2 presets=7 recipes=0 assets=0 errors=0 warnings=0" in out, out)
    gate.check("clean.text.ok", "octant-lint: OK" in out and "[ERROR]" not in out and "[WARNING]" not in out, out)

    code, out, err = run_jar(java, jar, ["lint", "--json", str(clean)])
    gate.check("clean.json.exit0", code == 0, f"code={code} err={err.strip()}")
    clean_json = parse_json(gate, "clean.json.parse", out)
    if clean_json is not None:
        gate.check("clean.json.keys", set(clean_json.keys()) == EXPECTED_LINT_KEYS, sorted(clean_json.keys()))
        gate.check("clean.json.head", clean_json.get("tool") == "octant-lint" and clean_json.get("version") == version
                   and clean_json.get("command") == "lint", clean_json)
        gate.check("clean.json.counts", clean_json.get("files") == 7 and clean_json.get("skills") == 3
                   and clean_json.get("animations") == 2 and clean_json.get("presets") == 7
                   and clean_json.get("recipes") == 0 and clean_json.get("assets") == 0, clean_json)
        gate.check("clean.json.green", clean_json.get("errors") == 0 and clean_json.get("warnings") == 0
                   and clean_json.get("ok") is True and clean_json.get("strict") is False
                   and clean_json.get("issues") == [], clean_json)

    code, out, err = run_jar(java, jar, ["lint", "--strict", "--format", "json", str(clean)])
    gate.check("clean.strict.exit0", code == 0, f"code={code}")
    strict_json = parse_json(gate, "clean.strict.parse", out) or {}
    gate.check("clean.strict.fields", strict_json.get("strict") is True and strict_json.get("ok") is True
               and strict_json.get("errors") == 0 and strict_json.get("warnings") == 0, strict_json)

    # 3) bad 夹具：文本行格式、JSON 诊断码/文件/键路径/行号。
    code, out, err = run_jar(java, jar, ["lint", str(bad)])
    gate.check("bad.text.exit1", code == 1, f"code={code} err={err.strip()}")
    gate.check("bad.text.act015", "[ERROR] ACT015 action/skills/bad.yml:45 skills.badexpr.pipeline[0].require.condition: " in out, out[:1200])
    gate.check("bad.text.warning", "[WARNING] LINT_UNREFERENCED modules/animation.yml:" in out, out[-1200:])
    gate.check("bad.text.failed", "octant-lint: FAILED (" in out, out[-400:])

    code, out, err = run_jar(java, jar, ["lint", "--json", str(bad)])
    gate.check("bad.json.exit1", code == 1, f"code={code} err={err.strip()}")
    bad_json = parse_json(gate, "bad.json.parse", out)
    if bad_json is not None:
        errors = bad_json.get("errors", 0)
        warnings = bad_json.get("warnings", 0)
        issues = bad_json.get("issues", [])
        gate.check("bad.json.red", bad_json.get("ok") is False and isinstance(errors, int) and errors >= 50
                   and isinstance(warnings, int) and warnings >= 15, f"errors={errors} warnings={warnings}")
        gate.check("bad.json.pack-counts", bad_json.get("files") == 17 and bad_json.get("skills") == 11
                   and bad_json.get("recipes") == 1 and bad_json.get("assets") == 3, bad_json)
        gate.check("bad.json.issue-count", len(issues) == errors + warnings, f"{len(issues)} != {errors}+{warnings}")
        gate.check("bad.json.issue-shape", all(set(issue.keys()) == EXPECTED_ISSUE_KEYS for issue in issues),
                   [sorted(issue.keys()) for issue in issues if set(issue.keys()) != EXPECTED_ISSUE_KEYS][:3])
        gate.check("bad.json.issue-lines", all(isinstance(issue.get("line"), int) and issue["line"] > 0
                                               and issue.get("file") for issue in issues),
                   [issue for issue in issues if not issue.get("file") or not isinstance(issue.get("line"), int) or issue["line"] <= 0][:3])
        expected = [
            ("ERROR", "ACT015", "action/skills/bad.yml", "skills.badexpr.pipeline[0].require.condition", 45),
            ("ERROR", "ACT016", "action/skills/bad.yml", "skills.badexpr.pipeline[3].set-var.name", None),
            ("ERROR", "ACT001", "action/skills/bad.yml", "skills.unknownstage.pipeline[0].unknown-stage", None),
            ("ERROR", "PRESET_UNKNOWN", "action/skills/bad.yml", "skills.missingref.pipeline[0].particle.preset", None),
            ("ERROR", "PRESET_PARAMETER_INVALID", "action/skills/bad.yml", "skills.missingref.pipeline[1].particle.count", None),
            ("ERROR", "PRESET_LIMIT", "action/skills/bad.yml", "skills.limitref.pipeline[0].particle.count", None),
            ("ERROR", "LINT_UNKNOWN_KEY", "octant.yml", "modules.mystery", 7),
            ("ERROR", "LINT_TYPE", "octant.yml", "modules.data", 8),
            ("ERROR", "LINT_HEADER", "modules/script.yml", "schema-version", 1),
            ("ERROR", "LINT_RANGE", "modules/action.yml", "limits.max-stages", 4),
            ("WARNING", "LINT_DUPLICATE_ID", "modules/script.yml", "variables.whitelist[11]", None),
            ("ERROR", "LINT_DUPLICATE_KEY", "animations/yaml-broken.yml", "animations.broken.loop", 7),
            ("ERROR", "LINT_DUPLICATE_ID", "animations/duplicate.yml", "animations.dup_anim", None),
            ("ERROR", "LINT_DUPLICATE_ID", "action/skills/badfields.yml", "", 7),
            ("ERROR", "LINT_YAML", "action/skills/yaml-broken.yml", "", None),
            ("WARNING", "LINT_EMPTY_FILE", "action/skills/empty.yml", "skills", None),
            ("WARNING", "LINT_UNREFERENCED", "modules/animation.yml", "presets.orphan", None),
            ("ERROR", "LINT_HEADER", "recipes/bad.yml", "schema-version", 1),
            ("WARNING", "LINT_IGNORED_KEY", "recipes/bad.yml", "extra-top", 4),
            ("WARNING", "LINT_IGNORED_KEY", "recipes/bad.yml", "recipes.valid.bogus", 36),
            ("ERROR", "LINT_RANGE", "recipes/bad.yml", "recipes.valid.ingredients[2].amount", 15),
            ("ERROR", "LINT_DUPLICATE_ID", "recipes/duplicate.yml", "recipes.valid", 6),
            ("ERROR", "PACK_MCMETA_INVALID", "resourcepack/pack.mcmeta", "", 1),
            ("ERROR", "ASSET_ITEM_DEFINITION_INVALID", "resourcepack/assets/badns/items/bad_texture.json", "model", 1),
            ("ERROR", "ASSET_MODEL_INVALID", "resourcepack/assets/badns/models/item/bad_texture.json", "textures.layer0", 1),
            ("ERROR", "ASSET_INVALID_PATH", "resourcepack/notes.txt", "notes.txt", 1),
            ("ERROR", "TEXTURE_INVALID_PNG", "resourcepack/assets/badns/textures/item/bad_texture.png",
             "assets/badns/textures/item/bad_texture.png", 1),
            ("ERROR", "TEXTURE_NO_ALPHA", "resourcepack/assets/badns/textures/item/no_alpha.png",
             "assets/badns/textures/item/no_alpha.png", 1),
            ("WARNING", "ORPHAN_TEXTURE", "resourcepack/assets/badns/textures/item/orphan.png",
             "assets/badns/textures/item/orphan.png", 1),
            ("WARNING", "LINT_CUSTOM_ITEM_UNKNOWN", "action/skills/cross.yml", "skills.unknown_item.trigger.item", 18),
            ("WARNING", "LINT_CUSTOM_ITEM_MATERIAL", "action/skills/cross.yml",
             "skills.known_item.pipeline[0].give-item.material", 13),
        ]
        for severity, code_name, file_name, path, line in expected:
            matches = [
                issue for issue in issues
                if issue.get("severity") == severity and issue.get("code") == code_name
                and issue.get("file") == file_name and path in str(issue.get("path", ""))
                and (line is None or issue.get("line") == line)
            ]
            gate.check(f"bad.issue.{code_name}.{file_name}.{path or '<root>'}", bool(matches),
                       f"missing {severity} {code_name} {file_name} {path} line={line}")

    # 3b) 全包动态样本：配方/资产清单/资产预算/孤儿贴图，以及技能自定义物品交叉提示。
    def write_text(path: pathlib.Path, text: str) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    with tempfile.TemporaryDirectory(prefix="octant-lint-pack-") as temp:
        workspace = pathlib.Path(temp) / "workspace"
        shutil.copytree(clean, workspace)
        write_text(workspace / "recipes" / "craft.yml", """schema-version: 1
module: craft
namespace: toy

recipes:
  toy_recipe:
    station: toy:forge
    duration: 3s
    ingredients:
      - minecraft:iron_ingot
      - item: toy:gem
        amount: 2
    results:
      - item: toy:blade
        amount: 1
    required-level: 1
    fee: 0
    success-chance: 1.0
    experience: 5
    quality:
      normal: 1.0
""")
        code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(workspace)])
        recipe_json = parse_json(gate, "pack.recipe.parse", out) or {}
        gate.check("pack.recipe.strict-exit0", code == 0 and recipe_json.get("ok") is True,
                   f"code={code} err={err.strip()} out={out[:300]}")
        gate.check("pack.recipe.counts", recipe_json.get("files") == 8 and recipe_json.get("recipes") == 1
                   and recipe_json.get("assets") == 0 and recipe_json.get("errors") == 0
                   and recipe_json.get("warnings") == 0, recipe_json)

        write_text(workspace / "action" / "skills" / "custom.yml", """schema-version: 1
module: action
namespace: toytest

skills:
  known_skill:
    trigger:
      type: right-click
      item: toy:gem
    target: self
    pipeline:
      - give-item:
          material: toy:blade
          amount: 1
  unknown_skill:
    trigger:
      type: right-click
      item: toy:ghost
    target: self
    pipeline:
      - damage:
          amount: 1
  external_skill:
    trigger:
      type: right-click
      item: otherns:ghost
    target: self
    pipeline:
      - damage:
          amount: 1
""")
        code, out, err = run_jar(java, jar, ["lint", "--json", str(workspace)])
        hints_json = parse_json(gate, "pack.hints.parse", out) or {}
        hint_issues = hints_json.get("issues", [])
        hint_codes = sorted(issue.get("code") for issue in hint_issues)
        gate.check("pack.hints.default-exit0", code == 0 and hints_json.get("errors") == 0
                   and hints_json.get("warnings") == 2
                   and hint_codes == ["LINT_CUSTOM_ITEM_MATERIAL", "LINT_CUSTOM_ITEM_UNKNOWN"],
                   f"code={code} issues={hint_issues}")
        unknown_issue = next((issue for issue in hint_issues
                              if issue.get("code") == "LINT_CUSTOM_ITEM_UNKNOWN"), {})
        material_issue = next((issue for issue in hint_issues
                               if issue.get("code") == "LINT_CUSTOM_ITEM_MATERIAL"), {})
        gate.check("pack.hints.unknown-fields",
                   unknown_issue.get("severity") == "WARNING"
                   and unknown_issue.get("file") == "action/skills/custom.yml"
                   and unknown_issue.get("path") == "skills.unknown_skill.trigger.item"
                   and "toy:ghost" in str(unknown_issue.get("message"))
                   and "toy:blade" in str(unknown_issue.get("suggestion")), unknown_issue)
        gate.check("pack.hints.material-fields",
                   material_issue.get("severity") == "WARNING"
                   and material_issue.get("file") == "action/skills/custom.yml"
                   and material_issue.get("path") == "skills.known_skill.pipeline[0].give-item.material"
                   and "toy:blade" in str(material_issue.get("message")), material_issue)
        gate.check("pack.hints.no-external-or-known", all(
            "otherns" not in str(issue.get("message")) and "toy:gem" not in str(issue.get("message"))
            for issue in hint_issues), hint_issues)
        code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(workspace)])
        hints_strict = parse_json(gate, "pack.hints.strict.parse", out) or {}
        gate.check("pack.hints.strict-exit1", code == 1 and hints_strict.get("ok") is False
                   and hints_strict.get("errors") == 0 and hints_strict.get("warnings") == 2,
                   f"code={code} out={out[:300]}")

        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace),
                                             "--skill", "toytest/known_skill", "--json"])
        known_sim = parse_json(gate, "pack.hints.sim-known.parse", out) or {}
        gate.check("pack.hints.sim-known", code == 0 and known_sim.get("success") is True
                   and "提示：" in err and "LINT_CUSTOM_ITEM_MATERIAL" in err
                   and "LINT_CUSTOM_ITEM_UNKNOWN" not in err,
                   f"code={code} err={err.strip()}")
        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace),
                                             "--skill", "toytest/unknown_skill", "--json"])
        unknown_sim = parse_json(gate, "pack.hints.sim-unknown.parse", out) or {}
        gate.check("pack.hints.sim-unknown", code == 0 and unknown_sim.get("success") is True
                   and "提示：" in err and "LINT_CUSTOM_ITEM_UNKNOWN" in err and "toy:ghost" in err,
                   f"code={code} err={err.strip()}")
        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace),
                                             "--skill", "toytest/external_skill", "--json"])
        external_sim = parse_json(gate, "pack.hints.sim-external.parse", out) or {}
        gate.check("pack.hints.sim-external", code == 0 and external_sim.get("success") is True
                   and "提示：" not in err and err.strip() == "",
                   f"code={code} err={err.strip()}")

    # 3c) timeline 阶段：lint 通过/负样本 + simulate 按发射 tick 解析并阻塞到时间线结束。
    with tempfile.TemporaryDirectory(prefix="octant-lint-timeline-") as temp:
        workspace = pathlib.Path(temp) / "workspace"
        shutil.copytree(clean, workspace)
        write_text(workspace / "animations" / "extra.yml", """schema-version: 1
module: animation

animations:
  pulse:
    duration-ticks: 4
    loop: false
    tracks:
      radius:
        - tick: 0
          value: 1.0
        - tick: 4
          value: 3.0
  overflow:
    duration-ticks: 4
    loop: false
    tracks:
      countdown:
        - tick: 0
          value: 0
        - tick: 4
          value: 4
""")
        write_text(workspace / "action" / "skills" / "timeline.yml", """schema-version: 1
module: action
namespace: timeline

skills:
  cast:
    trigger:
      type: right-click
      item: minecraft:stick
    target:
      type: self
    pipeline:
      - timeline:
          animation: pulse
          preset: frost-ring
          every: 2
          bindings:
            radius: radius
      - message:
          text: "时间线结束"
""")
        code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(workspace)])
        tl_lint = parse_json(gate, "timeline.lint.valid.parse", out) or {}
        gate.check("timeline.lint.valid", code == 0 and tl_lint.get("ok") is True
                   and tl_lint.get("files") == 9 and tl_lint.get("skills") == 4
                   and tl_lint.get("animations") == 4 and tl_lint.get("errors") == 0
                   and tl_lint.get("warnings") == 0, f"code={code} err={err.strip()} out={out[:400]}")

        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace),
                                             "--skill", "timeline/cast", "--json"])
        tl_sim = parse_json(gate, "timeline.sim.parse", out) or {}
        tl_samples = tl_sim.get("timeline", [])
        tl_events = [event for sample in tl_samples for event in sample.get("events", [])]
        tl_timeline = next((event for event in tl_events if event.get("type") == "timeline"), {})
        tl_messages = [event for event in tl_events if event.get("type") == "message"]
        tl_trace = tl_sim.get("trace", [])
        gate.check("timeline.sim.result", code == 0 and tl_sim.get("success") is True
                   and tl_sim.get("failure") == "NONE", f"code={code} err={err.strip()} out={out[:400]}")
        gate.check("timeline.sim.event", tl_timeline.get("animation") == "octant:pulse"
                   and tl_timeline.get("preset") == "octant:frost-ring"
                   and tl_timeline.get("every") == 2 and tl_timeline.get("bindings") == 1
                   and tl_timeline.get("emissions") == 3 and tl_timeline.get("ticks") == 4,
                   tl_timeline)
        gate.check("timeline.sim.trace", "timeline animation=octant:pulse preset=octant:frost-ring bindings=1 every=2 ticks=4" in tl_trace
                   and "timeline finished animation=octant:pulse ticks=4" in tl_trace, tl_trace)
        gate.check("timeline.sim.continue", len(tl_messages) == 1
                   and tl_messages[0].get("text") == "时间线结束"
                   and any(sample.get("tick") == 4 and any(
                       event.get("type") == "message" for event in sample.get("events", []))
                       for sample in tl_samples), tl_samples)

        write_text(workspace / "action" / "skills" / "bad-timeline.yml", """schema-version: 1
module: action
namespace: badtl

skills:
  loop_anim:
    trigger: { type: right-click, item: minecraft:stick }
    target: { type: self }
    pipeline:
      - timeline: { animation: ember_loop, preset: frost-ring }
  unknown_track:
    trigger: { type: right-click, item: minecraft:stick }
    target: { type: self }
    pipeline:
      - timeline:
          animation: ember_cast
          preset: frost-ring
          bindings: { radius: nope }
  range:
    trigger: { type: right-click, item: minecraft:stick }
    target: { type: self }
    pipeline:
      - timeline:
          animation: overflow
          preset: frost-ring
          bindings: { count: countdown }
""")
        code, out, err = run_jar(java, jar, ["lint", "--json", str(workspace)])
        tl_bad = parse_json(gate, "timeline.lint.bad.parse", out) or {}
        tl_issues = tl_bad.get("issues", [])
        tl_keys = sorted((issue.get("code"), issue.get("path")) for issue in tl_issues)
        expected_tl = sorted([
            ("LINT_INVALID_VALUE", "skills.loop_anim.pipeline[0].timeline.animation"),
            ("LINT_UNKNOWN_TRACK", "skills.unknown_track.pipeline[0].timeline.bindings.radius"),
            ("PRESET_PARAMETER_INVALID", "skills.range.pipeline[0].timeline.bindings.count"),
        ])
        gate.check("timeline.lint.bad-exit", code == 1 and tl_bad.get("errors") == 3
                   and tl_bad.get("warnings") == 0, f"code={code} err={err.strip()} out={out[:500]}")
        gate.check("timeline.lint.bad-codes", tl_keys == expected_tl, tl_keys)

    # 3d) timeline 音效提示点：lint 通过/时长越界负样本 + simulate 提示点事件与 trace。
    with tempfile.TemporaryDirectory(prefix="octant-lint-timeline-sound-") as temp:
        workspace = pathlib.Path(temp) / "workspace"
        shutil.copytree(clean, workspace)
        write_text(workspace / "animations" / "extra.yml", """schema-version: 1
module: animation

animations:
  pulse:
    duration-ticks: 4
    loop: false
    tracks:
      radius:
        - tick: 0
          value: 1.0
        - tick: 4
          value: 3.0
""")
        write_text(workspace / "action" / "skills" / "sound.yml", """schema-version: 1
module: action
namespace: timeline

skills:
  cast:
    trigger:
      type: right-click
      item: minecraft:stick
    target:
      type: self
    pipeline:
      - timeline:
          animation: pulse
          preset: frost-ring
          every: 2
          bindings:
            radius: radius
          sounds:
            - at: 0
              key: entity.blaze.shoot
              volume: 0.5
              pitch: 1.2
            - at: 3
              key: block.anvil.land
      - message:
          text: "音效结束"
""")
        code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(workspace)])
        sound_lint = parse_json(gate, "timeline.sound.lint.parse", out) or {}
        gate.check("timeline.sound.lint.valid", code == 0 and sound_lint.get("ok") is True
                   and sound_lint.get("errors") == 0 and sound_lint.get("warnings") == 0,
                   f"code={code} err={err.strip()} out={out[:400]}")

        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace),
                                             "--skill", "timeline/cast", "--json"])
        sound_sim = parse_json(gate, "timeline.sound.sim.parse", out) or {}
        sound_trace = sound_sim.get("trace", [])
        sound_samples = sound_sim.get("timeline", [])
        sound_events = [event for sample in sound_samples for event in sample.get("events", [])
                        if event.get("type") == "sound"]
        gate.check("timeline.sound.sim.result", code == 0 and sound_sim.get("success") is True
                   and sound_sim.get("failure") == "NONE",
                   f"code={code} err={err.strip()} out={out[:400]}")
        gate.check("timeline.sound.sim.events",
                   [(event.get("key"), event.get("volume"), event.get("pitch"), event.get("timeline"))
                    for event in sound_events]
                   == [("entity.blaze.shoot", 0.5, 1.2, "octant:pulse"),
                       ("block.anvil.land", 1.0, 1.0, "octant:pulse")], sound_events)
        gate.check("timeline.sound.sim.ticks",
                   any(sample.get("tick") == 0 and any(
                       event.get("type") == "sound" and event.get("key") == "entity.blaze.shoot"
                       for event in sample.get("events", [])) for sample in sound_samples)
                   and any(sample.get("tick") == 3 and any(
                       event.get("type") == "sound" and event.get("key") == "block.anvil.land"
                       for event in sample.get("events", [])) for sample in sound_samples)
                   and any(sample.get("tick") == 4 and any(
                       event.get("type") == "message" for event in sample.get("events", []))
                       for sample in sound_samples), sound_samples)
        gate.check("timeline.sound.sim.trace",
                   "timeline animation=octant:pulse preset=octant:frost-ring bindings=1 every=2 ticks=4 sounds=2" in sound_trace
                   and "timeline sound key=entity.blaze.shoot tick=0 volume=0.5 pitch=1.2" in sound_trace
                   and "timeline sound key=block.anvil.land tick=3 volume=1.0 pitch=1.0" in sound_trace
                   and "timeline finished animation=octant:pulse ticks=4" in sound_trace, sound_trace)

        (workspace / "action" / "skills" / "sound.yml").unlink()
        write_text(workspace / "action" / "skills" / "bad-sound.yml", """schema-version: 1
module: action
namespace: badsound

skills:
  range:
    trigger: { type: right-click, item: minecraft:stick }
    target: { type: self }
    pipeline:
      - timeline:
          animation: pulse
          preset: frost-ring
          sounds:
            - at: 5
              key: entity.blaze.shoot
""")
        code, out, err = run_jar(java, jar, ["lint", "--json", str(workspace)])
        bad_sound = parse_json(gate, "timeline.sound.bad.parse", out) or {}
        bad_keys = sorted((issue.get("code"), issue.get("path")) for issue in bad_sound.get("issues", []))
        gate.check("timeline.sound.lint.bad-exit", code == 1 and bad_sound.get("errors") == 1
                   and bad_sound.get("warnings") == 0, f"code={code} err={err.strip()} out={out[:500]}")
        gate.check("timeline.sound.lint.bad-code",
                   bad_keys == [("LINT_RANGE", "skills.range.pipeline[0].timeline.sounds[0].at")], bad_keys)

    refpack = root / "examples" / "reference-pack"
    if refpack.is_dir():
        with tempfile.TemporaryDirectory(prefix="octant-lint-refpack-") as temp:
            tmp_path = pathlib.Path(temp)

            tight = tmp_path / "tight"
            shutil.copytree(refpack, tight)
            write_text(tight / "modules" / "resourcepack.yml",
                       "schema-version: 1\nmodule: resourcepack\nassets:\n"
                       "  max-texture-bytes: 10\n  max-pack-bytes: 8388608\n")
            code, out, err = run_jar(java, jar, ["lint", "--json", str(tight)])
            tight_json = parse_json(gate, "pack.budget.parse", out) or {}
            tight_issues = tight_json.get("issues", [])
            gate.check("pack.budget.exit1", code == 1, f"code={code} err={err.strip()}")
            gate.check("pack.budget.counts", tight_json.get("files") == 11 and tight_json.get("assets") == 5
                       and tight_json.get("errors") == 5 and tight_json.get("warnings") == 0,
                       tight_json)
            gate.check("pack.budget.codes", len(tight_issues) == 5 and all(
                issue.get("code") == "TEXTURE_TOO_LARGE" and issue.get("severity") == "ERROR"
                and issue.get("file", "").startswith("resourcepack/assets/reference/textures/item/")
                for issue in tight_issues), tight_issues)

            bad_manifest = tmp_path / "bad-manifest"
            shutil.copytree(refpack, bad_manifest)
            manifest = bad_manifest / "resourcepack" / "manifest.yml"
            manifest.write_text(manifest.read_text(encoding="utf-8") + "extra-key: 1\n", encoding="utf-8")
            code, out, err = run_jar(java, jar, ["lint", "--json", str(bad_manifest)])
            bad_manifest_json = parse_json(gate, "pack.bad-manifest.parse", out) or {}
            bad_manifest_issues = bad_manifest_json.get("issues", [])
            gate.check("pack.bad-manifest.exit1", code == 1 and bad_manifest_json.get("assets") == 0
                       and bad_manifest_json.get("errors") == 1, bad_manifest_json)
            gate.check("pack.bad-manifest.mapped", len(bad_manifest_issues) == 1
                       and bad_manifest_issues[0].get("code") == "ASSET_MANIFEST_INVALID"
                       and bad_manifest_issues[0].get("file") == "resourcepack/manifest.yml"
                       and bad_manifest_issues[0].get("line") == 20
                       and "extra-key" in str(bad_manifest_issues[0].get("message")), bad_manifest_issues)

            no_manifest = tmp_path / "no-manifest"
            shutil.copytree(refpack, no_manifest)
            (no_manifest / "resourcepack" / "manifest.yml").unlink()
            code, out, err = run_jar(java, jar, ["lint", "--json", str(no_manifest)])
            no_manifest_json = parse_json(gate, "pack.no-manifest.parse", out) or {}
            no_manifest_issues = no_manifest_json.get("issues", [])
            gate.check("pack.no-manifest.exit1", code == 1 and no_manifest_json.get("files") == 9
                       and no_manifest_json.get("assets") == 0 and no_manifest_json.get("errors") == 1
                       and len(no_manifest_issues) == 1
                       and no_manifest_issues[0].get("code") == "LINT_MISSING_FIELD"
                       and no_manifest_issues[0].get("file") == "resourcepack/manifest.yml",
                       no_manifest_json)

            orphan = tmp_path / "orphan"
            shutil.copytree(refpack, orphan)
            textures = orphan / "resourcepack" / "assets" / "reference" / "textures" / "item"
            shutil.copyfile(textures / "star_essence.png", textures / "orphan_extra.png")
            code, out, err = run_jar(java, jar, ["lint", "--json", str(orphan)])
            orphan_json = parse_json(gate, "pack.orphan.parse", out) or {}
            gate.check("pack.orphan.default-exit0", code == 0 and orphan_json.get("errors") == 0
                       and orphan_json.get("warnings") == 1
                       and "ORPHAN_TEXTURE" in out, f"code={code} out={out[:400]}")
            code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(orphan)])
            orphan_strict = parse_json(gate, "pack.orphan.strict.parse", out) or {}
            gate.check("pack.orphan.strict-exit1", code == 1 and orphan_strict.get("ok") is False
                       and orphan_strict.get("warnings") == 1, f"code={code} out={out[:400]}")
    else:
        gate.check("pack.reference-exists", False, "examples/reference-pack missing")

    # 4) 仅告警夹具：默认退出 0，--strict 退出 1。
    with tempfile.TemporaryDirectory(prefix="octant-lint-warn-") as temp:
        workspace = pathlib.Path(temp) / "plugins" / "Octant"
        shutil.copytree(clean, workspace)
        (workspace / "action" / "skills" / "clean.yml").unlink()
        code, out, err = run_jar(java, jar, ["lint", "--json", str(workspace)])
        warn_json = parse_json(gate, "warning.json.parse", out) or {}
        gate.check("warning.default.exit0", code == 0, f"code={code} err={err.strip()}")
        gate.check("warning.default.counts", warn_json.get("ok") is True and warn_json.get("errors") == 0
                   and warn_json.get("warnings") == 2, warn_json)
        gate.check("warning.default.codes", all(issue.get("code") == "LINT_UNREFERENCED"
                                                for issue in warn_json.get("issues", [])), warn_json.get("issues"))
        code, out, err = run_jar(java, jar, ["lint", "--strict", "--json", str(workspace)])
        strict_warn = parse_json(gate, "warning.strict.parse", out) or {}
        gate.check("warning.strict.exit1", code == 1, f"code={code}")
        gate.check("warning.strict.fields", strict_warn.get("ok") is False and strict_warn.get("strict") is True
                   and strict_warn.get("errors") == 0 and strict_warn.get("warnings") == 2, strict_warn)

    # 5) 根目录/空目录/用法错误退出码。
    missing = examples / "does-not-exist"
    code, out, err = run_jar(java, jar, ["lint", str(missing)])
    gate.check("missing-root.exit2", code == 2 and "根目录不存在" in err, f"code={code} err={err.strip()}")

    with tempfile.TemporaryDirectory(prefix="octant-lint-empty-") as temp:
        code, out, err = run_jar(java, jar, ["lint", "--json", temp])
        empty_json = parse_json(gate, "empty.json.parse", out) or {}
        empty_issues = empty_json.get("issues", [])
        gate.check("empty-root.exit1", code == 1, f"code={code}")
        gate.check("empty-root.no-files", empty_json.get("files") == 0 and empty_json.get("errors") == 1
                   and len(empty_issues) == 1 and empty_issues[0].get("code") == "LINT_NO_FILES"
                   and empty_issues[0].get("severity") == "ERROR" and empty_issues[0].get("line") == 0,
                   empty_json)

    code, out, err = run_jar(java, jar, [])
    gate.check("usage.no-args", code == 2 and "用法" in err, f"code={code} err={err.strip()}")
    code, out, err = run_jar(java, jar, ["nope"])
    gate.check("usage.unknown-command", code == 2 and "未知子命令" in err, f"code={code} err={err.strip()}")
    code, out, err = run_jar(java, jar, ["lint", "--format", "xml", str(clean)])
    gate.check("usage.bad-format", code == 2 and "--format" in err, f"code={code} err={err.strip()}")
    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean)])
    gate.check("usage.simulate-missing-skill", code == 2 and "--skill" in err, f"code={code} err={err.strip()}")
    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/ember", "--targets", "abc"])
    gate.check("usage.simulate-bad-number", code == 2 and "--targets" in err, f"code={code} err={err.strip()}")

    # 6) simulate 成功路径：文本 + JSON 契约。
    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/ember"])
    gate.check("sim.ember.text.exit0", code == 0, f"code={code} err={err.strip()}")
    gate.check("sim.ember.text.body", "OCTANT SIMULATE clean/ember" in out
               and "result: SUCCESS failure=NONE" in out
               and "cost: energy=15 remaining=85 cooldownTicks=40 cooldownSet=true" in out
               and "effect: hits=1 damage=4 heal=0 truncated=false" in out
               and "targets: target-1=16/20" in out
               and "events=particle(preset=octant:frost-ring, shape=ring, particle=snowflake, count=24, centers=1)" in out
               and "余烬命中 ZOMBIE" in out
               and "stage#1 particle" in out, out)

    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/ember", "--json"])
    gate.check("sim.ember.json.exit0", code == 0, f"code={code} err={err.strip()}")
    ember = parse_json(gate, "sim.ember.json.parse", out)
    if ember is not None:
        gate.check("sim.ember.json.keys", set(ember.keys()) == EXPECTED_SIMULATE_KEYS, sorted(ember.keys()))
        gate.check("sim.ember.json.head", ember.get("tool") == "octant-lint" and ember.get("version") == version
                   and ember.get("command") == "simulate" and ember.get("skill") == "clean/ember", ember.get("skill"))
        gate.check("sim.ember.json.result", ember.get("success") is True and ember.get("failure") == "NONE"
                   and ember.get("message") == "" and ember.get("hits") == 1 and ember.get("energyCost") == 15
                   and ember.get("cooldownTicks") == 40 and ember.get("cooldownSet") is True
                   and ember.get("damageDealt") == 4 and ember.get("healDone") == 0
                   and ember.get("truncated") is False and "animations" not in ember, ember)
        gate.check("sim.ember.json.energy", ember.get("energy") == {"initial": 100, "cost": 15, "remaining": 85},
                   ember.get("energy"))
        gate.check("sim.ember.json.caster", ember.get("caster") == {"health": 20, "maxHealth": 20}, ember.get("caster"))
        gate.check("sim.ember.json.targets", ember.get("targets") == [
            {"id": "target-1", "health": 16, "maxHealth": 20, "alive": True}
        ], ember.get("targets"))
        timeline = ember.get("timeline", [])
        gate.check("sim.ember.json.timeline", len(timeline) == 1 and timeline[0].get("tick") == 0
                   and timeline[0].get("energy") == 85 and timeline[0].get("casterHealth") == 20
                   and timeline[0].get("vars") == {}, timeline)
        events = timeline[0].get("events", []) if timeline else []
        gate.check("sim.ember.json.events", [event.get("type") for event in events] == ["particle", "damage", "message"]
                   and events[0].get("preset") == "octant:frost-ring" and events[0].get("count") == 24
                   and events[1].get("target") == "target-1" and events[1].get("healthAfter") == 16
                   and events[2].get("text") == "余烬命中 ZOMBIE", events)
        gate.check("sim.ember.json.trace", isinstance(ember.get("trace"), list)
                   and "targets=1 trigger=api" in ember.get("trace", [])
                   and "particle preset=octant:frost-ring shape=ring count=24" in ember.get("trace", []),
                   ember.get("trace"))

    # 7) storm：条件/赋值/延迟/重复/概率时间线 + 动画采样。
    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/storm",
                                         "--targets", "2", "--seed", "0", "--animation", "ember_cast",
                                         "--animation-step", "6", "--json"])
    gate.check("sim.storm.json.exit0", code == 0, f"code={code} err={err.strip()}")
    storm = parse_json(gate, "sim.storm.json.parse", out) or {}
    timeline = storm.get("timeline", [])
    gate.check("sim.storm.result", storm.get("success") is True and storm.get("failure") == "NONE"
               and storm.get("hits") == 2 and storm.get("energyCost") == 30 and storm.get("damageDealt") == 12
               and storm.get("cooldownTicks") == 60 and storm.get("cooldownSet") is True
               and storm.get("energy") == {"initial": 100, "cost": 30, "remaining": 70}, storm)
    gate.check("sim.storm.targets", [t.get("health") for t in storm.get("targets", [])] == [14, 14],
               storm.get("targets"))
    gate.check("sim.storm.ticks", [sample.get("tick") for sample in timeline] == [0, 10, 15], timeline)
    tick0_types = [event.get("type") for event in timeline[0].get("events", [])] if timeline else []
    gate.check("sim.storm.tick0", tick0_types == ["require", "set-var", "condition", "particle", "damage", "damage", "delay"]
               and timeline[0].get("vars") == {"combo": 31}, [tick0_types, timeline[0].get("vars") if timeline else None])
    tick10_types = [event.get("type") for event in timeline[1].get("events", [])] if len(timeline) > 1 else []
    gate.check("sim.storm.tick10", tick10_types == ["repeat", "give-item", "sound"], tick10_types)
    tick15_types = [event.get("type") for event in timeline[2].get("events", [])] if len(timeline) > 2 else []
    tick15_probability = timeline[2]["events"][2] if len(timeline) > 2 and len(timeline[2].get("events", [])) > 2 else {}
    gate.check("sim.storm.tick15", tick15_types == ["give-item", "sound", "probability"]
               and tick15_probability.get("hit") is False and tick15_probability.get("chance") == 0.5, tick15_types)
    animations = storm.get("animations", {})
    cast = animations.get("octant:ember_cast", {}) if isinstance(animations, dict) else {}
    samples = cast.get("samples", [])
    gate.check("sim.storm.animation", set(animations.keys()) == {"octant:ember_cast"}
               and cast.get("durationTicks") == 24 and cast.get("loop") is False and cast.get("priority") == 10
               and cast.get("step") == 6
               and [sample.get("tick") for sample in samples] == [0, 6, 12, 18, 24]
               and samples[4].get("values") == {"radius": 2.4, "glow": 1}, cast)

    # 8) JSON 数字 6 位小数截断 + 动画步长自动/显式。
    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/ember",
                                         "--animation", "ember_cast", "--animation-step", "1", "--json"])
    rounded = parse_json(gate, "sim.round.json.parse", out) or {}
    rounded_samples = rounded.get("animations", {}).get("octant:ember_cast", {}).get("samples", [])
    tick1_radius = rounded_samples[1].get("values", {}).get("radius") if len(rounded_samples) > 1 else None
    gate.check("sim.round.6dp", code == 0 and len(rounded_samples) == 25 and tick1_radius == 0.707639
               and "0.707638888888889" not in out, f"code={code} tick1={tick1_radius}")

    # 9) CLI --var 自动解析布尔/数字/字符串并注入表达式与模板。
    with tempfile.TemporaryDirectory(prefix="octant-lint-vars-") as temp:
        workspace = pathlib.Path(temp) / "plugins" / "Octant"
        shutil.copytree(clean, workspace)
        script = workspace / "modules" / "script.yml"
        script.write_text(common.read_text(script).replace("    - combo\n", "    - combo\n    - flag\n"), encoding="utf-8")
        (workspace / "action" / "skills" / "vars.yml").write_text(
            """schema-version: 1
module: action
namespace: cli
trigger: sneak
target:
  type: self
pipeline:
  - condition:
      condition: "combo == 2 && flag == true && world == 'world'"
      then:
        - message:
            text: "vars ok {combo}"
      else:
        - message:
            text: "vars bad"
""",
            encoding="utf-8",
        )
        code, out, err = run_jar(java, jar, ["simulate", "--root", str(workspace), "--skill", "cli/vars",
                                             "--var", "combo=2", "--var", "flag=true", "--json"])
        vars_json = parse_json(gate, "sim.vars.json.parse", out) or {}
        vars_timeline = vars_json.get("timeline", [])
        vars_events = vars_timeline[0].get("events", []) if vars_timeline else []
        messages = [event for event in vars_events if event.get("type") == "message"]
        gate.check("sim.vars.result", code == 0 and messages and messages[0].get("text") == "vars ok 2"
                   and vars_timeline and vars_timeline[0].get("vars") == {"combo": 2, "flag": True},
                   f"code={code} events={vars_events} vars={vars_timeline[0].get('vars') if vars_timeline else None}")

    # 10) simulate 业务失败（退出码 1）与致命错误（退出码 2）。
    business = [
        ("permission", ["--permission", "false"], "PERMISSION", 100),
        ("energy", ["--energy", "10"], "ENERGY", 10),
        ("cooldown", ["--cooldown-remaining", "5"], "COOLDOWN", 100),
    ]
    for label, extra, failure, expected_remaining in business:
        code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/ember", *extra, "--json"])
        data = parse_json(gate, f"sim.fail.{label}.parse", out) or {}
        timeline = data.get("timeline", [])
        events = timeline[0].get("events", []) if timeline else []
        gate.check(f"sim.fail.{label}.exit1", code == 1, f"code={code} err={err.strip()}")
        gate.check(f"sim.fail.{label}.fields", data.get("success") is False and data.get("failure") == failure
                   and data.get("hits") == 0 and data.get("energyCost") == 0 and data.get("cooldownSet") is False
                   and data.get("damageDealt") == 0 and data.get("cooldownTicks") == 40
                   and data.get("energy", {}).get("cost") == 0
                   and data.get("energy", {}).get("remaining") == expected_remaining
                   and len(timeline) == 1 and timeline[0].get("tick") == 0
                   and len(events) == 1 and events[0].get("type") == "fail" and events[0].get("failure") == failure,
                   data)

    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/storm",
                                         "--targets", "1", "--energy", "10", "--json"])
    req = parse_json(gate, "sim.fail.require.parse", out) or {}
    gate.check("sim.fail.require", code == 1 and req.get("success") is False
               and req.get("failure") == "REQUIREMENT_NOT_MET" and req.get("message") == "能量或目标不足"
               and req.get("energy") == {"initial": 10, "cost": 0, "remaining": 10}
               and "require blocked: energy >= 20 && target_exists" in req.get("trace", []), req)

    code, out, err = run_jar(java, jar, ["simulate", "--root", str(clean), "--skill", "clean/storm",
                                         "--targets", "0", "--energy", "100", "--json"])
    target_missing = parse_json(gate, "sim.fail.target.parse", out) or {}
    gate.check("sim.fail.target", code == 1 and target_missing.get("failure") == "TARGET_MISSING"
               and target_missing.get("energy") == {"initial": 100, "cost": 0, "remaining": 100}, target_missing)

    fatal_cases = [
        ("unknown-skill", ["simulate", "--root", str(clean), "--skill", "clean/nope"], "未找到技能"),
        ("broken-skill", ["simulate", "--root", str(bad), "--skill", "badexpr"], "未通过离线编译"),
        ("unknown-animation", ["simulate", "--root", str(clean), "--skill", "clean/ember", "--animation", "nope"], "未知时间线"),
        ("energy-var", ["simulate", "--root", str(clean), "--skill", "clean/ember", "--var", "energy=5"], "energy"),
        ("too-many-targets", ["simulate", "--root", str(clean), "--skill", "clean/ember", "--targets", "300"], "模拟参数非法"),
        ("missing-root", ["simulate", "--root", str(missing), "--skill", "clean/ember"], "根目录不存在"),
    ]
    for label, args, needle in fatal_cases:
        code, out, err = run_jar(java, jar, args)
        gate.check(f"sim.fatal.{label}", code == 2 and needle in err, f"code={code} err={err.strip()}")

    # 11) Python 薄包装脚本：透传参数与退出码。
    wrapper = root / "tools" / "octant-lint.py"
    result = subprocess.run(
        [sys.executable, str(wrapper), "version"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace",
        timeout=60, check=False,
    )
    gate.check("wrapper.version", result.returncode == 0 and result.stdout.strip() == f"octant-lint {version}",
               f"code={result.returncode} out={result.stdout.strip()} err={result.stderr.strip()}")
    result = subprocess.run(
        [sys.executable, str(wrapper), "lint", "--strict", str(clean)],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace",
        timeout=60, check=False,
    )
    gate.check("wrapper.lint-clean", result.returncode == 0 and "octant-lint: OK" in result.stdout,
               f"code={result.returncode} out={result.stdout[-200:]} err={result.stderr[-200:]}")

    print(f"verify-lint: jar={jar.relative_to(root) if jar.is_relative_to(root) else jar}")
    return common.report("lint", gate.failures, f"lint: OK ({gate.count} checks)")


if __name__ == "__main__":
    sys.exit(main())
