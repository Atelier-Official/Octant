#!/usr/bin/env python3
"""真实下游同版接入门禁：Scoria 1.0.0 与 Veyra 0.8.0 对当前 Octant 1.3.0。

与自带 `examples/downstream-sample` 不同，本门禁直接检查两个真实第三方下游仓库：
  1. 静态契约：两仓库 `libs/octant-api-<octantVersion>.jar` 与 Octant 当前发布 API
     jar 逐字节一致；源码只 import `cc.wecraft.octant.api.*`，不引用任何内部/实现包；
     Paper `paper-plugin.yml` 声明 Octant `BEFORE/required/join-classpath`，Spigot
     `plugin.yml` 声明 `depend: [Octant]`，版本占位符 `${version}` 由 Gradle 展开；
  2. 隔离构建（`--build`）：从两仓库 `git archive <ref>` 导出干净快照（不读取、不修改
     开发者工作区），用 JDK 21 实际执行 Gradle 全量测试与 jar 打包；要求测试 0 失败、
     0 错误、0 跳过且不少于登记下限（Scoria >=106 套件/478 条，Veyra >=58 套件/346 条）；
  3. 产物契约：打出的下游 jar 描述符版本已展开、主类存在、不含 `cc/wecraft/octant/**`，
     主类字节只引用公开 API；Scoria 必须带 `scoria-build.json`；
  4. 四端日志（`--logs ... --expected 4`）：Paper/Spigot × 1.21.11/26.3 真实加载
     Octant 1.3.0 + Veyra 0.8.0 + Scoria 1.0.0，逐项核对两个插件均启用、Veyra 9/9 模块
     且 problems=0、Scoria 内容包 54/6/31、`octant doctor` PASS=9 WARN=0 FAIL=0。

典型用法：
  python tools/verify-real-downstream.py                       # 静态契约（干净 git archive HEAD 快照）
  python tools/verify-real-downstream.py --build --offline     # 干净快照构建 + 测试 + jar
  python tools/verify-real-downstream.py --logs <4 logs> --expected 4
  python tools/verify-real-downstream.py --self-test           # 自包含夹具与负样本
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile

import verify_common as common

REPO_ROOT = common.REPO_ROOT
DEFAULT_BUILD_OUT = REPO_ROOT / ".runtime-test" / "real-downstream-build"
DEFAULT_SCORIA = REPO_ROOT.parent / "Scoria"
DEFAULT_VEYRA = REPO_ROOT.parent / "Veyra"
SCORIA_VERSION = "1.0.0"
VEYRA_VERSION = "0.8.0"
DEFAULT_REF = "HEAD"

SPECS: dict[str, dict[str, object]] = {
    "Scoria": {
        "repo_name": "Scoria",
        "expected_version": SCORIA_VERSION,
        "version_key": "scoriaVersion",
        "plugin_name": "Scoria",
        "main_class": "cc.wecraft.scoria.plugin.ScoriaPlugin",
        "main_class_entry": "cc/wecraft/scoria/plugin/ScoriaPlugin.class",
        "main_source": "plugin/src/main/java/cc/wecraft/scoria/plugin/ScoriaPlugin.java",
        "plugin_yml": "plugin/src/main/resources/plugin.yml",
        "paper_yml": "plugin/src/main/resources/paper-plugin.yml",
        "build_files": ["plugin/build.gradle.kts"],
        "source_roots": [
            "api/src/main/java", "api/src/test/java",
            "plugin/src/main/java", "plugin/src/test/java",
        ],
        "main_source_roots": ["plugin/src/main/java", "api/src/main/java"],
        "test_roots": ["plugin/build/test-results/test"],
        "gradle_tasks": [":api:test", ":plugin:test", ":plugin:jar"],
        "jar_rel": "plugin/build/libs/scoria-plugin-{version}.jar",
        "archive_base": "scoria-plugin",
        "min_suites": 106,
        "min_tests": 478,
        "required_api_tokens": ["Octant.isInstalled()", "MenuIcon", "DataService", "WorkService"],
        "required_jar_entries": ["scoria-build.json"],
        "license_file": True,
    },
    "Veyra": {
        "repo_name": "Veyra",
        "expected_version": VEYRA_VERSION,
        "version_key": "veyraVersion",
        "plugin_name": "Veyra",
        "main_class": "cc.wecraft.veyra.VeyraPlugin",
        "main_class_entry": "cc/wecraft/veyra/VeyraPlugin.class",
        "main_source": "veyra/src/common/java/cc/wecraft/veyra/VeyraPlugin.java",
        "plugin_yml": "veyra/src/main/resources/plugin.yml",
        "paper_yml": "veyra/src/main/resources/paper-plugin.yml",
        "build_files": ["veyra/build.gradle.kts"],
        "source_roots": ["veyra/src/common/java", "veyra/src/test/java"],
        "main_source_roots": ["veyra/src/common/java"],
        "test_roots": ["veyra/build/test-results/test"],
        "gradle_tasks": ["test", "jar"],
        "jar_rel": "veyra/build/libs/Veyra-{version}.jar",
        "archive_base": "Veyra",
        "min_suites": 58,
        "min_tests": 346,
        "required_api_tokens": ["Ledger", "TicketService", "MenuService", "DataService"],
        "required_jar_entries": [],
        "license_file": False,
    },
}

FORBIDDEN_SOURCE_PACKAGES = (
    "cc.wecraft.octant.internal",
    "cc.wecraft.octant.core",
    "cc.wecraft.octant.OctantPlugin",
    "cc.wecraft.octant.module",
)
FORBIDDEN_JAR_PREFIXES = ("cc/wecraft/octant/",)
FORBIDDEN_LOG_FATALS = (
    "NoClassDefFoundError",
    "NoSuchMethodError",
    "ClassNotFoundException",
    "IncompatibleClassChangeError",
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


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def repo_version() -> str:
    match = re.search(r"(?m)^octantVersion\s*=\s*([^\s#]+)", read_text(REPO_ROOT / "gradle.properties"))
    return match.group(1) if match else ""


def strip_kotlin_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"(?m)//.*$", "", text)


def top_yaml_value(text: str, key: str) -> str | None:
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


def gradle_property(text: str, key: str) -> str:
    match = re.search(rf"(?m)^{re.escape(key)}\s*=\s*([^\s#]+)", text)
    return match.group(1) if match else ""


def rel_or_abs(path: pathlib.Path) -> str:
    try:
        return path.resolve().relative_to(REPO_ROOT).as_posix()
    except ValueError:
        return str(path.resolve())


def list_java_files(root: pathlib.Path) -> list[pathlib.Path]:
    if not root.is_dir():
        return []
    return sorted(p for p in root.rglob("*.java") if p.is_file())


def validate_project(root: pathlib.Path, spec: dict[str, object], octant_api_jar: pathlib.Path,
                     checker: Checker) -> dict[str, object]:
    """静态检查下游工程；octant_api_jar 是 Octant 当前发布的 octant-api jar。"""
    info: dict[str, object] = {}
    name = str(spec["repo_name"])
    checker.check(root.is_dir(), f"{name}: missing repo directory: {root}")
    if not root.is_dir():
        return info

    props = root / "gradle.properties"
    checker.check(props.is_file(), f"{name}: missing gradle.properties")
    version = gradle_property(read_text(props), str(spec["version_key"])) if props.is_file() else ""
    info["version"] = version
    checker.check(bool(re.fullmatch(r"\d+\.\d+\.\d+", version)),
                  f"{name}: version must be x.y.z, got {version!r}")
    checker.check(version == str(spec["expected_version"]),
                  f"{name}: expected pinned version {spec['expected_version']}, got {version!r}")

    # 1) 契约 jar 与 Octant 当前 API 逐字节一致。
    downstream_api = root / "libs" / octant_api_jar.name
    checker.check(octant_api_jar.is_file(), f"Octant API jar missing: {octant_api_jar}")
    checker.check(downstream_api.is_file(), f"{name}: missing libs/{octant_api_jar.name}")
    if octant_api_jar.is_file() and downstream_api.is_file():
        expected_sha = sha256_file(octant_api_jar)
        actual_sha = sha256_file(downstream_api)
        info["apiJarSha256"] = actual_sha
        checker.check(actual_sha == expected_sha,
                      f"{name}: libs/{octant_api_jar.name} sha256 {actual_sha} != Octant {expected_sha}")
    sums = root / "libs" / "SHA256SUMS.txt"
    if sums.is_file() and downstream_api.is_file():
        listed = None
        for line in read_text(sums).splitlines():
            parts = line.strip().split()
            if len(parts) >= 2 and parts[-1] == downstream_api.name:
                listed = parts[0].lower()
                break
        checker.check(listed == sha256_file(downstream_api),
                      f"{name}: libs/SHA256SUMS.txt entry for {downstream_api.name} missing/mismatched")

    # 2) 构建脚本：Octant API 必须 compileOnly，不 shade，processResources 展开版本。
    build_texts: list[str] = []
    for rel in spec["build_files"]:
        build = root / rel
        checker.check(build.is_file(), f"{name}: missing build file {rel}")
        if build.is_file():
            text = strip_kotlin_comments(read_text(build))
            build_texts.append(text)
            jar_ref = f"octant-api-{repo_version()}.jar"
            lines = text.splitlines()
            checker.check(any("compileOnly" in line and jar_ref in line for line in lines),
                          f"{name}: {rel} must declare compileOnly Octant API {jar_ref}")
            checker.check(not any("implementation" in line and jar_ref in line for line in lines),
                          f"{name}: {rel} must not use implementation for {jar_ref}")
            checker.check("shadowJar" not in text and "com.github.johnrengelman.shadow" not in text,
                          f"{name}: {rel} must not use shadow packaging")
            checker.check('filesMatching(listOf("plugin.yml", "paper-plugin.yml"))' in text,
                          f"{name}: {rel} must expand plugin.yml and paper-plugin.yml")
            checker.check('expand("version" to' in text,
                          f"{name}: {rel} must expand ${{version}} in processResources")
            checker.check(f'archiveBaseName.set("{spec["archive_base"]}")' in text,
                          f"{name}: {rel} jar archiveBaseName must be {spec['archive_base']}")
    info["buildFiles"] = list(spec["build_files"])

    # 3) 双描述符契约。
    plugin_text = ""
    paper_text = ""
    for key, label in (("plugin_yml", "plugin.yml"), ("paper_yml", "paper-plugin.yml")):
        path = root / str(spec[key])
        checker.check(path.is_file(), f"{name}: missing {label} ({spec[key]})")
        text = read_text(path) if path.is_file() else ""
        if key == "plugin_yml":
            plugin_text = text
        else:
            paper_text = text
        checker.check(top_yaml_value(text, "name") == spec["plugin_name"],
                      f"{name}: {label} name mismatch")
        checker.check(top_yaml_value(text, "version") == "${version}",
                      f"{name}: {label} version must keep ${{version}} placeholder")
        checker.check(top_yaml_value(text, "main") == spec["main_class"],
                      f"{name}: {label} main mismatch")
        checker.check(top_yaml_value(text, "api-version") == "1.21",
                      f"{name}: {label} api-version mismatch")
    checker.check(re.search(r"(?m)^depend:\s*\[\s*Octant\s*\]", plugin_text) is not None,
                  f"{name}: plugin.yml must declare depend: [Octant]")
    checker.check(re.search(r"(?m)^[ \t]+server\s*:", paper_text) is not None,
                  f"{name}: paper-plugin.yml must declare dependencies.server")
    block = octant_block(paper_text)
    checker.check(bool(block), f"{name}: paper-plugin.yml missing Octant dependency block")
    checker.check(re.search(r"(?m)^\s*load:\s*BEFORE\s*$", block) is not None,
                  f"{name}: paper-plugin.yml Octant.load must be BEFORE")
    checker.check(re.search(r"(?m)^\s*required:\s*true\s*$", block) is not None,
                  f"{name}: paper-plugin.yml Octant.required must be true")
    checker.check(re.search(r"(?m)^\s*join-classpath:\s*true\s*$", block) is not None,
                  f"{name}: paper-plugin.yml Octant.join-classpath must be true")

    # 4) 源码只引用公开 API，并真的用到了 Octant 服务。
    main_source = root / str(spec["main_source"])
    checker.check(main_source.is_file(), f"{name}: missing main source {spec['main_source']}")
    all_java: list[pathlib.Path] = []
    for rel in spec["source_roots"]:
        all_java.extend(list_java_files(root / rel))
    checker.check(bool(all_java), f"{name}: no Java sources found")
    texts = {path: read_text(path) for path in all_java}
    combined = "\n".join(texts.values())
    imports = re.findall(r"(?m)^\s*import\s+(?:static\s+)?([\w.]+)\s*;", combined)
    octant_imports = [imp for imp in imports if imp.startswith("cc.wecraft.octant.")]
    checker.check(len(octant_imports) > 0, f"{name}: no cc.wecraft.octant.* imports found")
    bad_imports = sorted({imp for imp in octant_imports if not imp.startswith("cc.wecraft.octant.api.")})
    checker.check(not bad_imports, f"{name}: imports outside cc.wecraft.octant.api.*: {bad_imports[:5]}")
    for forbidden in FORBIDDEN_SOURCE_PACKAGES:
        hits = [path.name for path, text in texts.items() if forbidden in text]
        checker.check(not hits, f"{name}: source references {forbidden}: {hits[:3]}")
    main_texts = "\n".join(read_text(p) for rel in spec["main_source_roots"]
                           for p in list_java_files(root / rel))
    for token in spec["required_api_tokens"]:
        checker.check(token in main_texts, f"{name}: main sources missing public API usage token {token!r}")
    packages = sorted({imp.rsplit(".", 1)[0] for imp in octant_imports})
    info.update({
        "javaFiles": len(all_java),
        "octantImports": len(octant_imports),
        "apiPackages": packages,
    })
    return info


def export_clean_copy(repo: pathlib.Path, ref: str, dest: pathlib.Path) -> tuple[str, pathlib.Path]:
    """用 git archive 导出指定提交到独立目录，绝不修改/读取开发者工作区内容。"""
    commit = subprocess.check_output(
        ["git", "-C", str(repo), "rev-parse", ref], text=True, encoding="utf-8", errors="replace").strip()
    zip_path = dest.parent / f"{dest.name}-{ref}.zip"
    if dest.exists():
        shutil.rmtree(dest)
    dest.mkdir(parents=True, exist_ok=True)
    archive = subprocess.run(
        ["git", "-C", str(repo), "archive", "--format=zip", "-o", str(zip_path), ref],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    if archive.returncode != 0:
        raise RuntimeError(f"git archive {repo} {ref} failed: {archive.stdout.strip()}")
    with zipfile.ZipFile(zip_path) as zf:
        zf.extractall(dest)
    zip_path.unlink(missing_ok=True)
    return commit, dest


def find_gradle_wrapper(work: pathlib.Path) -> list[str]:
    if os.name == "nt":
        bat = work / "gradlew.bat"
        if not bat.is_file():
            raise RuntimeError(f"missing gradlew.bat in {work}")
        return [str(bat)]
    sh = work / "gradlew"
    if not sh.is_file():
        raise RuntimeError(f"missing gradlew in {work}")
    return ["sh", str(sh)]


def resolve_java_home(value: str | None) -> pathlib.Path:
    javac, _ = common.find_jdk(value)
    if javac is None:
        raise RuntimeError("JDK 21 not found; pass --java-home")
    home = javac.parent.parent
    if common.tool_in_home(home, "java") is None:
        raise RuntimeError(f"java executable missing under {home}")
    return home


def run_build(work: pathlib.Path, spec: dict[str, object], java_home: pathlib.Path,
              offline: bool, out: pathlib.Path, timeout: int = 600) -> dict[str, object]:
    name = str(spec["repo_name"])
    logs = out / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    log_path = logs / f"{name}-gradle.log"
    command = find_gradle_wrapper(work) + list(spec["gradle_tasks"]) + [
        "--console=plain", "--no-daemon", "--rerun-tasks", "--no-build-cache",
    ]
    if offline:
        command.append("--offline")
    env = os.environ.copy()
    env["JAVA_HOME"] = str(java_home)
    env["PATH"] = str(java_home / "bin") + os.pathsep + env.get("PATH", "")
    started = time.monotonic()
    try:
        result = subprocess.run(
            command, cwd=str(work), env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, encoding="utf-8", errors="replace", timeout=timeout)
        output = result.stdout or ""
        code = result.returncode
    except subprocess.TimeoutExpired as error:
        output = (error.stdout or "") if isinstance(error.stdout, str) else ""
        output += f"\n[timeout after {timeout}s]\n"
        code = -1
    log_path.write_text(output, encoding="utf-8", newline="\n")
    return {
        "command": command,
        "exitCode": code,
        "log": rel_or_abs(log_path),
        "elapsedSec": round(time.monotonic() - started, 3),
        "tail": "\n".join(output.splitlines()[-15:]),
    }


def collect_tests(work: pathlib.Path, spec: dict[str, object], checker: Checker,
                  min_suites: int | None = None, min_tests: int | None = None) -> dict[str, int]:
    name = str(spec["repo_name"])
    suites = tests = failures = errors = skipped = xml_files = 0
    for rel in spec["test_roots"]:
        root = work / rel
        if not root.is_dir():
            checker.check(False, f"{name}: missing test results directory {rel}")
            continue
        for xml_path in sorted(root.glob("TEST-*.xml")):
            xml_files += 1
            try:
                tree = ET.parse(xml_path)
            except ET.ParseError as error:
                checker.check(False, f"{name}: malformed test XML {xml_path.name}: {error}")
                continue
            root_el = tree.getroot()
            suite_els = [root_el] if root_el.tag == "testsuite" else list(root_el.findall("testsuite"))
            if not suite_els:
                checker.check(False, f"{name}: test XML without testsuite: {xml_path.name}")
                continue
            for suite in suite_els:
                suites += 1
                for attr, bucket in (("tests", "tests"), ("failures", "failures"),
                                     ("errors", "errors"), ("skipped", "skipped")):
                    value = int(suite.attrib.get(attr, "0") or 0)
                    if bucket == "tests":
                        tests += value
                    elif bucket == "failures":
                        failures += value
                    elif bucket == "errors":
                        errors += value
                    else:
                        skipped += value
    expected_suites = int(spec["min_suites"] if min_suites is None else min_suites)
    expected_tests = int(spec["min_tests"] if min_tests is None else min_tests)
    checker.check(xml_files > 0, f"{name}: no test XML files produced")
    checker.check(suites >= expected_suites,
                  f"{name}: suites {suites} < registered minimum {expected_suites}")
    checker.check(tests >= expected_tests,
                  f"{name}: tests {tests} < registered minimum {expected_tests}")
    checker.check(failures == 0, f"{name}: test failures={failures}")
    checker.check(errors == 0, f"{name}: test errors={errors}")
    checker.check(skipped == 0, f"{name}: test skipped={skipped}")
    return {"xmlFiles": xml_files, "suites": suites, "tests": tests,
            "failures": failures, "errors": errors, "skipped": skipped}


def validate_artifact(work: pathlib.Path, spec: dict[str, object], version: str,
                      checker: Checker) -> dict[str, object]:
    name = str(spec["repo_name"])
    jar_path = work / str(spec["jar_rel"]).format(version=version)
    info: dict[str, object] = {"expectedPath": rel_or_abs(jar_path)}
    if not checker.check(jar_path.is_file(), f"{name}: jar not found: {jar_path}"):
        return info
    info["sha256"] = sha256_file(jar_path)
    info["size"] = jar_path.stat().st_size
    info["path"] = rel_or_abs(jar_path)
    try:
        archive = zipfile.ZipFile(jar_path)
    except zipfile.BadZipFile:
        checker.check(False, f"{name}: not a jar/zip: {jar_path}")
        return info
    with archive:
        names = set(archive.namelist())
        for required in ("plugin.yml", "paper-plugin.yml",
                         str(spec["main_class_entry"]), *spec["required_jar_entries"]):
            checker.check(required in names, f"{name}: jar missing entry {required}")
        shaded = sorted(n for n in names if n.startswith(FORBIDDEN_JAR_PREFIXES))
        checker.check(not shaded, f"{name}: jar bundles Octant classes: {shaded[:5]}")
        nested = sorted(n for n in names if n.endswith(".jar"))
        checker.check(not nested, f"{name}: jar bundles nested jars: {nested[:5]}")
        for entry, label in (("plugin.yml", "plugin.yml"), ("paper-plugin.yml", "paper-plugin.yml")):
            if entry not in names:
                continue
            text = archive.read(entry).decode("utf-8", errors="replace")
            checker.check(top_yaml_value(text, "version") == version,
                          f"{name}: jar {label} version must be expanded to {version}")
            checker.check(top_yaml_value(text, "name") == spec["plugin_name"],
                          f"{name}: jar {label} name mismatch")
            checker.check(top_yaml_value(text, "main") == spec["main_class"],
                          f"{name}: jar {label} main mismatch")
            checker.check("${version}" not in text, f"{name}: jar {label} retained ${{version}}")
        main_entry = str(spec["main_class_entry"])
        if main_entry in names:
            blob = archive.read(main_entry)
            checker.check(b"cc/wecraft/octant/api/" in blob,
                          f"{name}: compiled main class must reference cc.wecraft.octant.api")
            for forbidden in (b"cc/wecraft/octant/internal", b"cc/wecraft/octant/OctantPlugin",
                              b"cc/wecraft/octant/core"):
                checker.check(forbidden not in blob,
                              f"{name}: compiled main class references {forbidden.decode()}")
    return info


def strip_color(line: str) -> str:
    return re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", re.sub(r"§.", "", line)).rstrip("\r\n")


def validate_logs(logs: list[pathlib.Path], expected: int, octant_version: str,
                  checker: Checker) -> None:
    checker.check(expected > 0 and len(logs) == expected,
                  f"expected {expected} logs, got {len(logs)}")
    checker.check(len({p.name for p in logs}) == len(logs), "log filenames must be unique")
    scoria = f"Scoria {SCORIA_VERSION}"
    veyra = f"Veyra {VEYRA_VERSION}"
    scoria_enable = f"Scoria v{SCORIA_VERSION}"
    veyra_enable = f"Veyra v{VEYRA_VERSION}"
    scoria_ready = f"Scoria 已启用（"   # 后接毫秒数
    scoria_content = "内容包加载完成：模板 54 个，骨架 6 个，焰纹 31 条"
    veyra_modules = ("Veyra 0.8.0 | module(s)=9/9 | modules=profession,class,level,recipe,"
                     "station,quality,settlement,session,menu | octant: data=on item=on text=on "
                     "menu=on stat=on economy=on craft=legacy")
    veyra_self = "Veyra 自检: 通过 12 · 警告 0 · 失败 0"
    for log_path in logs:
        if not checker.check(log_path.is_file(), f"missing log: {log_path}"):
            continue
        lines = [strip_color(line) for line in read_text(log_path).splitlines()]
        label = log_path.name
        count = lambda needle: sum(1 for line in lines if needle in line)
        checker.check(count(f"Enabling Octant v{octant_version}") == 1,
                      f"{label}: expected exactly 1 Octant enable line")
        checker.check(count("Octant ready: 17 module(s)") == 1,
                      f"{label}: expected exactly 1 'Octant ready: 17 module(s)'")
        doctor_lines = [line for line in lines if re.search(
            r"Octant doctor\s+\|\s+PASS=\d+ WARN=\d+ FAIL=\d+\s+\|\s+verdict=\w+", line)]
        checker.check(len(doctor_lines) == 1,
                      f"{label}: expected exactly 1 octant doctor summary, got {len(doctor_lines)}")
        if doctor_lines:
            checker.check(re.search(
                r"Octant doctor\s+\|\s+PASS=9 WARN=0 FAIL=0\s+\|\s+verdict=PASS", doctor_lines[0]) is not None,
                f"{label}: doctor must be PASS=9 WARN=0 FAIL=0 verdict=PASS: {doctor_lines[0]}")

        # Veyra 0.8.0
        checker.check(count(f"Enabling {veyra_enable}") == 1, f"{label}: expected exactly 1 Veyra enable line")
        veyra_lines = [line for line in lines if veyra_modules in line]
        checker.check(len(veyra_lines) >= 2,
                      f"{label}: Veyra 9/9 status line must appear at startup and for veyra status "
                      f"(got {len(veyra_lines)})")
        checker.check(any("problems=0" in line and "io=tx" in line for line in veyra_lines),
                      f"{label}: Veyra status must show problems=0 and io=tx")
        checker.check(count(veyra_self) == 1, f"{label}: Veyra self-check 12/0/0 must appear exactly once")
        checker.check(count("Veyra 已拒绝启用") == 0, f"{label}: Veyra refused to enable")
        checker.check(count("Veyra 被禁用") == 0, f"{label}: Veyra was disabled")

        # Scoria 1.0.0
        checker.check(count(f"Enabling {scoria_enable}") == 1, f"{label}: expected exactly 1 Scoria enable line")
        checker.check(count("Scoria 未签名开发构建") == 1,
                      f"{label}: Scoria unsigned-dev license audit line must appear exactly once")
        checker.check(count(scoria_content) == 1,
                      f"{label}: Scoria content line (54/6/31) must appear exactly once")
        scoria_ready_lines = [line for line in lines if scoria_ready in line]
        checker.check(len(scoria_ready_lines) == 1,
                      f"{label}: Scoria enabled line must appear exactly once (got {len(scoria_ready_lines)})")
        if scoria_ready_lines:
            checker.check(re.search(r"Scoria 已启用（\d+ ms），API 1\.0，平台 ", scoria_ready_lines[0]) is not None,
                          f"{label}: malformed Scoria enable line: {scoria_ready_lines[0]}")
        checker.check(count("拒绝启用") == 0, f"{label}: plugin refusal line present")
        checker.check(count("插件已禁用") == 0, f"{label}: plugin disabled line present")
        for fatal in FORBIDDEN_LOG_FATALS:
            checker.check(count(fatal) == 0, f"{label}: fatal JVM linkage error {fatal} present")


def validate_build_outputs(work: pathlib.Path, spec: dict[str, object], version: str,
                           checker: Checker, min_suites: int | None = None,
                           min_tests: int | None = None) -> tuple[dict[str, int], dict[str, object]]:
    tests = collect_tests(work, spec, checker, min_suites=min_suites, min_tests=min_tests)
    jar = validate_artifact(work, spec, version, checker)
    return tests, jar


def write_result(out: pathlib.Path, result: dict[str, object]) -> None:
    out.mkdir(parents=True, exist_ok=True)
    (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                                     encoding="utf-8", newline="\n")


def run_build_mode(args: argparse.Namespace, octant_version: str, octant_api_jar: pathlib.Path) -> int:
    common.ensure_utf8_stdio()
    out = common.resolve_input(args.out)
    out.mkdir(parents=True, exist_ok=True)
    shutil.rmtree(out / "work", ignore_errors=True)
    shutil.rmtree(out / "logs", ignore_errors=True)
    (out / "work").mkdir(parents=True, exist_ok=True)
    (out / "logs").mkdir(parents=True, exist_ok=True)
    result: dict[str, object] = {
        "schemaVersion": 1,
        "tool": "octant-real-downstream-gate",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": False,
        "octantVersion": octant_version,
        "apiJar": {
            "path": rel_or_abs(octant_api_jar),
            "sha256": sha256_file(octant_api_jar) if octant_api_jar.is_file() else None,
        },
        "downstreams": {},
        "errors": [],
    }
    started = time.monotonic()
    total_checks = 0
    try:
        java_home = resolve_java_home(args.java_home)
        repos = {"Scoria": common.resolve_input(args.scoria), "Veyra": common.resolve_input(args.veyra)}
        refs = {"Scoria": args.scoria_ref, "Veyra": args.veyra_ref}
        for name, spec in SPECS.items():
            repo = repos[name]
            ref = refs[name]
            print(f"[phase] {name}: {ref} -> git archive", flush=True)
            commit, work = export_clean_copy(repo, ref, out / "work" / name)
            checker = Checker()
            static_info = validate_project(work, spec, octant_api_jar, checker)
            if checker.failures:
                for failure in checker.failures:
                    print(f"real-downstream: {failure}", file=sys.stderr)
                raise RuntimeError(f"{name}: static contract failed ({len(checker.failures)} failures)")
            print(f"[phase] {name}: static OK ({checker.checks} checks), building with JDK "
                  f"{java_home.name}", flush=True)
            build = run_build(work, spec, java_home, args.offline, out)
            if build["exitCode"] != 0:
                print(build["tail"], file=sys.stderr)
                raise RuntimeError(f"{name}: gradle build failed exit={build['exitCode']} log={build['log']}")
            tests, jar = validate_build_outputs(work, spec, str(static_info["version"]), checker)
            if checker.failures:
                for failure in checker.failures:
                    print(f"real-downstream: {failure}", file=sys.stderr)
                raise RuntimeError(f"{name}: build output contract failed ({len(checker.failures)} failures)")
            total_checks += checker.checks
            entry = {
                "repo": str(repo),
                "ref": ref,
                "commit": commit,
                "version": static_info["version"],
                "workDir": rel_or_abs(work),
                "apiJarSha256": static_info.get("apiJarSha256"),
                "source": {
                    "javaFiles": static_info.get("javaFiles"),
                    "octantImports": static_info.get("octantImports"),
                    "apiPackages": static_info.get("apiPackages"),
                },
                "tests": tests,
                "jar": jar,
                "gradle": build,
            }
            result["downstreams"][name] = entry
            print(f"[phase] {name}: OK tests={tests['suites']} suites/{tests['tests']} cases, "
                  f"jar={jar.get('size')} B sha256={str(jar.get('sha256'))[:12]}…", flush=True)
        result["passed"] = True
        total_tests = sum(int(v["tests"]["tests"]) for v in result["downstreams"].values())
        print(f"real-downstream: OK ({total_checks} checks, {len(result['downstreams'])} downstreams, "
              f"{total_tests} tests, elapsed={round(time.monotonic() - started, 1)}s)", flush=True)
        code = 0
    except Exception as error:  # noqa: BLE001
        result["errors"].append(str(error))
        print(f"real-downstream: FAILED: {error}", file=sys.stderr)
        code = 1
    result["checks"] = total_checks
    result["elapsedSec"] = round(time.monotonic() - started, 3)
    write_result(out, result)
    return code


def run_static_mode(args: argparse.Namespace, octant_api_jar: pathlib.Path) -> int:
    common.ensure_utf8_stdio()
    checker = Checker()
    repos = {"Scoria": common.resolve_input(args.scoria), "Veyra": common.resolve_input(args.veyra)}
    refs = {"Scoria": args.scoria_ref, "Veyra": args.veyra_ref}
    temp_root = pathlib.Path(tempfile.mkdtemp(prefix="octant-real-downstream-static-"))
    try:
        for name, spec in SPECS.items():
            try:
                commit, work = export_clean_copy(repos[name], refs[name], temp_root / name)
            except Exception as error:  # noqa: BLE001
                checker.check(False, f"{name}: cannot export {refs[name]} from {repos[name]}: {error}")
                continue
            info = validate_project(work, spec, octant_api_jar, checker)
            checker.check(re.fullmatch(r"[0-9a-f]{40}", commit) is not None,
                          f"{name}: invalid commit {commit!r}")
            print(f"[static] {name}: commit={commit[:12]} version={info.get('version')} "
                  f"api={str(info.get('apiJarSha256'))[:12]}…", flush=True)
    finally:
        shutil.rmtree(temp_root, ignore_errors=True)
    if checker.failures:
        for failure in checker.failures:
            print(f"real-downstream: {failure}", file=sys.stderr)
        print(f"real-downstream: FAILED ({len(checker.failures)} failures / {checker.checks} checks)",
              file=sys.stderr)
        return 1
    print(f"real-downstream: OK static ({checker.checks} checks, 2 downstreams)")
    return 0


def run_logs_mode(args: argparse.Namespace, octant_version: str) -> int:
    common.ensure_utf8_stdio()
    logs = [common.resolve_input(value) for value in (args.logs or [])]
    checker = Checker()
    validate_logs(logs, args.expected, octant_version, checker)
    if checker.failures:
        for failure in checker.failures:
            print(f"real-downstream: {failure}", file=sys.stderr)
        print(f"real-downstream: FAILED ({len(checker.failures)} failures / {checker.checks} checks)",
              file=sys.stderr)
        return 1
    print(f"real-downstream logs: OK ({checker.checks} checks, {len(logs)} logs)")
    return 0


# ---------------------------------------------------------------------------
# Self-test：自包含夹具，不依赖 ../Scoria、../Veyra 或已构建产物
# ---------------------------------------------------------------------------

def write_fixture_project(root: pathlib.Path, spec: dict[str, object], api_bytes: bytes) -> None:
    name = str(spec["repo_name"])
    version = str(spec["expected_version"])
    (root / "libs").mkdir(parents=True, exist_ok=True)
    (root / "libs" / f"octant-api-{repo_version()}.jar").write_bytes(api_bytes)
    (root / "gradle.properties").write_text(f"{spec['version_key']}={version}\n", encoding="utf-8")
    build_file = root / "plugin" / "build.gradle.kts" if name == "Scoria" else root / "veyra" / "build.gradle.kts"
    build_file.parent.mkdir(parents=True, exist_ok=True)
    build_text = f"""plugins {{ java }}
