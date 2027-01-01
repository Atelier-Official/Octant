#!/usr/bin/env python3
"""下游 starter 样例门禁：仓库坐标、描述符、非内部依赖、打出的 jar 与四端日志。

覆盖四层：
  1. 样例工程静态契约：只依赖 `cc.wecraft:octant-api` 仓库坐标、不引用根工程/本地 jar；
  2. 源码契约：仅 import `cc.wecraft.octant.api.*`，含启动版本门禁、能力位降级与菜单模型双构造；
  3. 可安装 jar：`plugin.yml`（Spigot `depend: [Octant]`）与 `paper-plugin.yml`
     （Paper `load: BEFORE` + `join-classpath: true`）版本已展开，且未 shade Octant/Bukkit/Adventure；
  4. 真实四端日志（`--logs`）：每份日志恰一次 `Downstream sample: passed=true`，逐键精确匹配。

典型用法：
  python tools/verify-downstream-sample.py
  python tools/verify-downstream-sample.py --self-test
  python tools/verify-downstream-sample.py --logs <4 logs> --expected 4
"""

from __future__ import annotations

import argparse
import pathlib
import re
import shutil
import sys
import tempfile
import zipfile

import verify_common as common

REPO_ROOT = common.REPO_ROOT
SAMPLE_DIR = REPO_ROOT / "examples" / "downstream-sample"
PLUGIN_NAME = "OctantDownstreamSample"
MAIN_CLASS = "cc.wecraft.sample.DownstreamSamplePlugin"
MODEL_ID = "scoria:vessel_rank_02"
EXPECTED_MODEL_DATA = 1001
TOP_TOKENS = (
    "passed=true",
    "versionGate=ok",
    "api={version}",
    "itemReady=true",
    "itemModelCap=true",
    "menuIcons=3",
    "legacyItemModel=false",
    "modeledItemModel=" + MODEL_ID,
    "customModelData=" + str(EXPECTED_MODEL_DATA),
    "modelMeta=true",
)


class Checker:
    def __init__(self) -> None:
        self.checks = 0
        self.failures: list[str] = []

    def check(self, condition: bool, message: str) -> bool:
        self.checks += 1
        if not condition:
            self.failures.append(message)
        return bool(condition)


def read_text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def repo_version() -> str:
    text = read_text(REPO_ROOT / "gradle.properties")
    match = re.search(r"(?m)^octantVersion\s*=\s*([^\s#]+)", text)
    return match.group(1) if match else ""


def strip_kotlin_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)//.*$", "", text)


def top_yaml_value(text: str, key: str) -> str | None:
    """读取顶层标量（忽略缩进行与注释），去掉一层单/双引号。"""
    match = re.search(rf"(?m)^{re.escape(key)}\s*:\s*(.+?)\s*(?:#.*)?$", text)
    if not match:
        return None
    value = match.group(1).strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in {"'", '"'}:
        value = value[1:-1]
    return value


def octant_block(paper_text: str) -> str:
    match = re.search(r"(?ms)^[ \t]+Octant:\s*\n((?:[ \t]+.*(?:\n|$))+)", paper_text)
    return match.group(1) if match else ""


