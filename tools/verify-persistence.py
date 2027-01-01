#!/usr/bin/env python3
"""持久化 I/O / 冷备还原 / 故障注入 / 强杀恢复离线门禁。

编译并运行 `tools/harness/PersistenceCheck.java`（真实 sqlite-jdbc +
生产同款 SimpleDataService，不启动服务端），解析单行 JSON 输出并做独立
口径校验；`--self-test` 对结果副本注入 13 个变异负样本，全部必须被拒绝。
"""

from __future__ import annotations

import argparse
import copy
import json
import os
import pathlib
import re
import shutil
import sys

import verify_common as common

REQUIRED_CHECKS = {
    "initial-write-entries",
    "initial-write-checksum",
    "initial-write-positive",
    "db-file-positive",
    "wal-present-after-flush",
    "wal-checkpoint-on-close",
    "cold-read-all-valid",
    "cold-read-checksum",
    "cold-read-latency-order",
    "mutation-flush-positive",
    "reopen-mutated-exact",
    "reopen-mutated-checksum",
    "reopen-mutated-list-size",
    "integrity-check-ok",
    "schema-version-1",
    "backup-copy-identical",
    "backup-restore-exact",
    "readonly-write-rejected",
    "readonly-file-unchanged",
    "readonly-recovers-after-clear",
    "schema-version-99-rejected",
    "schema-version-99-preserved",
    "schema-bad-db-integrity",
    "crash-child-exit",
    "crash-integrity-ok",
    "crash-flushed-all-intact",
    "crash-unflushed-not-corrupt",
    "crash-list-consistent",
}
HEX64 = re.compile(r"^[0-9a-f]{64}$")


