#!/usr/bin/env python3
"""data 缓存上限的离线门禁：编译 tools/harness/DataCacheCheck.java 并对临时
SQLite 库跑断言。不启服务端，失败时不依赖任何测试服状态。

依赖 Gradle 依赖缓存里的 sqlite-jdbc 与 slf4j-api（默认 ~/.gradle，可用
GRADLE_USER_HOME 覆盖），并需要先编译 octant-core 与 octant-api。
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import shutil
import sys

import verify_common as common

MIN_CHECKS = 18


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="data 缓存上限离线门禁")
    parser.add_argument("--java-home", default=None, help="指定 JDK 根目录（默认按 JDK21 规则探测）")
    args = parser.parse_args(argv)

    root = common.REPO_ROOT
    javac, java = common.find_jdk(args.java_home)
    if javac is None or java is None:
        print("FAIL jdk :: javac/java not found (set JAVA_HOME_21 or JAVA_HOME)", file=sys.stderr)
        return 1

    core = root / "octant-core" / "build" / "classes" / "java" / "main"
    api = root / "octant-api" / "build" / "classes" / "java" / "main"
    source = root / "tools" / "harness" / "DataCacheCheck.java"
    work = root / ".runtime-test" / "cache-check"
    classes = work / "classes"
    log = work / "data-cache.log"

    if not core.is_dir() or not api.is_dir():
        print("FAIL classes :: run ./gradlew :octant-core:compileJava first", file=sys.stderr)
        return 1
    if not source.is_file():
        print(f"FAIL source :: {source}", file=sys.stderr)
        return 1

    sqlite = common.find_cached_jar("org.xerial", "sqlite-jdbc")
    if sqlite is None:
        print(f"FAIL sqlite-driver :: no sqlite-jdbc-*.jar under {common.gradle_module_cache_dir('org.xerial', 'sqlite-jdbc')}", file=sys.stderr)
        return 1

    # sqlite-jdbc 3.46 起在类初始化时依赖 slf4j-api；服务端由宿主提供，
    # 离线 harness 需要自己补一份，否则会 NoClassDefFoundError: LoggerFactory。
    slf4j = common.find_cached_jar("org.slf4j", "slf4j-api")
    if slf4j is None:
        print(f"FAIL slf4j :: no slf4j-api-*.jar under {common.gradle_module_cache_dir('org.slf4j', 'slf4j-api')}", file=sys.stderr)
        return 1

    work.mkdir(parents=True, exist_ok=True)
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir(parents=True, exist_ok=True)

    compile_cp = os.pathsep.join(str(p) for p in (core, api, sqlite, slf4j))
    compiled = common.run_process([str(javac), "-encoding", "UTF-8", "-cp", compile_cp, "-d", str(classes), str(source)])
    if compiled.returncode != 0:
        if compiled.stdout:
            print(compiled.stdout, file=sys.stderr)
        print("FAIL compile :: DataCacheCheck.java", file=sys.stderr)
        return 1

    run_cp = os.pathsep.join(str(p) for p in (classes, core, api, sqlite, slf4j))
    result = common.run_process([str(java), "--enable-native-access=ALL-UNNAMED",
                                 "-Dfile.encoding=UTF-8", "-cp", run_cp, "DataCacheCheck"])
    output = result.stdout or ""
    log.write_text(output, encoding="utf-8")
    sys.stdout.write(output)
    sys.stdout.flush()
    if result.returncode != 0:
        print(f"data-cache: FAILED (log {log})", file=sys.stderr)
        return 1

    passed = len(re.findall(r"^CHECK \S+ ok ", output, re.MULTILINE))
    failed = len(re.findall(r"^CHECK \S+ fail ", output, re.MULTILINE))
    if failed > 0:
        print(f"data-cache: FAILED ({failed} assertions, log {log})", file=sys.stderr)
        return 1
    if passed < MIN_CHECKS:
        print(f"data-cache: FAILED (only {passed} assertions ran)", file=sys.stderr)
        return 1
    print(f"data-cache: OK ({passed} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
