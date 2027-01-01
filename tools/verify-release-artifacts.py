#!/usr/bin/env python3
"""发布物完整性门禁：dist/<ver>/ 与根 libs/ 的 API 三件、内核 jar、SHA256SUMS 与第三方声明。"""

from __future__ import annotations

import hashlib
import io
import pathlib
import re
import struct
import sys
import zipfile

import verify_common as common


def version_from_gradle_properties(root: pathlib.Path) -> str:
    text = common.read_text(root / "gradle.properties")
    match = re.search(r"^octantVersion=(.+)$", text, re.MULTILINE)
    if not match:
        raise RuntimeError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_sums(directory: pathlib.Path, required: list[str], label: str, failures: list[str]) -> None:
    sums_file = directory / "SHA256SUMS.txt"
    if not sums_file.is_file():
        failures.append(f"{label}: missing SHA256SUMS.txt")
        return
    entries: dict[str, str] = {}
    for line in common.read_text(sums_file).splitlines():
        if not line.strip():
            continue
        parts = line.split(None, 1)
        if len(parts) != 2:
            failures.append(f"{label}: malformed SHA256SUMS line: {line}")
            continue
        entries[parts[1].strip()] = parts[0].strip().lower()
    for relative in required:
        path = directory / relative
        if not path.is_file():
            failures.append(f"{label}: missing {relative}")
            continue
        if relative not in entries:
            failures.append(f"{label}: {relative} not listed in SHA256SUMS.txt")
            continue
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if entries[relative] != digest:
            failures.append(f"{label}: hash mismatch for {relative}")
    for relative in entries:
        if not (directory / relative).is_file():
            failures.append(f"{label}: SHA256SUMS lists missing file {relative}")


def verify_notice_and_license(root: pathlib.Path, version: str, failures: list[str]) -> None:
    dist = root / "dist" / version
    for name in ("LICENSE", "NOTICE"):
        root_file = root / name
        dist_file = dist / name
        if not root_file.is_file():
            failures.append(f"compliance: missing root {name}")
            continue
        if not dist_file.is_file():
            failures.append(f"compliance: missing dist/{version}/{name}")
            continue
        if root_file.read_bytes() != dist_file.read_bytes():
            failures.append(f"compliance: root {name} differs from dist/{version}/{name}")

    license_file = root / "LICENSE"
    if license_file.is_file():
        license_text = common.read_text(license_file)
        for token in ("MIT License", "Permission is hereby granted", "Atelier-Official"):
            if token not in license_text:
                failures.append(f"compliance: LICENSE missing token {token!r}")
        for stale in ("商业许可协议", "非开源", "保留所有权利"):
            if stale in license_text:
                failures.append(f"compliance: LICENSE still contains non-open-source wording {stale!r}")

    notice_file = root / "NOTICE"
    if notice_file.is_file():
        notice_text = common.read_text(notice_file)
        notice_lower = notice_text.lower()
        for token in (
            "org.yaml:snakeyaml:2.2",
            "sqlite-jdbc:3.46.1.0",
            "mysql-connector-j:9.1.0",
            "junit jupiter 5.12.2",
            "junit platform 1.12.2",
        ):
            if token not in notice_lower:
                failures.append(f"compliance: NOTICE missing third-party declaration {token!r}")
        if "规划引入" in notice_text:
            failures.append("compliance: NOTICE still contains stale '规划引入' wording")
        if "不随发布物分发" not in notice_text:
            failures.append("compliance: NOTICE missing dev/test exclusion statement")
        if "MIT License" not in notice_text or "闭源商业分发" in notice_text:
            failures.append("compliance: NOTICE not aligned with MIT open-source distribution")


