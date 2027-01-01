#!/usr/bin/env python3
"""发行包门禁：校验 Octant-<ver>-release.zip 的布局、哈希、MANIFEST、SBOM、NOTICE 与仓库一致性。

用法：
  python tools/verify-release-bundle.py                  # 校验 dist/release/Octant-<ver>-release.zip
  python tools/verify-release-bundle.py --bundle PATH    # 校验指定 zip（同目录需有 .sha256 与 -sbom.cdx.json）
  python tools/verify-release-bundle.py --self-test      # 合成夹具正样 + 变异负样本自测
"""

from __future__ import annotations

import argparse
import copy
import datetime
import hashlib
import io
import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
import warnings
import zipfile

import verify_common as common

DOC_FILES = [
    "docs/43-服主手册.md",
    "docs/55-下游快速接入与定位校准.md",
    "docs/56-真实下游同版接入回归.md",
]
ARTIFACT_TEMPLATES = [
    "Octant-{v}-mc1.21.jar",
    "Octant-{v}-mc26.jar",
    "octant-api-{v}.jar",
    "octant-api-{v}-sources.jar",
    "octant-api-{v}-javadoc.jar",
    "Octant-{v}-libs.zip",
    "Octant-{v}-libs.zip.sha256",
    "octant-lint-{v}.jar",
    "octant-bench-{v}.jar",
]
ROOT_FILES = [
    "README.md",
    "LICENSE",
    "NOTICE",
    "RELEASE_NOTES.md",
    "SUPPORT.md",
    "SBOM.cdx.json",
    "MANIFEST.json",
    "SHA256SUMS.txt",
]
SQLITE_PATH = "libs/org/xerial/sqlite-jdbc/3.46.1.0/sqlite-jdbc-3.46.1.0.jar"
MYSQL_PATH = "libs/com/mysql/mysql-connector-j/9.1.0/mysql-connector-j-9.1.0.jar"
SNAKEYAML_PROP = "META-INF/maven/org.yaml/snakeyaml/pom.properties"


def version_from_gradle(root: pathlib.Path) -> str:
    text = common.read_text(root / "gradle.properties")
    match = re.search(r"^octantVersion=(.+)$", text, re.MULTILINE)
    if not match:
        raise RuntimeError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def expected_paths(version: str) -> set[str]:
    artifacts = [t.format(v=version) for t in ARTIFACT_TEMPLATES]
    return set(ROOT_FILES) | set(DOC_FILES) | {f"artifacts/{n}" for n in artifacts}


def expected_artifacts(version: str) -> list[str]:
    return [t.format(v=version) for t in ARTIFACT_TEMPLATES]


def parse_iso8601(value: str) -> datetime.datetime | None:
    try:
        parsed = datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))
    except (ValueError, TypeError):
        return None
    return parsed if parsed.tzinfo is not None else None


def read_json_bytes(data: bytes) -> tuple[object | None, str | None]:
    try:
        return json.loads(data.decode("utf-8")), None
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        return None, str(exc)


def parse_sums(text: str) -> tuple[dict[str, str], list[str]]:
    entries: dict[str, str] = {}
    errors: list[str] = []
    for line_no, line in enumerate(text.splitlines(), 1):
        if not line.strip():
            continue
        match = re.fullmatch(r"([0-9a-f]{64})  (.+)", line)
        if not match:
            errors.append(f"SHA256SUMS line {line_no} malformed")
            continue
        digest, path = match.groups()
        if path in entries:
            errors.append(f"SHA256SUMS duplicate path {path}")
        entries[path] = digest
    return entries, errors


def inner_info(libs_bytes: bytes) -> tuple[dict[str, bytes], str]:
    with zipfile.ZipFile(io.BytesIO(libs_bytes)) as archive:
        manifest = archive.read("manifest.yml").decode("utf-8", "replace")
        inner = {path: archive.read(path) for path in (SQLITE_PATH, MYSQL_PATH) if path in archive.namelist()}
    return inner, manifest