dependencies {{
    compileOnly(files("../libs/octant-api-{repo_version()}.jar"))
    testImplementation(files("../libs/octant-api-{repo_version()}.jar"))
}}
tasks.processResources {{
    val v = project.version.toString()
    filesMatching(listOf("plugin.yml", "paper-plugin.yml")) {{
        expand("version" to v)
    }}
}}
tasks.jar {{ archiveBaseName.set("{spec['archive_base']}") }}
"""
    build_file.write_text(build_text, encoding="utf-8")
    rel_plugin = pathlib.Path(str(spec["plugin_yml"]))
    rel_paper = pathlib.Path(str(spec["paper_yml"]))
    for rel in (rel_plugin, rel_paper):
        path = root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        yml = f"""name: {spec['plugin_name']}
version: '${{version}}'
main: {spec['main_class']}
api-version: '1.21'
"""
        if rel == rel_plugin:
            yml += "depend: [Octant]\n"
        else:
            yml += """dependencies:
  server:
    Octant:
      load: BEFORE
      required: true
      join-classpath: true
"""
        path.write_text(yml, encoding="utf-8")
    main_source = root / str(spec["main_source"])
    main_source.parent.mkdir(parents=True, exist_ok=True)
    tokens = " ".join(spec["required_api_tokens"])
    main_source.write_text(
        "package fixture;\n"
        "import cc.wecraft.octant.api.Octant;\n"
        "import cc.wecraft.octant.api.data.DataService;\n"
        "import cc.wecraft.octant.api.ui.MenuIcon;\n"
        f"// usage markers: {tokens}\n"
        f"public class {str(spec['main_class']).rsplit('.', 1)[-1]} {{}}\n",
        encoding="utf-8")
    sums = root / "libs" / "SHA256SUMS.txt"
    if name == "Scoria":
        sums.write_text(f"{sha256_file(root / 'libs' / f'octant-api-{repo_version()}.jar')}"
                        f"  octant-api-{repo_version()}.jar\n", encoding="utf-8")


def write_fixture_tests(work: pathlib.Path, spec: dict[str, object], suites: int, tests: int,
                        failures: int = 0, skipped: int = 0) -> None:
    for idx, rel in enumerate(spec["test_roots"]):
        root = work / rel
        root.mkdir(parents=True, exist_ok=True)
        if idx == 0:
            per = tests
        else:
            per = 0
        xml = (f'<?xml version="1.0" encoding="UTF-8"?>\n'
               f'<testsuite name="fixture" tests="{per}" failures="{failures}" errors="0" '
               f'skipped="{skipped}" time="0.1"/>\n')
        (root / "TEST-fixture.xml").write_text(xml, encoding="utf-8")


def write_fixture_jar(work: pathlib.Path, spec: dict[str, object]) -> pathlib.Path:
    version = str(spec["expected_version"])
    jar = work / str(spec["jar_rel"]).format(version=version)
    jar.parent.mkdir(parents=True, exist_ok=True)
    plugin_yml = (f"name: {spec['plugin_name']}\nversion: '{version}'\n"
                  f"main: {spec['main_class']}\napi-version: '1.21'\ndepend: [Octant]\n")
    paper_yml = (f"name: {spec['plugin_name']}\nversion: '{version}'\n"
                 f"main: {spec['main_class']}\napi-version: '1.21'\ndependencies:\n  server:\n"
                 f"    Octant:\n      load: BEFORE\n      required: true\n      join-classpath: true\n")
    with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("plugin.yml", plugin_yml)
        zf.writestr("paper-plugin.yml", paper_yml)
        zf.writestr(str(spec["main_class_entry"]),
                    b"fixture cc/wecraft/octant/api/Octant cc/wecraft/octant/api/data/DataService")
        for entry in spec["required_jar_entries"]:
            zf.writestr(entry, '{"unsigned":true,"edition":"dev"}')
    return jar


def good_log() -> str:
    veyra_line = ("Veyra 0.8.0 | module(s)=9/9 | modules=profession,class,level,recipe,"
                  "station,quality,settlement,session,menu | octant: data=on item=on text=on "
                  "menu=on stat=on economy=on craft=legacy | visual: actionbar=on "
                  "hud=off(reason=classes,config=20t) reveal=16t | content: qualities=5, "
                  "problems=0 | io=tx | probe=on")
    scoria_line = ("Scoria 已启用（254 ms），API 1.0，平台 Paper 1.21.11，"
                   "Aetheris 投影 ABSENT，经济桥 未接入，占位符 未注册")
    return "\n".join([
        f"[Octant] Enabling Octant v{repo_version()}",
        "[Octant] Octant ready: 17 module(s)",
        "[Veyra] Enabling Veyra v0.8.0",
        "[Veyra] Veyra 自检: 通过 12 · 警告 0 · 失败 0",
        f"[Veyra] {veyra_line}",
        "[Scoria] Enabling Scoria v1.0.0",
        "[Scoria] Scoria 未签名开发构建（仅限本机开发，禁止对外分发）",
        "[Scoria] 内容包加载完成：模板 54 个，骨架 6 个，焰纹 31 条",
        f"[Scoria] {scoria_line}",
        "Octant doctor  |  PASS=9 WARN=0 FAIL=0  |  verdict=PASS",
        f"[Veyra] {veyra_line}",
    ]) + "\n"


def make_jar_mutation(base: pathlib.Path, target: pathlib.Path, mutation: str) -> None:
    with zipfile.ZipFile(base) as source, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:
        for item in source.infolist():
            data = source.read(item.filename)
            name = item.filename
            if mutation == "jar-bundle-octant" and name == "plugin.yml":
                pass
            if mutation == "jar-unexpanded" and name == "plugin.yml":
                data = re.sub(rb"version: '[^']+'", b"version: '${version}'", data)
            if mutation == "jar-missing-main" and name.endswith("Plugin.class"):
                continue
            if mutation == "jar-missing-plugin-yml" and name == "plugin.yml":
                continue
            if mutation == "jar-internal-ref" and name.endswith("Plugin.class"):
                data += b" cc/wecraft/octant/internal/Hidden"
            if mutation == "jar-missing-license" and name == "scoria-build.json":
                continue
            out.writestr(item, data)
        if mutation == "jar-bundle-octant":
            out.writestr("cc/wecraft/octant/api/Octant.class", b"shaded")
        if mutation == "jar-nested":
            out.writestr("META-INF/libraries/x.jar", b"nested")


def self_test() -> int:
    common.ensure_utf8_stdio()
    temp_root = pathlib.Path(tempfile.mkdtemp(prefix="octant-real-downstream-selftest-"))
    rejected = 0
    total = 0
    try:
        octant_version = repo_version()
        api_bytes = f"octant-api-{octant_version}".encode()
        octant_api = temp_root / "octant" / "libs" / f"octant-api-{octant_version}.jar"
        octant_api.parent.mkdir(parents=True)
        octant_api.write_bytes(api_bytes)
        for name, spec in SPECS.items():
            fixture = temp_root / "fixtures" / name
            write_fixture_project(fixture, spec, api_bytes)
            base_checker = Checker()
            validate_project(fixture, spec, octant_api, base_checker)
            if base_checker.failures:
                for failure in base_checker.failures:
                    print(f"real-downstream: self-test project baseline {name}: {failure}", file=sys.stderr)
                return 1
        print(f"real-downstream: self-test static baseline OK ({base_checker.checks} checks)")

        def project_negative(label: str, name: str, mutate) -> None:
            nonlocal rejected, total
            total += 1
            spec = SPECS[name]
            case = temp_root / "neg" / label
            shutil.copytree(temp_root / "fixtures" / name, case)
            mutate(case)
            checker = Checker()
            validate_project(case, spec, octant_api, checker)
            if checker.failures:
                rejected += 1
            else:
                print(f"real-downstream: negative project NOT rejected: {label}", file=sys.stderr)

        def mutate_api_bytes(root: pathlib.Path) -> None:
            (root / "libs" / f"octant-api-{octant_version}.jar").write_bytes(b"tampered")

        def replace_text(path: pathlib.Path, old: str, new: str) -> None:
            text = read_text(path)
            if old not in text:
                raise RuntimeError(f"self-test fixture missing {old!r} in {path}")
            path.write_text(text.replace(old, new, 1), encoding="utf-8", newline="\n")

        project_negative("api-hash-mismatch", "Scoria", mutate_api_bytes)
        project_negative("api-jar-missing", "Veyra",
                         lambda d: (d / "libs" / f"octant-api-{octant_version}.jar").unlink())
        project_negative("scoria-internal-import", "Scoria", lambda d: replace_text(
            d / str(SPECS["Scoria"]["main_source"]),
            "public class ScoriaPlugin",
            "import cc.wecraft.octant.internal.Hidden;\npublic class ScoriaPlugin"))
        project_negative("veyra-core-reference", "Veyra", lambda d: replace_text(
            d / str(SPECS["Veyra"]["main_source"]),
            "public class VeyraPlugin",
            "// see cc.wecraft.octant.core.Hidden\npublic class VeyraPlugin"))
        project_negative("scoria-plugin-no-depend", "Scoria", lambda d: replace_text(
            d / str(SPECS["Scoria"]["plugin_yml"]), "depend: [Octant]", "depend: []"))
        project_negative("scoria-paper-wrong-order", "Scoria", lambda d: replace_text(
            d / str(SPECS["Scoria"]["paper_yml"]), "load: BEFORE", "load: AFTER"))
        project_negative("veyra-paper-optional", "Veyra", lambda d: replace_text(
            d / str(SPECS["Veyra"]["paper_yml"]), "required: true", "required: false"))
        project_negative("veyra-paper-no-join", "Veyra", lambda d: replace_text(
            d / str(SPECS["Veyra"]["paper_yml"]), "join-classpath: true", "join-classpath: false"))
        project_negative("build-implementation", "Scoria", lambda d: replace_text(
            d / "plugin/build.gradle.kts", "compileOnly(files",
            'implementation(files("../libs/octant-api-' + octant_version + '.jar"))\ncompileOnly(files'))
        project_negative("build-no-expand", "Veyra", lambda d: replace_text(
            d / "veyra/build.gradle.kts", 'expand("version" to v)', '// expand removed'))
        project_negative("descriptor-hardcoded-version", "Scoria", lambda d: replace_text(
            d / str(SPECS["Scoria"]["plugin_yml"]), "version: '${version}'", "version: '1.0.0'"))
        project_negative("descriptor-wrong-main", "Veyra", lambda d: replace_text(
            d / str(SPECS["Veyra"]["paper_yml"]),
            "cc.wecraft.veyra.VeyraPlugin", "cc.wecraft.veyra.WrongMain"))
        project_negative("build-shadow-plugin", "Scoria", lambda d: replace_text(
            d / "plugin/build.gradle.kts", "plugins { java }",
            'plugins { java; id("com.github.johnrengelman.shadow") }'))

        # 产物 + 测试结果基线
        build_checks = 0
        for name, spec in SPECS.items():
            work = temp_root / "builds" / name
            shutil.copytree(temp_root / "fixtures" / name, work)
            write_fixture_tests(work, spec, suites=1, tests=1)
            write_fixture_jar(work, spec)
            checker = Checker()
            validate_build_outputs(work, spec, str(spec["expected_version"]), checker,
                                   min_suites=1, min_tests=1)
            if checker.failures:
                for failure in checker.failures:
                    print(f"real-downstream: self-test build baseline {name}: {failure}", file=sys.stderr)
                return 1
            build_checks = checker.checks
        print(f"real-downstream: self-test build baseline OK ({build_checks} checks)")

        spec_s = SPECS["Scoria"]
        base_work = temp_root / "builds" / "Scoria"

        def build_negative(label: str, mutate) -> None:
            nonlocal rejected, total
            total += 1
            case = temp_root / "build-neg" / label
            shutil.copytree(base_work, case)
            mutate(case)
            checker = Checker()
            validate_build_outputs(case, spec_s, SCORIA_VERSION, checker, min_suites=1, min_tests=1)
            if not checker.failures:
                print(f"real-downstream: negative build NOT rejected: {label}", file=sys.stderr)
            else:
                rejected += 1

        def rewrite_jar(case: pathlib.Path, mutation: str) -> None:
            jar = case / str(spec_s["jar_rel"]).format(version=SCORIA_VERSION)
            temp = jar.with_suffix(".tmp.jar")
            make_jar_mutation(jar, temp, mutation)
            temp.replace(jar)

        def rewrite_tests(case: pathlib.Path, content: str) -> None:
            path = case / "plugin/build/test-results/test/TEST-fixture.xml"
            path.write_text(content, encoding="utf-8")

        build_negative("test-failure", lambda c: rewrite_tests(
            c, '<testsuite name="x" tests="1" failures="1" errors="0" skipped="0"/>'))
        build_negative("test-skipped", lambda c: rewrite_tests(
            c, '<testsuite name="x" tests="1" failures="0" errors="0" skipped="1"/>'))
        build_negative("test-too-few", lambda c: rewrite_tests(
            c, '<testsuite name="x" tests="0" failures="0" errors="0" skipped="0"/>'))
        build_negative("test-malformed-xml", lambda c: rewrite_tests(c, "<testsuite"))
        build_negative("test-no-xml", lambda c: shutil.rmtree(c / "plugin/build/test-results/test"))
        build_negative("jar-bundle-octant", lambda c: rewrite_jar(c, "jar-bundle-octant"))
        build_negative("jar-missing-main", lambda c: rewrite_jar(c, "jar-missing-main"))
        build_negative("jar-unexpanded", lambda c: rewrite_jar(c, "jar-unexpanded"))
        build_negative("jar-missing-plugin-yml", lambda c: rewrite_jar(c, "jar-missing-plugin-yml"))
        build_negative("jar-internal-ref", lambda c: rewrite_jar(c, "jar-internal-ref"))
        build_negative("jar-missing-license", lambda c: rewrite_jar(c, "jar-missing-license"))
        build_negative("jar-nested", lambda c: rewrite_jar(c, "jar-nested"))

        # 日志基线 + 负样本
        good = good_log()
        good_path = temp_root / "good.log"
        good_path.write_text(good, encoding="utf-8", newline="\n")
        log_checker = Checker()
        validate_logs([good_path], 1, octant_version, log_checker)
        if log_checker.failures:
            for failure in log_checker.failures:
                print(f"real-downstream: self-test log baseline: {failure}", file=sys.stderr)
            return 1
        print(f"real-downstream: self-test log baseline OK ({log_checker.checks} checks)")

        def log_negative(label: str, text: str, expected: int = 1, logs: list[pathlib.Path] | None = None) -> None:
            nonlocal rejected, total
            total += 1
            if logs is None:
                path = temp_root / f"log-neg-{label}.log"
                path.write_text(text, encoding="utf-8", newline="\n")
                paths = [path]
            else:
                paths = logs
            checker = Checker()
            validate_logs(paths, expected, octant_version, checker)
            if checker.failures:
                rejected += 1
            else:
                print(f"real-downstream: negative log NOT rejected: {label}", file=sys.stderr)

        log_negative("missing-octant-ready", good.replace("Octant ready: 17 module(s)", "Octant not ready"))
        log_negative("veyra-modules-8", good.replace("module(s)=9/9", "module(s)=8/9"))
        log_negative("veyra-problems", good.replace("problems=0", "problems=1"))
        log_negative("veyra-refused", good.replace(
            "[Veyra] Enabling Veyra v0.8.0", "[Veyra] Enabling Veyra v0.8.0\n[Veyra] Veyra 已拒绝启用：x"))
        log_negative("veyra-selfcheck-fail", good.replace("Veyra 自检: 通过 12 · 警告 0 · 失败 0",
                                                         "Veyra 自检: 通过 11 · 警告 0 · 失败 1"))
        log_negative("veyra-status-missing", good.replace(
            "Veyra 0.8.0 | module(s)=9/9 | modules=profession,class,level,recipe,station,quality,"
            "settlement,session,menu | octant: data=on item=on text=on menu=on stat=on economy=on "
            "craft=legacy | visual: actionbar=on hud=off(reason=classes,config=20t) reveal=16t | "
            "content: qualities=5, problems=0 | io=tx | probe=on", "", 1))
        log_negative("scoria-content-missing", good.replace(
            "内容包加载完成：模板 54 个，骨架 6 个，焰纹 31 条", "内容包加载完成"))
        log_negative("scoria-enabled-missing", good.replace("Scoria 已启用（254 ms）", "Scoria 启动"))
        log_negative("scoria-dev-line-missing", good.replace(
            "[Scoria] Scoria 未签名开发构建（仅限本机开发，禁止对外分发）\n", ""))
        log_negative("scoria-refused", good.replace(
            "[Scoria] Enabling Scoria v1.0.0", "[Scoria] Enabling Scoria v1.0.0\n[Scoria] 插件已禁用"))
        log_negative("doctor-warn", good.replace("PASS=9 WARN=0 FAIL=0", "PASS=8 WARN=1 FAIL=0"))
        log_negative("doctor-not-pass", good.replace("verdict=PASS", "verdict=FAIL"))
        log_negative("doctor-duplicate", good + "Octant doctor  |  PASS=9 WARN=0 FAIL=0  |  verdict=PASS\n")
        log_negative("fatal-noclassdef", good + "[Scoria] java.lang.NoClassDefFoundError: x\n")
        log_negative("missing-log-file", "", logs=[good_path, temp_root / "does-not-exist.log"], expected=2)
        log_negative("expected-count-mismatch", "", logs=[good_path], expected=4)
    finally:
        shutil.rmtree(temp_root, ignore_errors=True)

    if rejected != total:
        print(f"real-downstream: self-test FAILED ({rejected}/{total} rejected)", file=sys.stderr)
        return 1
    print(f"real-downstream: self-test OK ({total} negative cases rejected)")
    return 0


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant real downstream gate (Scoria + Veyra)")
    parser.add_argument("--build", action="store_true", help="export clean HEAD copies and run Gradle tests/jars")
    parser.add_argument("--offline", action="store_true", help="pass --offline to Gradle")
    parser.add_argument("--out", default=str(DEFAULT_BUILD_OUT))
    parser.add_argument("--scoria", default=str(DEFAULT_SCORIA))
    parser.add_argument("--veyra", default=str(DEFAULT_VEYRA))
    parser.add_argument("--scoria-ref", default=DEFAULT_REF)
    parser.add_argument("--veyra-ref", default=DEFAULT_REF)
    parser.add_argument("--java-home", default=None)
    parser.add_argument("--logs", nargs="+", default=None)
    parser.add_argument("--expected", type=int, default=0)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    octant_version = repo_version()
    if not octant_version:
        print("real-downstream: FAILED (cannot read octantVersion from gradle.properties)", file=sys.stderr)
        return 2
    octant_api_jar = REPO_ROOT / "libs" / f"octant-api-{octant_version}.jar"
    if args.self_test:
        return self_test()
    if args.logs:
        return run_logs_mode(args, octant_version)
    if args.build:
        return run_build_mode(args, octant_version, octant_api_jar)
    return run_static_mode(args, octant_api_jar)


if __name__ == "__main__":
    sys.exit(main())
