#!/usr/bin/env python3
"""octant-lint 薄包装：定位 JDK 与 fat jar，转发参数并原样返回退出码。

用法：
    python tools/octant-lint.py lint examples/lint/clean
    python tools/octant-lint.py simulate --root examples/lint/clean --skill clean/ember

jar 查找顺序：环境变量 OCTANT_LINT_JAR → octant-lint/build/libs/octant-lint-<ver>.jar
→ dist/<ver>/octant-lint-<ver>.jar。找不到 jar 时提示先运行
`gradlew :octant-lint:jar`（或完整构建），返回退出码 2。
"""

from __future__ import annotations

import os
import pathlib
import re
import subprocess
import sys

import verify_common as common


def version_from_gradle_properties(root: pathlib.Path) -> str:
    match = re.search(r"^octantVersion=(.+)$", common.read_text(root / "gradle.properties"), re.MULTILINE)
    if not match:
        raise RuntimeError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


def locate_jar(root: pathlib.Path, version: str) -> pathlib.Path | None:
    name = f"octant-lint-{version}.jar"
    candidates: list[pathlib.Path] = []
    override = os.environ.get("OCTANT_LINT_JAR")
    if override:
        candidates.append(pathlib.Path(override).expanduser())
    candidates.append(root / "octant-lint" / "build" / "libs" / name)
    candidates.append(root / "dist" / version / name)
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def main() -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    try:
        version = version_from_gradle_properties(root)
    except RuntimeError as error:
        print(f"octant-lint wrapper: {error}", file=sys.stderr)
        return 2
    jar = locate_jar(root, version)
    if jar is None:
        print(
            f"octant-lint wrapper: 未找到 octant-lint-{version}.jar；"
            "请先运行 gradlew :octant-lint:jar 或完整构建",
            file=sys.stderr,
        )
        return 2
    _, java = common.find_jdk()
    if java is None:
        print("octant-lint wrapper: 未找到可用的 JDK 21（设置 JAVA_HOME_21 或 JAVA_HOME）", file=sys.stderr)
        return 2
    command = [
        str(java),
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
        "-jar",
        str(jar),
        *sys.argv[1:],
    ]
    return subprocess.run(command, check=False).returncode


if __name__ == "__main__":
    sys.exit(main())
