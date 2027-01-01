#!/usr/bin/env python3
"""通用工具类的离线门禁：编译 tools/harness/UtilCheck.java，只跑不依赖
Bukkit 的 Times/Numbers/Rolls/Strings。ItemStacks/ItemBuilder/Inventories/
Locations/Players 由服务端内的 /probe util 验证，避免离线 JVM 初始化 Bukkit 注册表。
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import shutil
import sys

import verify_common as common

MIN_CHECKS = 50


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="通用工具类离线门禁")
    parser.add_argument("--java-home", default=None, help="指定 JDK 根目录（默认按 JDK21 规则探测）")
    args = parser.parse_args(argv)

    root = common.REPO_ROOT
    javac, java = common.find_jdk(args.java_home)
    if javac is None or java is None:
        print("FAIL jdk :: javac/java not found (set JAVA_HOME_21 or JAVA_HOME)", file=sys.stderr)
        return 1

    api = root / "octant-api" / "build" / "classes" / "java" / "main"
    source = root / "tools" / "harness" / "UtilCheck.java"
    work = root / ".runtime-test" / "util-check"
    classes = work / "classes"
    log = work / "util.log"

    if not api.is_dir():
        print("FAIL classes :: run ./gradlew :octant-api:compileJava first", file=sys.stderr)
        return 1
    if not source.is_file():
        print(f"FAIL source :: {source}", file=sys.stderr)
        return 1

    work.mkdir(parents=True, exist_ok=True)
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir(parents=True, exist_ok=True)

    compiled = common.run_process([str(javac), "-encoding", "UTF-8", "-cp", str(api), "-d", str(classes), str(source)])
    if compiled.returncode != 0:
        if compiled.stdout:
            print(compiled.stdout, file=sys.stderr)
        print("FAIL compile :: UtilCheck.java", file=sys.stderr)
        return 1

    run_cp = os.pathsep.join(str(p) for p in (classes, api))
    result = common.run_process([str(java), "-Dfile.encoding=UTF-8", "-cp", run_cp, "UtilCheck"])
    output = result.stdout or ""
    log.write_text(output, encoding="utf-8")
    sys.stdout.write(output)
    sys.stdout.flush()
    if result.returncode != 0:
        print(f"util: FAILED (log {log})", file=sys.stderr)
        return 1

    passed = len(re.findall(r"^CHECK \S+ ok ", output, re.MULTILINE))
    failed = len(re.findall(r"^CHECK \S+ fail ", output, re.MULTILINE))
    if failed > 0:
        print(f"util: FAILED ({failed} assertions, log {log})", file=sys.stderr)
        return 1
    if passed < MIN_CHECKS:
        print(f"util: FAILED (only {passed} assertions ran)", file=sys.stderr)
        return 1
    print(f"util: OK ({passed} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