def validate_project(root: pathlib.Path, version: str, checker: Checker) -> None:
    build = root / "build.gradle.kts"
    settings = root / "settings.gradle.kts"
    java_file = root / "src" / "main" / "java" / "cc" / "wecraft" / "sample" / "DownstreamSamplePlugin.java"
    plugin_yml = root / "src" / "main" / "resources" / "plugin.yml"
    paper_yml = root / "src" / "main" / "resources" / "paper-plugin.yml"

    for label, path in (
        ("build.gradle.kts", build),
        ("settings.gradle.kts", settings),
        ("DownstreamSamplePlugin.java", java_file),
        ("plugin.yml", plugin_yml),
        ("paper-plugin.yml", paper_yml),
    ):
        checker.check(path.is_file(), f"missing {label}: {path}")
    if not (build.is_file() and settings.is_file() and java_file.is_file()
            and plugin_yml.is_file() and paper_yml.is_file()):
        return

    build_text = read_text(build)
    settings_text = read_text(settings)
    java_text = read_text(java_file)
    plugin_text = read_text(plugin_yml)
    paper_text = read_text(paper_yml)
    build_code = strip_kotlin_comments(build_text)
    settings_code = strip_kotlin_comments(settings_text)

    # 1) 只走仓库坐标，绝不引用根工程或本地 libs jar；不 shade。
    checker.check("cc.wecraft:octant-api:$octantApiVersion" in build_code,
                  "build.gradle.kts must use compileOnly(\"cc.wecraft:octant-api:$octantApiVersion\")")
    checker.check('compileOnly("cc.wecraft:octant-api:' in build_code,
                  "octant-api must be declared compileOnly")
    for forbidden in ('project(":octant', 'files("libs', "shadowJar", 'implementation("cc.wecraft:octant-api'):
        checker.check(forbidden not in build_code, f"build.gradle.kts must not contain {forbidden!r}")
    checker.check('orElse("' + version + '")' in build_code,
                  f"build.gradle.kts default octantApiVersion must equal {version}")
    checker.check('filesMatching(listOf("plugin.yml", "paper-plugin.yml"))' in build_code,
                  "processResources must expand both plugin.yml and paper-plugin.yml")
    checker.check('expand("version" to octantApiVersion)' in build_code,
                  "processResources must expand ${version} with octantApiVersion")
    checker.check(f'archiveBaseName.set("{PLUGIN_NAME}")' in build_code,
                  "jar archiveBaseName must be OctantDownstreamSample")

    repo_idx = settings_code.find('uri(file("../../repo"))')
    local_idx = settings_code.find("mavenLocal()")
    checker.check(repo_idx >= 0, "settings.gradle.kts must point at ../../repo")
    checker.check(local_idx >= 0 and repo_idx >= 0 and repo_idx < local_idx,
                  "settings.gradle.kts must resolve ../../repo before mavenLocal()")
    checker.check("includeBuild" not in settings_code,
                  "settings.gradle.kts must not includeBuild the root project")

    # 2) 描述符：Spigot depend + Paper join-classpath，两份都保留版本占位符。
    checker.check(top_yaml_value(plugin_text, "name") == PLUGIN_NAME, "plugin.yml name mismatch")
    checker.check(top_yaml_value(plugin_text, "version") == "${version}",
                  "plugin.yml version must keep ${version} placeholder")
    checker.check(top_yaml_value(plugin_text, "main") == MAIN_CLASS, "plugin.yml main mismatch")
    checker.check(top_yaml_value(plugin_text, "api-version") == "1.21", "plugin.yml api-version mismatch")
    checker.check(re.search(r"(?m)^depend:\s*\[\s*Octant\s*\]", plugin_text) is not None,
                  "plugin.yml must declare depend: [Octant]")
    checker.check(re.search(r"(?m)^libraries\s*:", plugin_text) is None,
                  "plugin.yml must not declare libraries (do not bundle Octant)")

    checker.check(top_yaml_value(paper_text, "name") == PLUGIN_NAME, "paper-plugin.yml name mismatch")
    checker.check(top_yaml_value(paper_text, "version") == "${version}",
                  "paper-plugin.yml version must keep ${version} placeholder")
    checker.check(top_yaml_value(paper_text, "main") == MAIN_CLASS, "paper-plugin.yml main mismatch")
    checker.check(top_yaml_value(paper_text, "api-version") == "1.21", "paper-plugin.yml api-version mismatch")
    checker.check(re.search(r"(?m)^dependencies\s*:", paper_text) is not None and
                  re.search(r"(?m)^[ \t]+server\s*:", paper_text) is not None,
                  "paper-plugin.yml must declare dependencies.server")
    block = octant_block(paper_text)
    checker.check(bool(block), "paper-plugin.yml missing Octant dependency block")
    checker.check(re.search(r"(?m)^\s*load:\s*BEFORE\s*$", block) is not None,
                  "paper-plugin.yml Octant.load must be BEFORE")
    checker.check(re.search(r"(?m)^\s*required:\s*true\s*$", block) is not None,
                  "paper-plugin.yml Octant.required must be true")
    checker.check(re.search(r"(?m)^\s*join-classpath:\s*true\s*$", block) is not None,
                  "paper-plugin.yml Octant.join-classpath must be true")

    # 3) 源码：只依赖公开 API，具备门禁/能力位/双构造/可观测 marker。
    imports = re.findall(r"(?m)^import\s+([\w.]+)\s*;", java_text)
    octant_imports = [name for name in imports if name.startswith("cc.wecraft.octant.")]
    checker.check(bool(octant_imports), "source must import cc.wecraft.octant.api types")
    checker.check(all(name.startswith("cc.wecraft.octant.api.") for name in octant_imports),
                  "source has imports outside cc.wecraft.octant.api.*")
    checker.check("cc.wecraft.octant.internal" not in java_text, "source references internal package")
    checker.check("package cc.wecraft.sample;" in java_text and "extends JavaPlugin" in java_text,
                  "source must be a JavaPlugin in package cc.wecraft.sample")
    for token in (
        "Octant.isInstalled()",
        "ApiVersion.parse(",
        ".isAtLeast(ApiVersion.of(1, 3, 0))",
        "Capability.ITEM",
        "PlatformCapability.ITEM_MODEL",
        ".supports(PlatformCapability.ITEM_MODEL)",
        "legacyIcon()",
        "modeledIcon()",
        "withModelIcon()",
        ".withModel(",
        "matchesModeledMeta(",
        "Downstream sample: passed=true",
        "Downstream sample: passed=false",
    ):
        checker.check(token in java_text, f"source missing contract token: {token}")
    checker.check("new MenuIcon(" in java_text and "five-arg" in java_text and "seven-arg" in java_text,
                  "source must keep old 5-arg and new 7-arg MenuIcon fixtures")
    checker.check(java_text.count("Downstream sample: passed=true") == 1,
                  "source must emit passed=true marker exactly once")