def verify_embedded_third_party(root: pathlib.Path, version: str, failures: list[str]) -> None:
    dist = root / "dist" / version
    for name in (f"octant-lint-{version}.jar", f"octant-bench-{version}.jar"):
        path = dist / name
        if not path.is_file():
            failures.append(f"compliance: missing {name}")
            continue
        try:
            with zipfile.ZipFile(path) as archive:
                names = archive.namelist()
                pom_path = "META-INF/maven/org.yaml/snakeyaml/pom.properties"
                if pom_path not in names:
                    failures.append(f"compliance: {name} missing embedded SnakeYAML pom.properties")
                else:
                    props = archive.read(pom_path).decode("utf-8", "replace")
                    for token in ("groupId=org.yaml", "artifactId=snakeyaml", "version=2.2"):
                        if token not in props:
                            failures.append(f"compliance: {name} embedded SnakeYAML mismatch ({token})")
                if not any(n.startswith("org/yaml/snakeyaml/") and n.endswith(".class") for n in names):
                    failures.append(f"compliance: {name} missing embedded SnakeYAML classes")
                unexpected = [
                    n
                    for n in names
                    if not n.endswith("/")
                    and n.startswith("META-INF/maven/")
                    and not n.startswith("META-INF/maven/org.yaml/snakeyaml/")
                ]
                if unexpected:
                    failures.append(f"compliance: {name} has undeclared embedded maven metadata: {unexpected[:3]}")
        except zipfile.BadZipFile:
            failures.append(f"compliance: {name} is not a valid zip/jar")

    for name in (f"Octant-{version}-mc1.21.jar", f"Octant-{version}-mc26.jar", f"octant-api-{version}.jar"):
        path = dist / name
        if not path.is_file():
            failures.append(f"compliance: missing {name}")
            continue
        try:
            with zipfile.ZipFile(path) as archive:
                bad = [
                    n
                    for n in archive.namelist()
                    if not n.endswith("/")
                    and (n.startswith("META-INF/maven/") or n.startswith("org/yaml/snakeyaml/"))
                ]
                if bad:
                    failures.append(f"compliance: {name} unexpectedly embeds third-party payload: {bad[:3]}")
        except zipfile.BadZipFile:
            failures.append(f"compliance: {name} is not a valid zip/jar")