def verify_bundle(
    bundle_path: pathlib.Path,
    version: str,
    *,
    repo_checks: bool,
    allow_dirty: bool = False,
    root: pathlib.Path | None = None,
) -> tuple[int, list[str]]:
    failures: list[str] = []
    checks = 0

    def check(condition: bool, message: str) -> bool:
        nonlocal checks
        checks += 1
        if not condition:
            failures.append(message)
        return bool(condition)

    if not bundle_path.is_file():
        failures.append(f"bundle missing: {bundle_path}")
        return checks, failures
    bundle_bytes = bundle_path.read_bytes()
    bundle_sha = sha256_bytes(bundle_bytes)

    # 1. 侧车校验文件
    sidecar = bundle_path.with_name(bundle_path.name + ".sha256")
    if check(sidecar.is_file(), f"missing bundle sidecar: {sidecar.name}"):
        side_text = common.read_text(sidecar).strip()
        match = re.fullmatch(r"([0-9a-f]{64})  (\S+)", side_text)
        if check(match is not None, f"malformed bundle sidecar: {side_text!r}"):
            check(match.group(1) == bundle_sha, "bundle sidecar hash mismatch")
            check(match.group(2) == bundle_path.name, "bundle sidecar filename mismatch")

    # 2. ZIP 结构
    root_prefix = f"Octant-{version}"
    try:
        archive = zipfile.ZipFile(io.BytesIO(bundle_bytes))
    except zipfile.BadZipFile:
        failures.append("bundle is not a valid zip")
        return checks, failures

    files: dict[str, bytes] = {}
    seen_names: set[str] = set()
    duplicate_names: list[str] = []
    with archive:
        infos = archive.infolist()
        check(len(infos) > 0, "bundle zip is empty")
        for info in infos:
            name = info.filename
            if name in seen_names:
                duplicate_names.append(name)
                continue
            seen_names.add(name)
            rel = name[len(root_prefix) + 1 :] if name.startswith(root_prefix + "/") else None
            structural_ok = True
            check(not info.is_dir(), f"unexpected directory entry: {name}")
            check(
                name.startswith(root_prefix + "/") and rel not in (None, ""),
                f"entry outside bundle root: {name}",
            )
            check("\\" not in name and not name.startswith("/") and ".." not in name.split("/"), f"unsafe entry path: {name}")
            mode = (info.external_attr >> 16) & 0o170000
            check(mode != 0o120000, f"symlink entry rejected: {name}")
            if rel is not None and rel and "\\" not in name and ".." not in name.split("/"):
                files[rel] = archive.read(info)
            else:
                structural_ok = False
            _ = structural_ok
    check(not duplicate_names, f"duplicate zip entries: {duplicate_names[:3]}")

    expected = expected_paths(version)
    actual = set(files)
    for missing in sorted(expected - actual):
        failures.append(f"missing bundle entry: {missing}")
    for extra in sorted(actual - expected):
        failures.append(f"unexpected bundle entry: {extra}")
    checks += 1  # exact inventory set check

    # 3. SHA256SUMS.txt 自洽
    sums_entries: dict[str, str] = {}
    if check("SHA256SUMS.txt" in files, "missing SHA256SUMS.txt"):
        sums_entries, sum_errors = parse_sums(files["SHA256SUMS.txt"].decode("utf-8", "replace"))
        for error in sum_errors:
            failures.append(error)
        check("SHA256SUMS.txt" not in sums_entries, "SHA256SUMS.txt must not list itself")
        for path, digest in sorted(sums_entries.items()):
            check(path in files, f"SHA256SUMS lists missing file: {path}")
            if path in files:
                check(sha256_bytes(files[path]) == digest, f"SHA256SUMS hash mismatch: {path}")
        expected_sum_paths = set(files) - {"SHA256SUMS.txt"}
        for path in sorted(expected_sum_paths - set(sums_entries)):
            failures.append(f"SHA256SUMS missing entry: {path}")
        for path in sorted(set(sums_entries) - expected_sum_paths - {"SHA256SUMS.txt"}):
            failures.append(f"SHA256SUMS lists unexpected file: {path}")
        check(set(sums_entries) == expected_sum_paths, "SHA256SUMS coverage mismatch")

    # 4. MANIFEST.json 自洽
    manifest: dict[str, object] = {}
    if check("MANIFEST.json" in files, "missing MANIFEST.json"):
        parsed, err = read_json_bytes(files["MANIFEST.json"])
        if check(isinstance(parsed, dict), f"MANIFEST.json invalid: {err}"):
            manifest = parsed  # type: ignore[assignment]
        else:
            manifest = {}
    check(manifest.get("schemaVersion") == 1, "MANIFEST schemaVersion must be 1")
    check(manifest.get("product") == "Octant", "MANIFEST product must be Octant")
    check(manifest.get("version") == version, "MANIFEST version mismatch")
    bundle_meta = manifest.get("bundle") if isinstance(manifest.get("bundle"), dict) else {}
    check(bundle_meta.get("format") == "zip", "MANIFEST bundle.format must be zip")
    check(bundle_meta.get("root") == root_prefix, "MANIFEST bundle.root mismatch")
    source_meta = manifest.get("source") if isinstance(manifest.get("source"), dict) else {}
    commit = source_meta.get("commit", "")
    check(isinstance(commit, str) and re.fullmatch(r"[0-9a-f]{40}", commit) is not None, "MANIFEST source.commit invalid")
    commit_date = source_meta.get("commitDate", "")
    check(isinstance(commit_date, str) and parse_iso8601(commit_date) is not None, "MANIFEST source.commitDate invalid")
    dirty = source_meta.get("dirty")
    check(isinstance(dirty, bool), "MANIFEST source.dirty must be boolean")
    if not allow_dirty:
        check(dirty is False, "MANIFEST source.dirty must be false for a release bundle")
    excluded = manifest.get("excluded") if isinstance(manifest.get("excluded"), list) else []
    check(
        any(f"probe-alpha-{version}.jar" in str(x) for x in excluded)
        and any(f"probe-beta-{version}.jar" in str(x) for x in excluded)
        and any("选型说明.md" in str(x) for x in excluded),
        "MANIFEST excluded list missing dev/selection exclusions",
    )
    manifest_files = manifest.get("files") if isinstance(manifest.get("files"), list) else []
    manifest_map: dict[str, dict[str, object]] = {}
    for entry in manifest_files:
        if not isinstance(entry, dict) or not isinstance(entry.get("path"), str):
            failures.append("MANIFEST files entry malformed")
            continue
        manifest_map[entry["path"]] = entry
    expected_manifest_paths = set(files) - {"MANIFEST.json", "SHA256SUMS.txt"}
    check(set(manifest_map) == expected_manifest_paths, "MANIFEST files coverage mismatch")
    check(
        [str(e.get("path")) for e in manifest_files if isinstance(e, dict)] == sorted(manifest_map),
        "MANIFEST files must be sorted by path",
    )
    for path, entry in sorted(manifest_map.items()):
        if path not in files:
            continue
        check(entry.get("bytes") == len(files[path]), f"MANIFEST bytes mismatch: {path}")
        check(entry.get("sha256") == sha256_bytes(files[path]), f"MANIFEST sha256 mismatch: {path}")

    # 5. 根文档、NOTICE 与许可文本
    readme = files.get("README.md", b"").decode("utf-8", "replace")
    check("Octant" in readme, "README.md missing Octant")
    license_text = files.get("LICENSE", b"").decode("utf-8", "replace")
    for token in ("MIT License", "Permission is hereby granted", "Atelier-Official"):
        check(token in license_text, f"LICENSE missing {token!r}")
    for stale in ("商业许可协议", "非开源", "保留所有权利"):
        check(stale not in license_text, f"LICENSE still contains non-open-source wording {stale!r}")
    notice_text = files.get("NOTICE", b"").decode("utf-8", "replace")
    notice_lower = notice_text.lower()
    for token in (
        "org.yaml:snakeyaml:2.2",
        "sqlite-jdbc:3.46.1.0",
        "mysql-connector-j:9.1.0",
        "junit jupiter 5.12.2",
        "junit platform 1.12.2",
    ):
        check(token in notice_lower, f"NOTICE missing third-party declaration {token!r}")
    check("规划引入" not in notice_text, "NOTICE contains stale wording 规划引入")
    check("不随发布物分发" in notice_text, "NOTICE missing dev/test exclusion statement")
    check("MIT License" in notice_text and "闭源商业分发" not in notice_text, "NOTICE not aligned with MIT open-source distribution")
    notes_text = files.get("RELEASE_NOTES.md", b"").decode("utf-8", "replace")
    check(version in notes_text and "Octant" in notes_text, "RELEASE_NOTES.md missing version/product")
    support_text = files.get("SUPPORT.md", b"").decode("utf-8", "replace")
    for token in (version, "EOL", "Paper", "Spigot"):
        check(token in support_text, f"SUPPORT.md missing {token!r}")
    for doc in DOC_FILES:
        text = files.get(doc, b"").decode("utf-8", "replace")
        check(len(text.strip()) > 0, f"bundled doc is empty: {doc}")

    # 6. 构件与 libs.zip 自洽
    artifact_files = {f"artifacts/{name}": files.get(f"artifacts/{name}") for name in expected_artifacts(version)}
    for path, data in sorted(artifact_files.items()):
        check(data is not None and len(data) > 0, f"missing or empty artifact: {path}")
        if data is None:
            continue
        if path.endswith(".jar"):
            try:
                with zipfile.ZipFile(io.BytesIO(data)) as jar:
                    check(len(jar.namelist()) > 0, f"empty jar: {path}")
            except zipfile.BadZipFile:
                failures.append(f"artifact is not a valid jar: {path}")
            checks += 1
    libs_path = f"artifacts/Octant-{version}-libs.zip"
    libs_data = files.get(libs_path)
    libs_sidecar = files.get(f"artifacts/Octant-{version}-libs.zip.sha256")
    inner: dict[str, bytes] = {}
    libs_manifest_text = ""
    if libs_data is not None:
        check(libs_sidecar is not None and libs_sidecar.decode("utf-8", "replace").strip().split()[0] == sha256_bytes(libs_data), "libs.zip sidecar mismatch")
        try:
            inner, libs_manifest_text = inner_info(libs_data)
            check(SQLITE_PATH in inner and MYSQL_PATH in inner, "libs.zip missing sqlite/mysql driver jars")
            check("sqlite-driver" in libs_manifest_text and "mysql-driver" in libs_manifest_text, "libs manifest missing driver ids")
            check("org.xerial:sqlite-jdbc:3.46.1.0" in libs_manifest_text, "libs manifest missing sqlite coordinate")
            check("com.mysql:mysql-connector-j:9.1.0" in libs_manifest_text, "libs manifest missing mysql coordinate")
        except (zipfile.BadZipFile, KeyError):
            failures.append("libs.zip invalid or missing manifest.yml")
    for name in (f"octant-lint-{version}.jar", f"octant-bench-{version}.jar"):
        data = files.get(f"artifacts/{name}")
        if data is None:
            continue
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as jar:
                names = jar.namelist()
                if SNAKEYAML_PROP in names:
                    props = jar.read(SNAKEYAML_PROP).decode("utf-8", "replace")
                    check("version=2.2" in props and "artifactId=snakeyaml" in props, f"{name} embedded SnakeYAML metadata mismatch")
                else:
                    failures.append(f"{name} missing embedded SnakeYAML pom.properties")
                check(any(n.startswith("org/yaml/snakeyaml/") and n.endswith(".class") for n in names), f"{name} missing embedded SnakeYAML classes")
        except zipfile.BadZipFile:
            failures.append(f"{name} is not a valid jar")

    # 7. SBOM（CycloneDX 1.5）
    sbom: dict[str, object] = {}
    sbom_data = files.get("SBOM.cdx.json")
    check(sbom_data is not None, "missing SBOM.cdx.json")
    if sbom_data is not None:
        parsed, err = read_json_bytes(sbom_data)
        if isinstance(parsed, dict):
            sbom = parsed
        else:
            failures.append(f"SBOM.cdx.json invalid: {err}")
    else:
        sbom = {}
    check(sbom.get("bomFormat") == "CycloneDX", "SBOM bomFormat must be CycloneDX")
    check(sbom.get("specVersion") == "1.5", "SBOM specVersion must be 1.5")
    check(sbom.get("version") == 1, "SBOM version must be 1")
    serial = sbom.get("serialNumber", "")
    serial_ok = isinstance(serial, str) and serial.startswith("urn:uuid:")
    if serial_ok:
        try:
            uuid.UUID(serial[len("urn:uuid:") :])
        except ValueError:
            serial_ok = False
    check(serial_ok, "SBOM serialNumber must be urn:uuid")
    meta = sbom.get("metadata") if isinstance(sbom.get("metadata"), dict) else {}
    check(isinstance(meta.get("timestamp"), str) and parse_iso8601(str(meta.get("timestamp"))) is not None, "SBOM metadata.timestamp invalid")
    tools_obj = meta.get("tools") if isinstance(meta.get("tools"), dict) else {}
    tools_components = tools_obj.get("components") if isinstance(tools_obj.get("components"), list) else []
    check(len(tools_components) > 0, "SBOM metadata.tools.components missing")
    check(
        all(isinstance(item, dict) and "vendor" not in item for item in tools_components),
        "SBOM metadata.tools.components must use supplier (CycloneDX 1.5), not vendor",
    )
    meta_component = meta.get("component") if isinstance(meta.get("component"), dict) else {}
    check(meta_component.get("name") == "Octant", "SBOM metadata.component.name must be Octant")
    check(meta_component.get("version") == version, "SBOM metadata.component.version mismatch")
    check(isinstance(meta_component.get("licenses"), list) and len(meta_component["licenses"]) > 0, "SBOM metadata.component missing license")

    components = sbom.get("components") if isinstance(sbom.get("components"), list) else []
    comp_by_ref: dict[str, dict[str, object]] = {}
    comp_by_purl: dict[str, dict[str, object]] = {}
    for component in components:
        if not isinstance(component, dict):
            failures.append("SBOM component malformed")
            continue
        ref = component.get("bom-ref")
        if not isinstance(ref, str) or not ref:
            failures.append("SBOM component missing bom-ref")
            continue
        if ref in comp_by_ref:
            failures.append(f"SBOM duplicate bom-ref: {ref}")
        comp_by_ref[ref] = component
        purl = component.get("purl")
        if isinstance(purl, str):
            comp_by_purl[purl] = component
        check(isinstance(component.get("licenses"), list) and len(component["licenses"]) > 0, f"SBOM component missing license: {ref}")
    artifact_refs = [f"artifact:{name}" for name in expected_artifacts(version)]
    expected_refs = set(artifact_refs) | {
        "thirdparty:org.yaml:snakeyaml:2.2",
        "thirdparty:org.xerial:sqlite-jdbc:3.46.1.0",
        "thirdparty:com.mysql:mysql-connector-j:9.1.0",
    }
    check(set(comp_by_ref) == expected_refs, "SBOM component inventory mismatch")
    check(len(components) == len(expected_refs), "SBOM component count mismatch")

    for name in expected_artifacts(version):
        ref = f"artifact:{name}"
        component = comp_by_ref.get(ref)
        if component is None:
            continue
        data = files.get(f"artifacts/{name}")
        hashes = component.get("hashes") if isinstance(component.get("hashes"), list) else []
        sha_entries = [h for h in hashes if isinstance(h, dict) and h.get("alg") == "SHA-256"]
        check(len(sha_entries) == 1, f"SBOM hash entry missing for {name}")
        if data is not None and sha_entries:
            check(sha_entries[0].get("content") == sha256_bytes(data), f"SBOM hash mismatch for {name}")
        props = {
            str(p.get("name")): str(p.get("value"))
            for p in (component.get("properties") or [])
            if isinstance(p, dict)
        }
        check(props.get("octant:artifactPath") == f"artifacts/{name}", f"SBOM artifactPath mismatch for {name}")

    def component_property_values(component: dict[str, object], name: str) -> list[str]:
        return [
            str(p.get("value"))
            for p in (component.get("properties") or [])
            if isinstance(p, dict) and p.get("name") == name
        ]

    snake = comp_by_ref.get("thirdparty:org.yaml:snakeyaml:2.2")
    if snake is not None:
        check(snake.get("group") == "org.yaml" and snake.get("name") == "snakeyaml" and snake.get("version") == "2.2", "SBOM SnakeYAML coordinate mismatch")
        check(snake.get("purl") == "pkg:maven/org.yaml/snakeyaml@2.2", "SBOM SnakeYAML purl mismatch")
        check(any("license" in lic and isinstance(lic.get("license"), dict) and lic["license"].get("id") == "Apache-2.0" for lic in snake.get("licenses", []) if isinstance(lic, dict)), "SBOM SnakeYAML license must be Apache-2.0")
        embedded = sorted(component_property_values(snake, "octant:embeddedIn"))
        expected_embedded = sorted([
            f"artifacts/octant-lint-{version}.jar",
            f"artifacts/octant-bench-{version}.jar",
        ])
        check(embedded == expected_embedded, "SBOM SnakeYAML embeddedIn mismatch")

    for ref, group, name, ver, purl, license_token in (
        ("thirdparty:org.xerial:sqlite-jdbc:3.46.1.0", "org.xerial", "sqlite-jdbc", "3.46.1.0", "pkg:maven/org.xerial/sqlite-jdbc@3.46.1.0", "Apache-2.0"),
        ("thirdparty:com.mysql:mysql-connector-j:9.1.0", "com.mysql", "mysql-connector-j", "9.1.0", "pkg:maven/com.mysql/mysql-connector-j@9.1.0", "Universal FOSS Exception"),
    ):
        component = comp_by_ref.get(ref)
        if component is None:
            continue
        check(component.get("group") == group and component.get("name") == name and component.get("version") == ver, f"SBOM coordinate mismatch: {ref}")
        check(component.get("purl") == purl, f"SBOM purl mismatch: {ref}")
        licenses_text = json.dumps(component.get("licenses", []), ensure_ascii=False)
        check(license_token in licenses_text, f"SBOM license mismatch: {ref}")
        hashes = component.get("hashes") if isinstance(component.get("hashes"), list) else []
        sha_entries = [h for h in hashes if isinstance(h, dict) and h.get("alg") == "SHA-256"]
        check(len(sha_entries) == 1, f"SBOM hash entry missing for {ref}")
        bundled = component_property_values(component, "octant:bundledIn")
        expected_bundled = f"artifacts/Octant-{version}-libs.zip!{SQLITE_PATH if group == 'org.xerial' else MYSQL_PATH}"
        check(bundled == [expected_bundled], f"SBOM bundledIn mismatch: {ref}")
        inner_key = SQLITE_PATH if group == "org.xerial" else MYSQL_PATH
        if inner_key in inner and sha_entries:
            check(sha_entries[0].get("content") == sha256_bytes(inner[inner_key]), f"SBOM inner jar hash mismatch: {ref}")
            check(sha256_bytes(inner[inner_key]) in libs_manifest_text, f"libs manifest missing hash for {inner_key}")

    deps = sbom.get("dependencies") if isinstance(sbom.get("dependencies"), list) else []
    dep_map = {d.get("ref"): d.get("dependsOn", []) for d in deps if isinstance(d, dict)}
    root_ref = f"octant:{version}"
    check(root_ref in dep_map, "SBOM root dependency missing")
    for ref, targets in dep_map.items():
        check(ref in expected_refs or ref == root_ref, f"SBOM dependency unknown ref: {ref}")
        check(isinstance(targets, list), f"SBOM dependsOn malformed: {ref}")
        for target in targets if isinstance(targets, list) else []:
            check(target in expected_refs, f"SBOM dependency target unknown: {ref} -> {target}")
    if root_ref in dep_map and isinstance(dep_map[root_ref], list):
        check(set(dep_map[root_ref]) == set(artifact_refs), "SBOM root dependency must cover all release artifacts")
    for ref, expected_target in (
        (f"artifact:octant-lint-{version}.jar", "thirdparty:org.yaml:snakeyaml:2.2"),
        (f"artifact:octant-bench-{version}.jar", "thirdparty:org.yaml:snakeyaml:2.2"),
    ):
        check(expected_target in (dep_map.get(ref) or []), f"SBOM dependency missing: {ref} -> {expected_target}")
    libs_ref = f"artifact:Octant-{version}-libs.zip"
    for target in ("thirdparty:org.xerial:sqlite-jdbc:3.46.1.0", "thirdparty:com.mysql:mysql-connector-j:9.1.0"):
        check(target in (dep_map.get(libs_ref) or []), f"SBOM dependency missing: {libs_ref} -> {target}")

    # 8. 侧车 SBOM
    sbom_sidecar = bundle_path.with_name(f"Octant-{version}-sbom.cdx.json")
    if check(sbom_sidecar.is_file(), f"missing SBOM sidecar: {sbom_sidecar.name}"):
        check(sbom_sidecar.read_bytes() == sbom_data, "SBOM sidecar differs from bundled SBOM.cdx.json")

    # 9. 仓库一致性（正式门禁；合成夹具跳过）
    if repo_checks:
        repo = root or common.REPO_ROOT
        try:
            head = subprocess.run(
                ["git", "-C", str(repo), "rev-parse", "HEAD"],
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, check=False,
            ).stdout.strip()
            status = subprocess.run(
                ["git", "-C", str(repo), "status", "--porcelain"],
                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, check=False,
            ).stdout
            check(head == commit, f"bundle source commit {commit} != repo HEAD {head}")
            check(bool(status.strip()) is False or allow_dirty, "working tree has uncommitted changes while verifying release bundle")
        except OSError as exc:
            failures.append(f"git unavailable: {exc}")

        repo_sources = {
            "README.md": repo / "README.md",
            "LICENSE": repo / "LICENSE",
            "NOTICE": repo / "NOTICE",
            "RELEASE_NOTES.md": repo / "release" / version / "RELEASE_NOTES.md",
            "SUPPORT.md": repo / "release" / version / "SUPPORT.md",
        }
        for doc in DOC_FILES:
            repo_sources[doc] = repo / doc
        for name in expected_artifacts(version):
            repo_sources[f"artifacts/{name}"] = repo / "dist" / version / name
        for path, source_path in sorted(repo_sources.items()):
            if not source_path.is_file():
                failures.append(f"repo source missing: {source_path}")
                continue
            bundled = files.get(path)
            if bundled is None:
                check(False, f"bundle differs from repo source: {path}")
                continue
            source_data = source_path.read_bytes()
            if not path.startswith("artifacts/"):
                # Text payloads are canonically LF in the bundle regardless of git autocrlf.
                bundled = bundled.replace(b"\r\n", b"\n")
                source_data = source_data.replace(b"\r\n", b"\n")
            check(bundled == source_data, f"bundle differs from repo source: {path}")

    return checks, failures