def validate_jar(jar_path: pathlib.Path, version: str, checker: Checker) -> None:
    if not checker.check(jar_path.is_file(), f"distributable sample jar missing: {jar_path}"):
        return
    try:
        archive = zipfile.ZipFile(jar_path)
    except zipfile.BadZipFile:
        checker.check(False, f"not a zip/jar: {jar_path}")
        return
    with archive:
        names = archive.namelist()
        for required in ("plugin.yml", "paper-plugin.yml",
                         "cc/wecraft/sample/DownstreamSamplePlugin.class"):
            checker.check(required in names, f"jar missing entry: {required}")
        forbidden_prefixes = ("cc/wecraft/octant/", "org/bukkit/", "net/kyori/", "org/yaml/",
                              "com/mysql/", "org/sqlite/", "libs/", "META-INF/libraries/")
        shaded = [name for name in names if name.startswith(forbidden_prefixes)]
        checker.check(not shaded, f"jar contains shaded/bundled entries: {shaded[:5]}")
        checker.check(not any(name.endswith(".jar") for name in names),
                      "jar must not bundle nested jars")
        if "plugin.yml" in names:
            plugin_text = archive.read("plugin.yml").decode("utf-8", errors="replace")
            checker.check(top_yaml_value(plugin_text, "version") == version,
                          f"jar plugin.yml version must be expanded to {version}")
            checker.check(top_yaml_value(plugin_text, "name") == PLUGIN_NAME,
                          "jar plugin.yml name mismatch")
            checker.check(top_yaml_value(plugin_text, "main") == MAIN_CLASS,
                          "jar plugin.yml main mismatch")
            checker.check(re.search(r"(?m)^depend:\s*\[\s*Octant\s*\]", plugin_text) is not None,
                          "jar plugin.yml missing depend: [Octant]")
            checker.check("${version}" not in plugin_text, "jar plugin.yml retained ${version}")
        if "paper-plugin.yml" in names:
            paper_text = archive.read("paper-plugin.yml").decode("utf-8", errors="replace")
            checker.check(top_yaml_value(paper_text, "version") == version,
                          f"jar paper-plugin.yml version must be expanded to {version}")
            block = octant_block(paper_text)
            checker.check(re.search(r"(?m)^\s*load:\s*BEFORE\s*$", block) is not None and
                          re.search(r"(?m)^\s*required:\s*true\s*$", block) is not None and
                          re.search(r"(?m)^\s*join-classpath:\s*true\s*$", block) is not None,
                          "jar paper-plugin.yml Octant dependency must be BEFORE/required/join-classpath")
            checker.check("${version}" not in paper_text, "jar paper-plugin.yml retained ${version}")
        class_entry = "cc/wecraft/sample/DownstreamSamplePlugin.class"
        if class_entry in names:
            blob = archive.read(class_entry)
            for forbidden in (b"cc/wecraft/octant/internal", b"cc/wecraft/octant/Simple",
                              b"cc/wecraft/octant/OctantPlugin", b"cc/wecraft/octant/platform/"):
                checker.check(forbidden not in blob,
                              f"compiled class references internal type {forbidden.decode()}")
            checker.check(b"cc/wecraft/octant/api/Octant" in blob,
                          "compiled class must reference public cc.wecraft.octant.api.Octant")
            checker.check(b"Downstream sample: passed=true" in blob,
                          "compiled class missing runtime marker")