def verify_libs_bundle(root: pathlib.Path, version: str, failures: list[str]) -> None:
    dist = root / "dist" / version
    libs_path = dist / f"Octant-{version}-libs.zip"
    sidecar = dist / f"Octant-{version}-libs.zip.sha256"
    if not libs_path.is_file():
        failures.append(f"compliance: missing Octant-{version}-libs.zip")
        return
    libs_sha = sha256_bytes(libs_path.read_bytes())
    if not sidecar.is_file():
        failures.append(f"compliance: missing Octant-{version}-libs.zip.sha256")
    else:
        side_text = common.read_text(sidecar).strip().split()
        if not side_text or side_text[0].lower() != libs_sha:
            failures.append(f"compliance: Octant-{version}-libs.zip.sha256 does not match libs zip")

    expected = {
        "libs/org/xerial/sqlite-jdbc/3.46.1.0/sqlite-jdbc-3.46.1.0.jar": {
            "coordinate": "org.xerial:sqlite-jdbc:3.46.1.0",
            "group": "org.xerial",
            "artifact": "sqlite-jdbc",
            "version": "3.46.1.0",
            "class_major": 53,
            "meta_kind": "pom",
        },
        "libs/com/mysql/mysql-connector-j/9.1.0/mysql-connector-j-9.1.0.jar": {
            "coordinate": "com.mysql:mysql-connector-j:9.1.0",
            "group": "com.mysql",
            "artifact": "mysql-connector-j",
            "version": "9.1.0",
            "class_major": 52,
            "meta_kind": "manifest",
        },
    }
    try:
        with zipfile.ZipFile(libs_path) as archive:
            names = archive.namelist()
            if "manifest.yml" not in names:
                failures.append("compliance: libs zip missing manifest.yml")
                return
            jar_paths = sorted(n for n in names if n.endswith(".jar"))
            if jar_paths != sorted(expected):
                failures.append(f"compliance: libs zip jar entries unexpected: {jar_paths}")
            manifest_text = archive.read("manifest.yml").decode("utf-8", "replace")
            for path, spec in expected.items():
                if path not in names:
                    failures.append(f"compliance: libs zip missing {path}")
                    continue
                inner_bytes = archive.read(path)
                inner_sha = sha256_bytes(inner_bytes)
                # manifest.yml 中逐项核对 coordinate / path / sha256 / bytes / class-major。
                block_match = re.search(
                    rf"-\s+id:\s*\S+.*?coordinate:\s*{re.escape(spec['coordinate'])}.*?"
                    rf"path:\s*{re.escape(path)}\s*\n\s*sha256:\s*([0-9a-f]{{64}})\s*\n\s*bytes:\s*(\d+)\s*\n\s*class-major:\s*(\d+)",
                    manifest_text,
                    re.DOTALL,
                )
                if not block_match:
                    failures.append(f"compliance: libs manifest missing/malformed entry for {spec['coordinate']}")
                else:
                    declared_sha, declared_bytes, declared_major = block_match.groups()
                    if declared_sha != inner_sha:
                        failures.append(f"compliance: libs manifest sha256 mismatch for {spec['coordinate']}")
                    if int(declared_bytes) != len(inner_bytes):
                        failures.append(f"compliance: libs manifest bytes mismatch for {spec['coordinate']}")
                    if int(declared_major) != spec["class_major"]:
                        failures.append(f"compliance: libs manifest class-major mismatch for {spec['coordinate']}")
                try:
                    with zipfile.ZipFile(io.BytesIO(inner_bytes)) as inner:
                        if spec["meta_kind"] == "pom":
                            props_path = f"META-INF/maven/{spec['group']}/{spec['artifact']}/pom.properties"
                            if props_path not in inner.namelist():
                                failures.append(f"compliance: {spec['coordinate']} inner jar missing pom.properties")
                            else:
                                props = inner.read(props_path).decode("utf-8", "replace")
                                for token in (
                                    f"groupId={spec['group']}",
                                    f"artifactId={spec['artifact']}",
                                    f"version={spec['version']}",
                                ):
                                    if token not in props:
                                        failures.append(
                                            f"compliance: {spec['coordinate']} pom.properties mismatch ({token})"
                                        )
                        else:
                            manifest_name = "META-INF/MANIFEST.MF"
                            manifest = (
                                inner.read(manifest_name).decode("utf-8", "replace")
                                if manifest_name in inner.namelist()
                                else ""
                            )
                            for token in (
                                "Implementation-Title: MySQL Connector/J",
                                f"Implementation-Version: {spec['version']}",
                                "Bundle-SymbolicName: com.mysql.cj",
                            ):
                                if token not in manifest:
                                    failures.append(
                                        f"compliance: {spec['coordinate']} manifest mismatch ({token})"
                                    )
                        first_class = next(
                            (n for n in inner.namelist() if n.endswith(".class") and not n.endswith("module-info.class")),
                            None,
                        )
                        if first_class is None:
                            failures.append(f"compliance: {spec['coordinate']} inner jar has no class entries")
                        else:
                            header = inner.read(first_class)[:8]
                            if len(header) < 8 or header[:4] != b"\xca\xfe\xba\xbe":
                                failures.append(f"compliance: {spec['coordinate']} inner jar class header invalid")
                            else:
                                major = struct.unpack(">H", header[6:8])[0]
                                if major != spec["class_major"]:
                                    failures.append(
                                        f"compliance: {spec['coordinate']} class major {major} != {spec['class_major']}"
                                    )
                except zipfile.BadZipFile:
                    failures.append(f"compliance: {spec['coordinate']} inner jar is not a valid zip/jar")
    except zipfile.BadZipFile:
        failures.append("compliance: libs zip is not a valid zip")


def main() -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    version = version_from_gradle_properties(root)
    required = [
        f"octant-api-{version}.jar",
        f"octant-api-{version}-sources.jar",
        f"octant-api-{version}-javadoc.jar",
        f"Octant-{version}-mc1.21.jar",
        f"Octant-{version}-mc26.jar",
    ]
    failures: list[str] = []
    verify_sums(root / "dist" / version, required + [f"Octant-{version}-libs.zip",
                f"octant-lint-{version}.jar",
                f"octant-bench-{version}.jar",
                f"dev/probe-alpha-{version}.jar", f"dev/probe-beta-{version}.jar"],
                f"dist/{version}", failures)
    verify_sums(root / "libs", required, "libs", failures)

    legacy_api = root / "libs" / "octant-api-1.2.0.jar"
    if not legacy_api.is_file():
        failures.append("libs: 1.2.0 frozen API artifact missing (must not be deleted/overwritten)")

    verify_notice_and_license(root, version, failures)
    verify_embedded_third_party(root, version, failures)
    verify_libs_bundle(root, version, failures)

    return common.report(
        "release-artifacts",
        failures,
        f"release-artifacts: OK ({version}: dist + libs + notice/embedded/libs)",
    )


if __name__ == "__main__":
    sys.exit(main())