# ---------------------------------------------------------------------------
# 自测夹具：独立构造最小合法发行包，再用定向变异检查门禁是否真正拦截。
# ---------------------------------------------------------------------------

def _zip_bytes(entries: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name in sorted(entries):
            archive.writestr(name, entries[name])
    return buf.getvalue()


def _dummy_class(major: int) -> bytes:
    return b"\xca\xfe\xba\xbe" + b"\x00\x00" + major.to_bytes(2, "big") + b"\x00" * 8


def make_fixture_payload(version: str = "1.3.0") -> dict[str, bytes]:
    files: dict[str, bytes] = {}
    files["README.md"] = "# Octant\n\nTest fixture README.\n".encode()
    files["LICENSE"] = (
        "MIT License\n\nCopyright (c) 2026 Atelier-Official\n\n"
        "Permission is hereby granted, free of charge, to any person obtaining a copy\n"
        "of this software and associated documentation files (the \"Software\"), to deal\n"
        "in the Software without restriction, including without limitation the rights\n"
        "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell\n"
        "copies of the Software, and to permit persons to whom the Software is\n"
        "furnished to do so, subject to the following conditions:\n"
    ).encode()
    files["NOTICE"] = (
        "# Octant NOTICE (MIT License)\n"
        "SnakeYAML org.yaml:snakeyaml:2.2 Apache License 2.0\n"
        "sqlite-jdbc:3.46.1.0 Apache License 2.0\n"
        "mysql-connector-j:9.1.0 GPLv2 with Universal FOSS Exception\n"
        "JUnit Jupiter 5.12.2 / JUnit Platform 1.12.2 tests only, 不随发布物分发\n"
    ).encode()
    files["RELEASE_NOTES.md"] = f"# Octant {version} 发布说明\n".encode()
    files["SUPPORT.md"] = f"# Octant {version} 支持\nPaper Spigot EOL 政策\n".encode()
    for doc in DOC_FILES:
        files[doc] = f"# {doc}\n\nFixture document.\n".encode()

    snake_jar = _zip_bytes({
        "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
        "META-INF/maven/org.yaml/snakeyaml/pom.properties": b"groupId=org.yaml\nartifactId=snakeyaml\nversion=2.2\n",
        "org/yaml/snakeyaml/Dummy.class": _dummy_class(52),
    })
    simple_jar = _zip_bytes({
        "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
        "cc/wecraft/octant/Dummy.class": _dummy_class(52),
    })
    names = [t.format(v=version) for t in ARTIFACT_TEMPLATES]
    for name in names:
        if name in (f"Octant-{version}-libs.zip", f"Octant-{version}-libs.zip.sha256"):
            continue
        if name in (f"octant-lint-{version}.jar", f"octant-bench-{version}.jar"):
            files[f"artifacts/{name}"] = snake_jar
        else:
            files[f"artifacts/{name}"] = simple_jar

    sqlite_inner = _zip_bytes({
        "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n",
        "META-INF/maven/org.xerial/sqlite-jdbc/pom.properties": b"groupId=org.xerial\nartifactId=sqlite-jdbc\nversion=3.46.1.0\n",
        "org/sqlite/Dummy.class": _dummy_class(53),
    })
    mysql_inner = _zip_bytes({
        "META-INF/MANIFEST.MF": (
            b"Manifest-Version: 1.0\nImplementation-Title: MySQL Connector/J\n"
            b"Implementation-Version: 9.1.0\nBundle-SymbolicName: com.mysql.cj\n"
        ),
        "com/mysql/cj/Dummy.class": _dummy_class(52),
    })
    libs_manifest = (
        "schema-version: 1\n"
        f"bundle: Octant-{version}-libs.zip\n"
        "libraries:\n"
        "  - id: sqlite-driver\n"
        "    coordinate: org.xerial:sqlite-jdbc:3.46.1.0\n"
        f"    path: {SQLITE_PATH}\n"
        f"    sha256: {sha256_bytes(sqlite_inner)}\n"
        f"    bytes: {len(sqlite_inner)}\n"
        "    class-major: 53\n"
        "  - id: mysql-driver\n"
        "    coordinate: com.mysql:mysql-connector-j:9.1.0\n"
        f"    path: {MYSQL_PATH}\n"
        f"    sha256: {sha256_bytes(mysql_inner)}\n"
        f"    bytes: {len(mysql_inner)}\n"
        "    class-major: 52\n"
    ).encode()
    libs_zip = _zip_bytes({
        "manifest.yml": libs_manifest,
        SQLITE_PATH: sqlite_inner,
        MYSQL_PATH: mysql_inner,
    })
    files[f"artifacts/Octant-{version}-libs.zip"] = libs_zip
    files[f"artifacts/Octant-{version}-libs.zip.sha256"] = (sha256_bytes(libs_zip) + "\n").encode()

    # SBOM（独立组装，字段与门禁契约一致）
    license_id = "MIT"
    first_party = [
        (f"Octant-{version}-mc1.21.jar", "octant-core-mc1.21", "library"),
        (f"Octant-{version}-mc26.jar", "octant-core-mc26", "library"),
        (f"octant-api-{version}.jar", "octant-api", "library"),
        (f"octant-api-{version}-sources.jar", "octant-api-sources", "file"),
        (f"octant-api-{version}-javadoc.jar", "octant-api-javadoc", "file"),
        (f"Octant-{version}-libs.zip", "octant-libs", "file"),
        (f"Octant-{version}-libs.zip.sha256", "octant-libs-checksum", "file"),
        (f"octant-lint-{version}.jar", "octant-lint", "application"),
        (f"octant-bench-{version}.jar", "octant-bench", "application"),
    ]
    components = []
    for filename, cname, ctype in first_party:
        data = files[f"artifacts/{filename}"]
        components.append({
            "type": ctype,
            "bom-ref": f"artifact:{filename}",
            "group": "cc.wecraft.octant",
            "name": cname,
            "version": version,
            "hashes": [{"alg": "SHA-256", "content": sha256_bytes(data)}],
            "licenses": [{"license": {"id": license_id}}],
            "properties": [{"name": "octant:artifactPath", "value": f"artifacts/{filename}"}],
        })
    components.extend([
        {
            "type": "library",
            "bom-ref": "thirdparty:org.yaml:snakeyaml:2.2",
            "group": "org.yaml",
            "name": "snakeyaml",
            "version": "2.2",
            "purl": "pkg:maven/org.yaml/snakeyaml@2.2",
            "licenses": [{"license": {"id": "Apache-2.0"}}],
            "properties": [
                {"name": "octant:embeddedIn", "value": f"artifacts/octant-lint-{version}.jar"},
                {"name": "octant:embeddedIn", "value": f"artifacts/octant-bench-{version}.jar"},
            ],
        },
        {
            "type": "library",
            "bom-ref": "thirdparty:org.xerial:sqlite-jdbc:3.46.1.0",
            "group": "org.xerial",
            "name": "sqlite-jdbc",
            "version": "3.46.1.0",
            "purl": "pkg:maven/org.xerial/sqlite-jdbc@3.46.1.0",
            "hashes": [{"alg": "SHA-256", "content": sha256_bytes(sqlite_inner)}],
            "licenses": [{"license": {"id": "Apache-2.0"}}],
            "properties": [{"name": "octant:bundledIn", "value": f"artifacts/Octant-{version}-libs.zip!{SQLITE_PATH}"}],
        },
        {
            "type": "library",
            "bom-ref": "thirdparty:com.mysql:mysql-connector-j:9.1.0",
            "group": "com.mysql",
            "name": "mysql-connector-j",
            "version": "9.1.0",
            "purl": "pkg:maven/com.mysql/mysql-connector-j@9.1.0",
            "hashes": [{"alg": "SHA-256", "content": sha256_bytes(mysql_inner)}],
            "licenses": [{"license": {"name": "GPLv2 with Universal FOSS Exception"}}],
            "properties": [{"name": "octant:bundledIn", "value": f"artifacts/Octant-{version}-libs.zip!{MYSQL_PATH}"}],
        },
    ])
    artifact_refs = [f"artifact:{name}" for name in names]
    root_ref = f"octant:{version}"
    sbom = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "serialNumber": "urn:uuid:11111111-2222-4333-8444-555555555555",
        "version": 1,
        "metadata": {
            "timestamp": "2027-01-01T12:00:00+08:00",
            "tools": {"components": [{"type": "application", "supplier": {"name": "Atelier-Official"}, "name": "fixture", "version": "1"}]},
            "component": {
                "type": "application",
                "bom-ref": root_ref,
                "name": "Octant",
                "version": version,
                "licenses": [{"license": {"id": license_id}}],
            },
        },
        "components": components,
        "dependencies": [
            {"ref": root_ref, "dependsOn": artifact_refs},
            {"ref": f"artifact:octant-lint-{version}.jar", "dependsOn": ["thirdparty:org.yaml:snakeyaml:2.2"]},
            {"ref": f"artifact:octant-bench-{version}.jar", "dependsOn": ["thirdparty:org.yaml:snakeyaml:2.2"]},
            {"ref": f"artifact:Octant-{version}-libs.zip", "dependsOn": [
                "thirdparty:org.xerial:sqlite-jdbc:3.46.1.0",
                "thirdparty:com.mysql:mysql-connector-j:9.1.0",
            ]},
        ],
    }
    files["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()
    return files


def compose_manifest_sums(base_payload: dict[str, bytes], version: str) -> dict[str, bytes]:
    payload = dict(base_payload)
    payload.pop("MANIFEST.json", None)
    payload.pop("SHA256SUMS.txt", None)
    manifest = {
        "schemaVersion": 1,
        "product": "Octant",
        "version": version,
        "bundle": {"format": "zip", "root": f"Octant-{version}"},
        "source": {
            "commit": "0" * 40,
            "commitDate": "2027-01-01T12:00:00+08:00",
            "dirty": False,
        },
        "excluded": [
            f"dist/{version}/dev/probe-alpha-{version}.jar",
            f"dist/{version}/dev/probe-beta-{version}.jar",
            f"dist/{version}/选型说明.md",
            f"dist/{version}/SHA256SUMS.txt",
        ],
        "files": [
            {"path": p, "bytes": len(payload[p]), "sha256": sha256_bytes(payload[p])}
            for p in sorted(payload)
        ],
    }
    payload["MANIFEST.json"] = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode()
    payload["SHA256SUMS.txt"] = "".join(
        f"{sha256_bytes(payload[p])}  {p}\n"
        for p in sorted(p for p in payload if p != "SHA256SUMS.txt")
    ).encode()
    return payload


def finalize_fixture(
    base_payload: dict[str, bytes],
    out_dir: pathlib.Path,
    version: str = "1.3.0",
    *,
    name: str = "Octant-1.3.0-release.zip",
    manifest_mutator=None,
    sbom_sidecar_mutator=None,
    stale_sha_sidecar: bool = False,
    append_duplicate: bool = False,
    skip_sums_rebuild: bool = False,
) -> pathlib.Path:
    payload = dict(base_payload)
    if not skip_sums_rebuild:
        payload = compose_manifest_sums(payload, version)
        if manifest_mutator is not None:
            manifest = json.loads(payload["MANIFEST.json"])
            manifest_mutator(manifest)
            payload["MANIFEST.json"] = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode()
            payload["SHA256SUMS.txt"] = "".join(
                f"{sha256_bytes(payload[p])}  {p}\n"
                for p in sorted(p for p in payload if p != "SHA256SUMS.txt")
            ).encode()
    zip_bytes = _zip_bytes({f"Octant-{version}/{p}": payload[p] for p in payload})
    zip_path = out_dir / name
    zip_path.write_bytes(zip_bytes)
    if append_duplicate:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            with zipfile.ZipFile(zip_path, "a") as archive:
                archive.writestr(f"Octant-{version}/README.md", b"duplicate")
        zip_bytes = zip_path.read_bytes()
    if stale_sha_sidecar:
        (out_dir / (name + ".sha256")).write_text(
            f"{'0' * 64}  {name}\n", encoding="utf-8", newline="\n"
        )
    else:
        (out_dir / (name + ".sha256")).write_text(
            f"{sha256_bytes(zip_bytes)}  {name}\n", encoding="utf-8", newline="\n"
        )
    sbom_sidecar = payload.get("SBOM.cdx.json", b"")
    if sbom_sidecar_mutator is not None:
        sbom_sidecar = sbom_sidecar_mutator(sbom_sidecar)
    (out_dir / f"Octant-{version}-sbom.cdx.json").write_bytes(sbom_sidecar)
    return zip_path


def run_self_test() -> int:
    version = "1.3.0"
    base_raw = make_fixture_payload(version)
    base = compose_manifest_sums(base_raw, version)
    rejected = 0
    baseline_checks = 0
    cases: list[tuple[str, callable, str]] = []

    def add_case(name: str, mutate, expected_fragment: str) -> None:
        cases.append((name, mutate, expected_fragment))

    with tempfile.TemporaryDirectory(prefix="octant-release-bundle-selftest-") as tmp:
        tmp_path = pathlib.Path(tmp)
        baseline_zip = finalize_fixture(base, tmp_path, version, skip_sums_rebuild=True)
        baseline_checks, baseline_failures = verify_bundle(
            baseline_zip, version, repo_checks=False, root=None
        )
        if baseline_failures:
            print("release-bundle: self-test fixture baseline failed:", file=sys.stderr)
            for item in baseline_failures:
                print(f"  - {item}", file=sys.stderr)
            return 1

        def run_mutation(index: int, name: str, mutate, expected_fragment: str) -> bool:
            case_dir = tmp_path / f"neg-{index:02d}"
            case_dir.mkdir()
            payload = copy.deepcopy(base)
            options: dict[str, object] = {}
            mutate(payload, options)
            zip_path = finalize_fixture(
                payload,
                case_dir,
                version,
                name=options.get("name", f"Octant-{version}-release.zip"),
                manifest_mutator=options.get("manifest_mutator"),
                sbom_sidecar_mutator=options.get("sbom_sidecar_mutator"),
                stale_sha_sidecar=bool(options.get("stale_sha_sidecar", False)),
                append_duplicate=bool(options.get("append_duplicate", False)),
                skip_sums_rebuild=bool(options.get("skip_sums_rebuild", False)),
            )
            _, failures = verify_bundle(zip_path, version, repo_checks=False, allow_dirty=False, root=None)
            return any(expected_fragment in failure for failure in failures)

        def add_dev_probe(payload, options):
            payload[f"dev/probe-alpha-{version}.jar"] = b"PK\x05\x06" + b"\x00" * 18

        add_case("add-dev-probe", add_dev_probe, "unexpected bundle entry")

        def add_internal_doc(payload, options):
            payload["docs/41-商用化审视与下阶段计划.md"] = b"# internal\n"

        add_case("add-internal-doc", add_internal_doc, "unexpected bundle entry")

        def remove_notice(payload, options):
            payload.pop("NOTICE", None)

        add_case("remove-notice", remove_notice, "missing bundle entry: NOTICE")

        def tamper_artifact_skip_rebuild(payload, options):
            payload[f"artifacts/Octant-{version}-mc1.21.jar"] = payload[
                f"artifacts/Octant-{version}-mc1.21.jar"
            ] + b"tamper"
            options["skip_sums_rebuild"] = True

        add_case("tamper-artifact-stale-hash", tamper_artifact_skip_rebuild, "SHA256SUMS hash mismatch")

        def remove_sbom_component(payload, options):
            sbom = json.loads(payload["SBOM.cdx.json"])
            sbom["components"] = [
                c for c in sbom["components"]
                if c.get("bom-ref") != "thirdparty:org.yaml:snakeyaml:2.2"
            ]
            payload["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()

        add_case("remove-sbom-component", remove_sbom_component, "SBOM component inventory mismatch")

        def corrupt_sbom_hash(payload, options):
            sbom = json.loads(payload["SBOM.cdx.json"])
            for component in sbom["components"]:
                if component.get("bom-ref") == "thirdparty:org.xerial:sqlite-jdbc:3.46.1.0":
                    component["hashes"][0]["content"] = "f" * 64
            payload["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()

        add_case("corrupt-sbom-hash", corrupt_sbom_hash, "SBOM inner jar hash mismatch")

        def set_tools_vendor(payload, options):
            sbom = json.loads(payload["SBOM.cdx.json"])
            tool = sbom["metadata"]["tools"]["components"][0]
            tool.pop("supplier", None)
            tool["vendor"] = "Atelier-Official"
            payload["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()

        add_case("sbom-tools-vendor", set_tools_vendor, "must use supplier")

        def strip_snakeyaml_from_lint(payload, options):
            target = f"artifacts/octant-lint-{version}.jar"
            with zipfile.ZipFile(io.BytesIO(payload[target])) as archive:
                entries = {n: archive.read(n) for n in archive.namelist() if n != SNAKEYAML_PROP}
            payload[target] = _zip_bytes(entries)

        add_case("strip-snakeyaml-evidence", strip_snakeyaml_from_lint, "missing embedded SnakeYAML pom.properties")

        def set_manifest_dirty(payload, options):
            def mutate(manifest):
                manifest["source"]["dirty"] = True
            options["manifest_mutator"] = mutate

        add_case("manifest-dirty", set_manifest_dirty, "MANIFEST source.dirty must be false")

        def set_manifest_version(payload, options):
            def mutate(manifest):
                manifest["version"] = "9.9.9"
            options["manifest_mutator"] = mutate

        add_case("manifest-version", set_manifest_version, "MANIFEST version mismatch")

        def drop_sums_entry(payload, options):
            lines = payload["SHA256SUMS.txt"].decode().splitlines()
            payload["SHA256SUMS.txt"] = ("\n".join(lines[:-1]) + "\n").encode()
            options["skip_sums_rebuild"] = True

        add_case("sums-missing-entry", drop_sums_entry, "SHA256SUMS missing entry")

        def self_list_sums(payload, options):
            lines = payload["SHA256SUMS.txt"].decode().splitlines()
            lines.append("0" * 64 + "  SHA256SUMS.txt")
            payload["SHA256SUMS.txt"] = ("\n".join(lines) + "\n").encode()
            options["skip_sums_rebuild"] = True

        add_case("sums-self-listed", self_list_sums, "SHA256SUMS.txt must not list itself")

        def unsafe_path(payload, options):
            # 写一个 ../ 越界条目：在 payload 的最终 zip 中额外加入，不重建 sums/manifest。
            pass

        # 越界路径、符号链接与重复条目需要直接操作 zip，单独构造。
        case_dir = tmp_path / "neg-unsafe-path"
        case_dir.mkdir()
        unsafe_zip = case_dir / f"Octant-{version}-release.zip"
        unsafe_zip.write_bytes(baseline_zip.read_bytes())
        with zipfile.ZipFile(unsafe_zip, "a") as archive:
            archive.writestr(f"Octant-{version}/../evil.txt", b"evil")
        (case_dir / (unsafe_zip.name + ".sha256")).write_text(
            f"{sha256_bytes(unsafe_zip.read_bytes())}  {unsafe_zip.name}\n", encoding="utf-8"
        )
        (case_dir / f"Octant-{version}-sbom.cdx.json").write_bytes(base["SBOM.cdx.json"])
        _, failures = verify_bundle(unsafe_zip, version, repo_checks=False)
        if any("unsafe entry path" in f for f in failures) or any("entry outside bundle root" in f for f in failures):
            rejected += 1
        else:
            print(f"release-bundle: self-test negative case 'unsafe-path' was NOT rejected as expected: {failures}", file=sys.stderr)
            return 1

        case_dir = tmp_path / "neg-symlink"
        case_dir.mkdir()
        symlink_zip = case_dir / f"Octant-{version}-release.zip"
        symlink_zip.write_bytes(baseline_zip.read_bytes())
        with zipfile.ZipFile(symlink_zip, "a") as archive:
            info = zipfile.ZipInfo(f"Octant-{version}/evil-link")
            info.create_system = 3
            info.external_attr = (0o120777 << 16)
            archive.writestr(info, "docs/43-服主手册.md".encode("utf-8"))
        (case_dir / (symlink_zip.name + ".sha256")).write_text(
            f"{sha256_bytes(symlink_zip.read_bytes())}  {symlink_zip.name}\n", encoding="utf-8"
        )
        (case_dir / f"Octant-{version}-sbom.cdx.json").write_bytes(base["SBOM.cdx.json"])
        _, failures = verify_bundle(symlink_zip, version, repo_checks=False)
        if any("symlink entry rejected" in f for f in failures):
            rejected += 1
        else:
            print("release-bundle: self-test negative case 'symlink' was NOT rejected as expected", file=sys.stderr)
            return 1

        case_dir = tmp_path / "neg-duplicate"
        case_dir.mkdir()
        duplicate_zip = finalize_fixture(base, case_dir, version, append_duplicate=True)
        _, failures = verify_bundle(duplicate_zip, version, repo_checks=False)
        if any("duplicate zip entries" in f for f in failures):
            rejected += 1
        else:
            print("release-bundle: self-test negative case 'duplicate-entry' was NOT rejected as expected", file=sys.stderr)
            return 1

        def stale_sha(payload, options):
            options["stale_sha_sidecar"] = True

        add_case("stale-sidecar-sha", stale_sha, "bundle sidecar hash mismatch")

        def sbom_sidecar_mismatch(payload, options):
            options["sbom_sidecar_mutator"] = lambda data: data + b" "

        add_case("sbom-sidecar-mismatch", sbom_sidecar_mismatch, "SBOM sidecar differs")

        def notice_missing_snakeyaml(payload, options):
            payload["NOTICE"] = payload["NOTICE"].replace(b"SnakeYAML org.yaml:snakeyaml:2.2", b"removed")

        add_case("notice-missing-snakeyaml", notice_missing_snakeyaml, "NOTICE missing third-party declaration")

        def sbom_dependency_broken(payload, options):
            sbom = json.loads(payload["SBOM.cdx.json"])
            for dependency in sbom["dependencies"]:
                if dependency.get("ref") == f"artifact:octant-lint-{version}.jar":
                    dependency["dependsOn"] = ["thirdparty:missing:component:1.0"]
            payload["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()

        add_case("sbom-broken-dependency", sbom_dependency_broken, "SBOM dependency target unknown")

        def sbom_remove_license(payload, options):
            sbom = json.loads(payload["SBOM.cdx.json"])
            for component in sbom["components"]:
                if component.get("bom-ref") == "thirdparty:com.mysql:mysql-connector-j:9.1.0":
                    component["licenses"] = []
            payload["SBOM.cdx.json"] = (json.dumps(sbom, ensure_ascii=False, indent=2) + "\n").encode()

        add_case("sbom-remove-license", sbom_remove_license, "SBOM component missing license")

        def manifest_missing_file_entry(payload, options):
            def mutate(manifest):
                manifest["files"] = [f for f in manifest["files"] if f["path"] != "README.md"]
            options["manifest_mutator"] = mutate

        add_case("manifest-missing-file", manifest_missing_file_entry, "MANIFEST files coverage mismatch")

        for index, (name, mutate, expected) in enumerate(cases, 1):
            if not run_mutation(index, name, mutate, expected):
                print(f"release-bundle: self-test negative case {name!r} was NOT rejected as expected ({expected})", file=sys.stderr)
                return 1
            rejected += 1

    print(f"release-bundle: self-test OK (fixture baseline {baseline_checks} checks, {rejected} negative cases rejected)")
    return 0


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", help="发行包 zip 路径（默认 dist/release/Octant-<ver>-release.zip）")
    parser.add_argument("--allow-dirty", action="store_true", help="允许脏工作区/脏 MANIFEST（仅开发验证）")
    parser.add_argument("--self-test", action="store_true", help="运行合成夹具自测与负样本")
    args = parser.parse_args(argv)
    if args.self_test:
        return run_self_test()

    root = common.REPO_ROOT
    version = version_from_gradle(root)
    bundle_path = (
        common.resolve_input(args.bundle)
        if args.bundle
        else root / "dist" / "release" / f"Octant-{version}-release.zip"
    )
    checks, failures = verify_bundle(
        bundle_path,
        version,
        repo_checks=args.bundle is None or bundle_path.resolve().is_relative_to((root / "dist" / "release").resolve()),
        allow_dirty=args.allow_dirty,
        root=root,
    )
    if failures:
        for failure in failures:
            print(f"release-bundle: {failure}", file=sys.stderr)
        return 1
    print(f"release-bundle: OK ({bundle_path.name}, {checks} checks, sha256={sha256_bytes(bundle_path.read_bytes())})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