def strip_color(line: str) -> str:
    return re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", re.sub(r"§.", "", line)).rstrip("\r\n")


def validate_logs(logs: list[pathlib.Path], expected: int, version: str, checker: Checker) -> None:
    checker.check(expected > 0 and len(logs) == expected,
                  f"expected {expected} logs, got {len(logs)}")
    if expected <= 0:
        return
    expected_tokens = [token.format(version=version) for token in TOP_TOKENS]
    for log_path in logs:
        if not checker.check(log_path.is_file(), f"missing log: {log_path}"):
            continue
        lines = [strip_color(line) for line in read_text(log_path).splitlines()]
        marker_lines = [line for line in lines if "Downstream sample: passed=" in line]
        passed_true = [line for line in lines if "Downstream sample: passed=true" in line]
        passed_false = [line for line in lines if "Downstream sample: passed=false" in line]
        checker.check(len(passed_true) == 1,
                      f"{log_path.name}: expected exactly 1 passed=true line, got {len(passed_true)}")
        checker.check(len(passed_false) == 0,
                      f"{log_path.name}: found passed=false line")
        checker.check(len(marker_lines) == 1,
                      f"{log_path.name}: expected exactly 1 Downstream sample marker, got {len(marker_lines)}")
        checker.check(any(re.search(rf"Enabling {PLUGIN_NAME} v{re.escape(version)}", line)
                          for line in lines),
                      f"{log_path.name}: missing plugin enable line")
        checker.check(any("Octant ready: 17 module(s)" in line for line in lines),
                      f"{log_path.name}: missing Octant ready: 17 module(s)")
        checker.check(any(re.search(r"Octant doctor.*FAIL=0.*verdict=PASS", line)
                          for line in lines),
                      f"{log_path.name}: missing doctor PASS verdict")
        if len(passed_true) == 1:
            line = passed_true[0]
            idx = line.find("Downstream sample: ")
            payload = line[idx + len("Downstream sample: "):].strip()
            pairs = [part.strip() for part in payload.split(",")]
            tokens: list[str] = []
            keys: list[str] = []
            malformed = False
            for part in pairs:
                if "=" not in part:
                    malformed = True
                    break
                key, value = part.split("=", 1)
                keys.append(key.strip())
                tokens.append(f"{key.strip()}={value.strip()}")
            checker.check(not malformed and len(keys) == len(set(keys)),
                          f"{log_path.name}: malformed/duplicate marker fields: {payload!r}")
            checker.check(tokens == expected_tokens,
                          f"{log_path.name}: marker tokens mismatch: {tokens!r} != {expected_tokens!r}")


def validate_jars_logs_only(logs: list[pathlib.Path], expected: int, version: str) -> int:
    checker = Checker()
    validate_logs(logs, expected, version, checker)
    if checker.failures:
        for failure in checker.failures:
            print(f"downstream-sample: {failure}", file=sys.stderr)
        return 1
    print(f"downstream-sample logs: OK ({checker.checks} checks, {len(logs)} logs)")
    return 0


def replace_text(path: pathlib.Path, old: str, new: str) -> None:
    text = read_text(path)
    if old not in text:
        raise RuntimeError(f"mutation fixture missing {old!r} in {path}")
    path.write_text(text.replace(old, new, 1), encoding="utf-8", newline="\n")


def copy_project(src: pathlib.Path, dst: pathlib.Path) -> None:
    shutil.copytree(src, dst, ignore=shutil.ignore_patterns("build", ".gradle"))


def make_jar_variant(src_jar: pathlib.Path, dst_jar: pathlib.Path, mutation: str, version: str) -> None:
    with zipfile.ZipFile(src_jar) as source, zipfile.ZipFile(dst_jar, "w", zipfile.ZIP_DEFLATED) as target:
        for item in source.infolist():
            data = source.read(item.filename)
            if mutation == "descriptor-not-expanded" and item.filename == "plugin.yml":
                data = data.replace(f"version: '{version}'".encode("utf-8"), b"version: '${version}'")
            if mutation == "internal-ref" and item.filename == "cc/wecraft/sample/DownstreamSamplePlugin.class":
                data = data + b"cc/wecraft/octant/internal/SimpleInternal"
            target.writestr(item, data)
        if mutation == "shade-octant":
            target.writestr("cc/wecraft/octant/api/Octant.class", b"shaded")