def is_num(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def validate(result: object) -> list[str]:
    failures: list[str] = []

    def fail(message: str) -> None:
        failures.append(message)

    if not isinstance(result, dict):
        return ["result is not a JSON object"]
    if result.get("harness") != "persistence-check":
        fail("harness mismatch")
    if result.get("schemaVersion") != 1:
        fail("schemaVersion must be 1")
    if result.get("passed") is not True:
        fail("passed must be true")
    checks = result.get("checks")
    if not isinstance(checks, list) or not checks:
        fail("checks missing")
        checks = []
    names: list[str] = []
    for check in checks:
        if not isinstance(check, dict):
            fail("check item not object")
            continue
        name = check.get("name")
        if not isinstance(name, str) or not name:
            fail("check name missing")
            continue
        names.append(name)
        if check.get("ok") is not True:
            fail(f"check failed: {name}")
        if not isinstance(check.get("detail"), str):
            fail(f"check detail not string: {name}")
    if len(names) != len(set(names)):
        fail("duplicate check names")
    missing = REQUIRED_CHECKS - set(names)
    if missing:
        fail(f"missing required checks: {sorted(missing)}")
    if result.get("checkCount") != len(checks) or len(checks) < len(REQUIRED_CHECKS):
        fail("checkCount mismatch or too small")

    env = result.get("environment") or {}
    if not isinstance(env, dict):
        env = {}
        fail("environment missing")
    if env.get("entries") != 2000 or env.get("payloadBytes") != 512 or env.get("cacheLimit") != 1024:
        fail("environment fixture mismatch")
    if not isinstance(env.get("java"), str) or not env.get("java"):
        fail("environment.java missing")
    if not re.match(r"^\d+\.\d+", str(env.get("sqlite", ""))):
        fail("environment.sqlite invalid")

    metrics = result.get("metrics") or {}
    files = result.get("files") or {}
    if not isinstance(metrics, dict) or not isinstance(files, dict):
        return failures + ["metrics/files missing"]

    initial = metrics.get("initialWrite") or {}
    cold = metrics.get("coldRead") or {}
    mutation = metrics.get("mutation") or {}
    reopen = metrics.get("reopenVerify") or {}
    restore = metrics.get("backupRestore") or {}
    readonly = metrics.get("readonly") or {}
    schema_guard = metrics.get("schemaGuard") or {}
    crash = metrics.get("crash") or {}

    init_checksum = initial.get("checksum")
    mutated_checksum = mutation.get("checksum")
    if not isinstance(init_checksum, str) or not HEX64.match(init_checksum):
        fail("initialWrite.checksum not sha-256")
    if not isinstance(mutated_checksum, str) or not HEX64.match(mutated_checksum):
        fail("mutation.checksum not sha-256")
    if initial.get("entries") != 2000 or initial.get("payloadBytes") != 512:
        fail("initialWrite fixture mismatch")
    for key in ("enqueueMs", "flushMs", "totalMs", "writesPerSec"):
        if not is_num(initial.get(key)) or initial.get(key, 0) <= 0:
            fail(f"initialWrite.{key} must be > 0")
    if is_num(initial.get("enqueueMs")) and is_num(initial.get("flushMs")) and is_num(initial.get("totalMs")):
        total = initial["enqueueMs"] + initial["flushMs"]
        if abs(total - initial["totalMs"]) > max(1.0, total * 0.02):
            fail("initialWrite.totalMs inconsistent with enqueueMs+flushMs")

    if cold.get("entries") != 2000 or cold.get("okCount") != 2000:
        fail("coldRead must read 2000/2000")
    if cold.get("checksum") != init_checksum:
        fail("coldRead checksum differs from initialWrite")
    for key in ("readMs", "avgMs", "p50Ms", "p95Ms", "p99Ms", "maxMs", "avgUs", "p95Us", "p99Us", "maxUs"):
        if not is_num(cold.get(key)) or cold.get(key, 0) <= 0:
            fail(f"coldRead.{key} must be > 0")
    if all(is_num(cold.get(key)) for key in ("p50Ms", "p95Ms", "p99Ms", "maxMs")):
        if not (cold["p50Ms"] <= cold["p95Ms"] <= cold["p99Ms"] <= cold["maxMs"]):
            fail("coldRead percentile order invalid")
    if is_num(cold.get("avgMs")) and is_num(cold.get("p50Ms")) and cold["avgMs"] + 0.01 < cold["p50Ms"]:
        fail("coldRead avgMs below p50Ms")

    if mutation.get("remaining") != 1800 or mutation.get("updated") != 400 or mutation.get("deleted") != 200:
        fail("mutation fixture mismatch")
    if not is_num(mutation.get("flushMs")) or mutation.get("flushMs", 0) <= 0:
        fail("mutation.flushMs must be > 0")
    if reopen.get("entries") != 1800 or reopen.get("okCount") != 1800:
        fail("reopenVerify must verify 1800/1800")
    if reopen.get("checksum") != mutated_checksum:
        fail("reopenVerify checksum mismatch")
    if reopen.get("integrity") != "ok" or reopen.get("schemaVersion") != 1:
        fail("reopenVerify integrity/schema invalid")

    if restore.get("entries") != 1800 or restore.get("okCount") != 1800:
        fail("backupRestore must verify 1800/1800")
    if restore.get("checksum") != mutated_checksum:
        fail("backupRestore checksum mismatch")
    for key in ("sourceSha256", "copySha256"):
        if not isinstance(restore.get(key), str) or not HEX64.match(restore.get(key)):
            fail(f"backupRestore.{key} not sha-256")
    if restore.get("sourceSha256") != restore.get("copySha256"):
        fail("backupRestore copied file hash differs")
    if not is_num(restore.get("copiedBytes")) or restore.get("copiedBytes", 0) <= 0:
        fail("backupRestore.copiedBytes must be > 0")

    if readonly.get("readOnlySet") is not True or readonly.get("enforced") is not True:
        fail("readonly write injection not enforced")
    if readonly.get("fileUnchanged") is not True or readonly.get("readableAfterClear") is not True:
        fail("readonly injection mutated file or did not recover")
    if not isinstance(readonly.get("error"), str) or "DataException" not in readonly.get("error", ""):
        fail("readonly error must be a DataException")

    if schema_guard.get("version") != 99 or schema_guard.get("rejected") is not True:
        fail("bad schema version not rejected")
    if schema_guard.get("schemaStill") != 99 or schema_guard.get("integrity") != "ok":
        fail("bad schema version was altered or db corrupt")
    if "unsupported data schema version: 99" not in str(schema_guard.get("error", "")):
        fail("bad schema error message missing version detail")

    if crash.get("childExit") != 42:
        fail("crash child exit code must be 42")
    if crash.get("integrity") != "ok":
        fail("crash integrity_check not ok")
    if crash.get("flushedExpected") != 500 or crash.get("flushedOk") != 500:
        fail("crash flushed batch not fully intact")
    if crash.get("unflushedExpected") != 100 or crash.get("unflushedBad") != 0:
        fail("crash unflushed batch corrupt")
    if not is_num(crash.get("unflushedPresent")) or not (0 <= crash["unflushedPresent"] <= 100):
        fail("crash unflushedPresent out of range")
    if crash.get("listSize") != 500 + (crash.get("unflushedPresent") if is_num(crash.get("unflushedPresent")) else -1000):
        fail("crash listSize inconsistent")

    for key in ("dbBeforeCloseBytes", "walBeforeCloseBytes", "dbAfterCloseBytes", "dbRestoreBytes"):
        if not is_num(files.get(key)) or files.get(key, 0) <= 0:
            fail(f"files.{key} must be > 0")
    if files.get("walAfterCloseBytes") != 0 or files.get("shmAfterCloseBytes") != 0:
        fail("SQLite WAL/SHM not checkpointed on close")
    if is_num(files.get("dbAfterCloseBytes")) and is_num(files.get("dbBeforeCloseBytes")):
        if files["dbAfterCloseBytes"] < files["dbBeforeCloseBytes"]:
            fail("db size shrank after WAL checkpoint")
    return failures


def run_harness(javac: pathlib.Path, java: pathlib.Path, root: pathlib.Path, sqlite: pathlib.Path,
                slf4j: pathlib.Path) -> tuple[pathlib.Path | None, list[str]]:
    core = root / "octant-core" / "build" / "classes" / "java" / "main"
    api = root / "octant-api" / "build" / "classes" / "java" / "main"
    source = root / "tools" / "harness" / "PersistenceCheck.java"
    work = root / ".runtime-test" / "persistence-check"
    classes = work / "classes"
    result_file = work / "result.json"
    errors: list[str] = []
    if not core.is_dir() or not api.is_dir():
        return None, ["run ./gradlew :octant-core:compileJava :octant-api:compileJava first"]
    if not source.is_file():
        return None, [f"missing harness source: {source}"]
    work.mkdir(parents=True, exist_ok=True)
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir(parents=True, exist_ok=True)

    compile_cp = os.pathsep.join(str(p) for p in (core, api, sqlite, slf4j))
    compiled = common.run_process([str(javac), "-encoding", "UTF-8", "-cp", compile_cp, "-d", str(classes), str(source)])
    if compiled.returncode != 0:
        return None, [f"harness compile failed: {(compiled.stdout or '').strip()[:500]}"]

    run_cp = os.pathsep.join(str(p) for p in (classes, core, api, sqlite, slf4j))
    result = common.run_process([str(java), "--enable-native-access=ALL-UNNAMED",
                                 "-Dfile.encoding=UTF-8", "-cp", run_cp, "PersistenceCheck"])
    stdout = (result.stdout or "").strip()
    (work / "harness.log").write_text(stdout + "\n", encoding="utf-8")
    if result.returncode != 0:
        return None, [f"harness failed exit={result.returncode}: {stdout[:800]}"]
    lines = [line for line in stdout.splitlines() if line.strip()]
    other = [line for line in lines if not line.startswith("SLF4J(W):")]
    if len(other) != 1 or not other[0].startswith("{"):
        return None, [f"harness must print exactly one JSON line, got {len(other)} non-SLF4J lines"]
    try:
        parsed = json.loads(other[0])
    except ValueError as error:
        return None, [f"harness JSON parse failed: {error}"]
    result_file.write_text(other[0] + "\n", encoding="utf-8")
    return result_file, errors


def self_test(result: dict) -> int:
    baseline_failures = validate(result)
    if baseline_failures:
        print(f"persistence: self-test baseline FAILED: {baseline_failures[0]}", file=sys.stderr)
        return 1
    cases: list[tuple[str, object]] = []

    def mutate(name: str, fn) -> None:
        clone = copy.deepcopy(result)
        fn(clone)
        cases.append((name, clone))

    mutate("passed-false", lambda d: d.update(passed=False))
    mutate("missing-check", lambda d: d["checks"].pop(0))
    mutate("check-false", lambda d: d["checks"][6].update(ok=False))
    mutate("cold-checksum", lambda d: d["metrics"]["coldRead"].update(checksum="0" * 64))
    mutate("cold-percentile", lambda d: d["metrics"]["coldRead"].update(p95Ms=0.001, p50Ms=9.0))
    mutate("initial-throughput-zero", lambda d: d["metrics"]["initialWrite"].update(writesPerSec=0))
    mutate("reopen-integrity", lambda d: d["metrics"]["reopenVerify"].update(integrity="corrupt"))
    mutate("backup-sha", lambda d: d["metrics"]["backupRestore"].update(copySha256="f" * 64))
    mutate("readonly-not-enforced", lambda d: d["metrics"]["readonly"].update(enforced=False))
    mutate("schema-not-rejected", lambda d: d["metrics"]["schemaGuard"].update(rejected=False))
    mutate("crash-flushed-short", lambda d: d["metrics"]["crash"].update(flushedOk=499))
    mutate("wal-left-on-close", lambda d: d["files"].update(walAfterCloseBytes=4096))
    mutate("env-wrong-entries", lambda d: d["environment"].update(entries=1000))
    rejected = 0
    for name, mutated in cases:
        failures = validate(mutated)
        if not failures:
            print(f"persistence: self-test negative NOT rejected: {name}", file=sys.stderr)
            return 1
        rejected += 1
    print(f"persistence: self-test baseline OK ({len(REQUIRED_CHECKS)} checks)")
    print(f"persistence: self-test OK ({rejected} negative cases rejected)")
    return 0


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="持久化 I/O 与恢复离线门禁")
    parser.add_argument("--java-home", default=None, help="指定 JDK 根目录（默认按 JDK21 规则探测）")
    parser.add_argument("--result", default=None, help="只校验既有 result.json（不再编译运行 harness）")
    parser.add_argument("--self-test", action="store_true", help="追加变异负样本自检")
    args = parser.parse_args(argv)

    root = common.REPO_ROOT
    if args.result:
        result_file = common.resolve_input(args.result)
        if not result_file.is_file():
            print(f"FAIL result :: {result_file}", file=sys.stderr)
            return 2
        try:
            data = json.loads(result_file.read_text(encoding="utf-8"))
        except ValueError as error:
            print(f"FAIL result-json :: {error}", file=sys.stderr)
            return 2
    else:
        javac, java = common.find_jdk(args.java_home)
        if javac is None or java is None:
            print("FAIL jdk :: javac/java not found (set JAVA_HOME_21 or JAVA_HOME)", file=sys.stderr)
            return 2
        sqlite = common.find_cached_jar("org.xerial", "sqlite-jdbc")
        if sqlite is None:
            print("FAIL sqlite-driver :: sqlite-jdbc jar not found in Gradle cache", file=sys.stderr)
            return 2
        slf4j = common.find_cached_jar("org.slf4j", "slf4j-api")
        if slf4j is None:
            print("FAIL slf4j :: slf4j-api jar not found in Gradle cache", file=sys.stderr)
            return 2
        result_file, errors = run_harness(javac, java, root, sqlite, slf4j)
        if errors or result_file is None:
            for error in errors:
                print(f"FAIL harness :: {error}", file=sys.stderr)
            return 1
        try:
            data = json.loads(result_file.read_text(encoding="utf-8"))
        except ValueError as error:
            print(f"FAIL json :: {error}", file=sys.stderr)
            return 1

    failures = validate(data)
    if failures:
        for failure in failures:
            print(f"persistence: {failure}", file=sys.stderr)
        return 1
    print(f"persistence: OK ({data['checkCount']} checks)")
    if args.self_test:
        return self_test(data)
    return 0


if __name__ == "__main__":
    sys.exit(main())