def self_test(version: str, jar_path: pathlib.Path) -> int:
    temp_root = pathlib.Path(tempfile.mkdtemp(prefix="octant-downstream-selftest-"))
    rejected = 0
    total = 0
    try:
        baseline = temp_root / "baseline"
        copy_project(SAMPLE_DIR, baseline)
        base_checker = Checker()
        validate_project(baseline, version, base_checker)
        if base_checker.failures:
            for failure in base_checker.failures:
                print(f"downstream-sample: self-test baseline failure: {failure}", file=sys.stderr)
            return 1
        print(f"downstream-sample: self-test baseline OK ({base_checker.checks} checks)")

        def project_negative(label: str, mutate) -> None:
            nonlocal rejected, total
            total += 1
            case = temp_root / label
            copy_project(SAMPLE_DIR, case)
            mutate(case)
            checker = Checker()
            validate_project(case, version, checker)
            if checker.failures:
                rejected += 1
            else:
                print(f"downstream-sample: negative case NOT rejected: {label}", file=sys.stderr)

        project_negative("build-project-ref", lambda d: replace_text(
            d / "build.gradle.kts", 'val octantApiVersion =',
            'val badRef = project(":octant-api")\nval octantApiVersion ='))
        project_negative("build-local-libs", lambda d: replace_text(
            d / "build.gradle.kts", 'val octantApiVersion =',
            'val badLocal = files("libs/octant-api-1.3.0.jar")\nval octantApiVersion ='))
        project_negative("build-no-expand", lambda d: replace_text(
            d / "build.gradle.kts", 'expand("version" to octantApiVersion)', '// expand removed'))
        project_negative("settings-wrong-repo", lambda d: replace_text(
            d / "settings.gradle.kts", 'uri(file("../../repo"))', 'uri(file("../repo"))'))
        project_negative("spigot-no-depend", lambda d: replace_text(
            d / "src/main/resources/plugin.yml", "depend: [Octant]", "depend: []"))
        project_negative("spigot-libraries", lambda d: replace_text(
            d / "src/main/resources/plugin.yml", "depend: [Octant]",
            "depend: [Octant]\nlibraries:\n  - cc.wecraft:octant-api:1.3.0"))
        project_negative("paper-no-join", lambda d: replace_text(
            d / "src/main/resources/paper-plugin.yml", "join-classpath: true", "join-classpath: false"))
        project_negative("paper-wrong-order", lambda d: replace_text(
            d / "src/main/resources/paper-plugin.yml", "load: BEFORE", "load: AFTER"))
        project_negative("paper-required-false", lambda d: replace_text(
            d / "src/main/resources/paper-plugin.yml", "required: true", "required: false"))
        project_negative("descriptor-expanded-manually", lambda d: replace_text(
            d / "src/main/resources/plugin.yml", "version: '${version}'", f"version: '{version}'"))
        project_negative("java-internal-import", lambda d: replace_text(
            d / "src/main/java/cc/wecraft/sample/DownstreamSamplePlugin.java",
            "import cc.wecraft.octant.api.Octant;",
            "import cc.wecraft.octant.api.Octant;\nimport cc.wecraft.octant.internal.SimpleInternal;"))
        project_negative("java-weak-version-gate", lambda d: replace_text(
            d / "src/main/java/cc/wecraft/sample/DownstreamSamplePlugin.java",
            ".isAtLeast(ApiVersion.of(1, 3, 0))", ".isAtLeast(ApiVersion.of(1, 0, 0))"))
        project_negative("java-no-capability-check", lambda d: replace_text(
            d / "src/main/java/cc/wecraft/sample/DownstreamSamplePlugin.java",
            ".supports(PlatformCapability.ITEM_MODEL)", ".supports(PlatformCapability.CORE)"))
        project_negative("java-no-marker", lambda d: replace_text(
            d / "src/main/java/cc/wecraft/sample/DownstreamSamplePlugin.java",
            "Downstream sample: passed=true", "Downstream sample: ok"))

        # jar 负样本：要求先构建样例 jar；gate 默认也需要它。
        if not jar_path.is_file():
            print(f"downstream-sample: self-test requires built sample jar: {jar_path}", file=sys.stderr)
            return 1
        base_jar_checker = Checker()
        validate_jar(jar_path, version, base_jar_checker)
        if base_jar_checker.failures:
            for failure in base_jar_checker.failures:
                print(f"downstream-sample: self-test jar failure: {failure}", file=sys.stderr)
            return 1
        print(f"downstream-sample: self-test jar baseline OK ({base_jar_checker.checks} checks)")

        def jar_negative(label: str, mutation: str) -> None:
            nonlocal rejected, total
            total += 1
            variant = temp_root / f"{label}.jar"
            make_jar_variant(jar_path, variant, mutation, version)
            checker = Checker()
            validate_jar(variant, version, checker)
            if checker.failures:
                rejected += 1
            else:
                print(f"downstream-sample: negative case NOT rejected: {label}", file=sys.stderr)

        jar_negative("jar-shaded-octant", "shade-octant")
        jar_negative("jar-descriptor-not-expanded", "descriptor-not-expanded")
        jar_negative("jar-internal-ref", "internal-ref")

        # 日志负样本：先造一份合格日志，再逐项破坏。
        good_marker = (f"[{PLUGIN_NAME}] Downstream sample: "
                       + ", ".join(token.format(version=version) for token in TOP_TOKENS))
        good_log = "\n".join([
            f"[{PLUGIN_NAME}] Enabling {PLUGIN_NAME} v{version}",
            "Config loaded: 17/17 module(s) enabled in octant.yml",
            "Octant ready: 17 module(s)",
            good_marker,
            "Octant doctor | PASS=9 WARN=0 FAIL=0 | verdict=PASS",
        ]) + "\n"
        base_log_path = temp_root / "good.log"
        base_log_path.write_text(good_log, encoding="utf-8", newline="\n")
        log_checker = Checker()
        validate_logs([base_log_path], 1, version, log_checker)
        if log_checker.failures:
            for failure in log_checker.failures:
                print(f"downstream-sample: self-test log baseline failure: {failure}", file=sys.stderr)
            return 1
        print(f"downstream-sample: self-test log baseline OK ({log_checker.checks} checks)")

        def log_negative(label: str, text: str) -> None:
            nonlocal rejected, total
            total += 1
            path = temp_root / f"{label}.log"
            path.write_text(text, encoding="utf-8", newline="\n")
            checker = Checker()
            validate_logs([path], 1, version, checker)
            if checker.failures:
                rejected += 1
            else:
                print(f"downstream-sample: negative case NOT rejected: {label}", file=sys.stderr)

        log_negative("log-missing-marker", good_log.replace(good_marker, ""))
        log_negative("log-passed-false", good_log + "[OctantDownstreamSample] Downstream sample: passed=false, reason=x\n")
        log_negative("log-duplicate-marker", good_log + good_marker + "\n")
        log_negative("log-wrong-api", good_log.replace(f"api={version}", "api=1.2.0"))
        log_negative("log-missing-token", good_log.replace(", modelMeta=true", ""))
        log_negative("log-doctor-fail", good_log.replace("verdict=PASS", "verdict=FAIL").replace("FAIL=0", "FAIL=1"))
    finally:
        shutil.rmtree(temp_root, ignore_errors=True)

    if rejected != total:
        print(f"downstream-sample: self-test FAILED ({rejected}/{total} rejected)", file=sys.stderr)
        return 1
    print(f"downstream-sample: self-test OK ({total} negative cases rejected)")
    return 0


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant downstream sample gate")
    parser.add_argument("--root", default=str(SAMPLE_DIR))
    parser.add_argument("--jar", default=None)
    parser.add_argument("--logs", nargs="+", default=None)
    parser.add_argument("--expected", type=int, default=0)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    root = common.resolve_input(args.root)
    version = repo_version()
    if not version:
        print("downstream-sample: FAILED (cannot read octantVersion from gradle.properties)", file=sys.stderr)
        return 2
    jar_path = pathlib.Path(args.jar) if args.jar else (
        root / "build" / "libs" / f"{PLUGIN_NAME}-{version}.jar")

    if args.logs:
        logs = [common.resolve_input(value) for value in args.logs]
        return validate_jars_logs_only(logs, args.expected, version)
    if args.self_test:
        return self_test(version, jar_path)

    checker = Checker()
    validate_project(root, version, checker)
    validate_jar(jar_path, version, checker)
    if checker.failures:
        for failure in checker.failures:
            print(f"downstream-sample: {failure}", file=sys.stderr)
        print(f"downstream-sample: FAILED ({len(checker.failures)} failures / {checker.checks} checks)",
              file=sys.stderr)
        return 1
    print(f"downstream-sample: OK ({checker.checks} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
