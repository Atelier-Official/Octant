#!/usr/bin/env python3
"""octant-bench 离线门禁：固定夹具、报告 schema、语义 checks、统计与阈值防回归。

运行前需要已经构建 octant-bench fat jar 与 dist/<版本>/（`gradlew build`）。
纯标准库实现，跨平台（Windows / Linux），不启动服务端、不访问网络。
"""

from __future__ import annotations

import copy
import json
import math
import pathlib
import re
import subprocess
import sys
import tempfile
import zipfile

import verify_common as common

EXPECTED_VERSION = "1.4.0"
EXPECTED_ROUNDS = 3
EXPECTED_WARMUP = 1
CASE_NAMES = [
    "config-load",
    "lint",
    "simulate",
    "action-compile",
    "skill-pipeline",
    "animation-evaluate",
    "particle-resolve",
    "data-codec",
    "data-cache",
    "craft-quote",
    "craft-filter",
]
EXPECTED_CHECKS: dict[str, object] = {
    "config.filesScanned": 4,
    "config.issues": 0,
    "config.presetsDeclared": 2,
    "lint.files": 7,
    "lint.skills": 3,
    "lint.animations": 2,
    "lint.presets": 7,
    "lint.errors": 0,
    "lint.warnings": 0,
    "simulate.success": True,
    "simulate.hits": 1,
    "simulate.damage": 6.0,
    "simulate.energyCost": 30.0,
    "simulate.cooldownTicks": 60,
    "simulate.animationSamples": 13,
    "action.rootStages": 23,
    "action.totalStages": 27,
    "action.stageTypes": 23,
    "pipeline.success": True,
    "pipeline.damage": 6.0,
    "pipeline.hits": 1,
    "pipeline.energyCost": 30,
    "animation.midRadius": 1.8,
    "animation.endRadius": 2.4,
    "animation.finishedAtEnd": True,
    "particle.count": 32,
    "particle.radius": 2.0,
    "particle.shape": "RING",
    "particle.presetId": "octant:flame-ring",
    "dataCodec.keys": 8,
    "dataCodec.payloadBytes": 233,
    "dataCache.players": 64,
    "dataCache.warmFinds": 64,
    "dataCache.hitsOnly": True,
    "craft.recipes": 1000,
    "craft.visible": 1000,
    "craft.sampleFee": 12.5,
    "craftFilter.recipes": 1000,
    "craftFilter.visible": 1000,
}
# 防回归阈值（ns/op，中位数）：给慢 CI 留足余量，只拦数量级退化，不是性能 SLA。
# 参考本机中位数：config-load ~2.3ms、lint ~6.7ms、simulate ~8ms、action-compile ~20us、
# skill-pipeline ~75us、animation-evaluate ~0.17us、particle-resolve ~0.9us、
# data-codec ~9.6us、data-cache ~14ns、craft-quote ~1us、craft-filter ~15us。
MEDIAN_LIMITS_NS: dict[str, float] = {
    "config-load": 100_000_000.0,
    "lint": 250_000_000.0,
    "simulate": 250_000_000.0,
    "action-compile": 2_000_000.0,
    "skill-pipeline": 5_000_000.0,
    "animation-evaluate": 50_000.0,
    "particle-resolve": 50_000.0,
    "data-codec": 200_000.0,
    "data-cache": 5_000.0,
    "craft-quote": 100_000.0,
    "craft-filter": 5_000_000.0,
}
P95_FACTOR = 3.0
TOP_KEYS = {
    "schemaVersion", "tool", "version", "ok", "failures", "root",
    "settings", "environment", "results", "checks",
}
SETTINGS_KEYS = {"warmupRounds", "rounds", "targetSampleMs"}
RESULT_KEYS = {
    "name", "description", "unit", "iterations", "min", "median", "mean",
    "p95", "max", "stddev", "opsPerSecond", "checksum", "samples",
}
ENV_REQUIRED = {
    "osName", "osVersion", "osArch", "javaVersion", "javaVendor",
    "javaVmName", "availableProcessors", "maxMemoryBytes",
}
ENV_ALLOWED = ENV_REQUIRED | {"cpuModel"}


class Validator:
    def __init__(self) -> None:
        self.count = 0
        self.failures: list[str] = []

    def check(self, name: str, condition: bool, detail: object = "") -> bool:
        self.count += 1
        if not condition:
            suffix = f": {detail}" if detail != "" else ""
            self.failures.append(f"{name}{suffix}")
        return condition


def version_from_gradle_properties(root: pathlib.Path) -> str:
    match = re.search(r"^octantVersion=(.+)$", common.read_text(root / "gradle.properties"), re.MULTILINE)
    if not match:
        raise RuntimeError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


def locate_jar(root: pathlib.Path, version: str, override: str | None) -> pathlib.Path | None:
    name = f"octant-bench-{version}.jar"
    candidates: list[pathlib.Path] = []
    if override:
        candidates.append(pathlib.Path(override).expanduser())
    else:
        candidates.append(root / "octant-bench" / "build" / "libs" / name)
        candidates.append(root / "dist" / version / name)
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def run_jar(java: pathlib.Path, jar: pathlib.Path, args: list[str], timeout: int = 240) -> tuple[int, str, str]:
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


def is_number(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def is_finite_number(value: object) -> bool:
    return is_number(value) and math.isfinite(value)


def check_value_matches(actual: object, expected: object) -> bool:
    if isinstance(expected, bool):
        return isinstance(actual, bool) and actual is expected
    if isinstance(expected, str):
        return isinstance(actual, str) and actual == expected
    if isinstance(expected, int):
        return isinstance(actual, int) and not isinstance(actual, bool) and actual == expected
    if isinstance(expected, float):
        if not is_finite_number(actual):
            return False
        return abs(float(actual) - expected) <= max(1.0e-9, abs(expected) * 1.0e-9)
    return actual == expected


def validate_jar_archive(v: Validator, prefix: str, jar: pathlib.Path) -> None:
    try:
        with zipfile.ZipFile(jar) as archive:
            names = set(archive.namelist())
            manifest = archive.read("META-INF/MANIFEST.MF").decode("utf-8", "replace")
    except (OSError, zipfile.BadZipFile, KeyError) as error:
        v.check(f"{prefix}.archive", False, f"cannot read jar: {error}")
        return
    normalized = manifest.replace("\r\n", "\n")
    v.check(f"{prefix}.manifest",
            "Main-Class: cc.wecraft.octant.bench.OctantBench" in normalized, normalized.strip())
    v.check(f"{prefix}.no-bukkit", not any(name.startswith("org/bukkit/") for name in names))
    required_entries = [
        "cc/wecraft/octant/bench/OctantBench.class",
        "cc/wecraft/octant/bench/BenchHarness.class",
        "cc/wecraft/octant/bench/BenchCases.class",
        "cc/wecraft/octant/cli/OctantLint.class",
        "cc/wecraft/octant/cli/CliBenchSupport.class",
        "cc/wecraft/octant/internal/stat/StatCodecBenchSupport.class",
        "cc/wecraft/octant/internal/action/ActionCompilerSupport.class",
        "cc/wecraft/octant/internal/animation/SimpleAnimationService.class",
        "org/yaml/snakeyaml/Yaml.class",
    ]
    missing = [entry for entry in required_entries if entry not in names]
    v.check(f"{prefix}.classes", not missing, missing)


def validate_report(v: Validator, prefix: str, report: object, rounds: int, warmup: int) -> None:
    if not v.check(f"{prefix}.top.type", isinstance(report, dict), type(report).__name__):
        return
    assert isinstance(report, dict)
    v.check(f"{prefix}.top.keys", set(report.keys()) == TOP_KEYS,
            f"keys={sorted(report.keys())}")
    v.check(f"{prefix}.schemaVersion", report.get("schemaVersion") == 1, report.get("schemaVersion"))
    v.check(f"{prefix}.tool", report.get("tool") == "octant-bench", report.get("tool"))
    v.check(f"{prefix}.version", report.get("version") == EXPECTED_VERSION, report.get("version"))
    v.check(f"{prefix}.ok", report.get("ok") is True, report.get("ok"))
    v.check(f"{prefix}.failures", report.get("failures") == [], report.get("failures"))
    root = report.get("root")
    v.check(f"{prefix}.root", isinstance(root, str) and root.strip() != "", root)

    settings = report.get("settings")
    if v.check(f"{prefix}.settings.type", isinstance(settings, dict), type(settings).__name__):
        assert isinstance(settings, dict)
        v.check(f"{prefix}.settings.keys", set(settings.keys()) == SETTINGS_KEYS, sorted(settings.keys()))
        v.check(f"{prefix}.settings.warmupRounds", settings.get("warmupRounds") == warmup,
                settings.get("warmupRounds"))
        v.check(f"{prefix}.settings.rounds", settings.get("rounds") == rounds, settings.get("rounds"))
        target = settings.get("targetSampleMs")
        v.check(f"{prefix}.settings.targetSampleMs",
                is_finite_number(target) and abs(float(target) - 25.0) <= 1.0e-9, target)

    environment = report.get("environment")
    if v.check(f"{prefix}.environment.type", isinstance(environment, dict), type(environment).__name__):
        assert isinstance(environment, dict)
        env_keys = set(environment.keys())
        v.check(f"{prefix}.environment.keys",
                ENV_REQUIRED.issubset(env_keys) and env_keys.issubset(ENV_ALLOWED),
                sorted(env_keys))
        for key in ("osName", "osVersion", "osArch", "javaVersion", "javaVendor", "javaVmName"):
            value = environment.get(key)
            v.check(f"{prefix}.environment.{key}", isinstance(value, str) and value.strip() != "", value)
        cpus = environment.get("availableProcessors")
        v.check(f"{prefix}.environment.availableProcessors",
                isinstance(cpus, int) and not isinstance(cpus, bool) and cpus > 0, cpus)
        heap = environment.get("maxMemoryBytes")
        v.check(f"{prefix}.environment.maxMemoryBytes",
                isinstance(heap, int) and not isinstance(heap, bool) and heap > 0, heap)
        if "cpuModel" in environment:
            v.check(f"{prefix}.environment.cpuModel",
                    isinstance(environment["cpuModel"], str) and environment["cpuModel"].strip() != "",
                    environment.get("cpuModel"))

    results = report.get("results")
    if not v.check(f"{prefix}.results.type", isinstance(results, list), type(results).__name__):
        return
    assert isinstance(results, list)
    names = [row.get("name") if isinstance(row, dict) else None for row in results]
    v.check(f"{prefix}.results.order", names == CASE_NAMES, names)
    seen_results: set[str] = set()
    for index, row in enumerate(results):
        if not isinstance(row, dict):
            v.check(f"{prefix}.result[{index}].type", False, type(row).__name__)
            continue
        name = str(row.get("name", f"index-{index}"))
        tag = f"{prefix}.result.{name}"
        seen_results.add(name)
        v.check(f"{tag}.keys", set(row.keys()) == RESULT_KEYS, sorted(row.keys()))
        if row.get("name") not in MEDIAN_LIMITS_NS:
            v.check(f"{tag}.known", False, row.get("name"))
            continue
        v.check(f"{tag}.description", isinstance(row.get("description"), str) and row["description"].strip() != "",
                row.get("description"))
        v.check(f"{tag}.unit", row.get("unit") == "ns/op", row.get("unit"))
        iterations = row.get("iterations")
        v.check(f"{tag}.iterations",
                isinstance(iterations, int) and not isinstance(iterations, bool)
                and 1 <= iterations <= 2_000_000, iterations)
        numeric_keys = ("min", "median", "mean", "p95", "max", "opsPerSecond")
        values: dict[str, float] = {}
        for key in numeric_keys:
            value = row.get(key)
            ok = is_finite_number(value) and float(value) > 0.0
            v.check(f"{tag}.{key}", ok, value)
            if ok:
                values[key] = float(value)
        stddev = row.get("stddev")
        v.check(f"{tag}.stddev", is_finite_number(stddev) and float(stddev) >= 0.0, stddev)
        if len(values) == len(numeric_keys):
            tolerance = 0.002
            ordered = (values["min"] <= values["median"] + tolerance
                       and values["median"] <= values["p95"] + tolerance
                       and values["p95"] <= values["max"] + tolerance)
            v.check(f"{tag}.order", ordered, {k: values[k] for k in ("min", "median", "p95", "max")})
            v.check(f"{tag}.mean", values["min"] - tolerance <= values["mean"] <= values["max"] + tolerance,
                    f"mean={values['mean']} min={values['min']} max={values['max']}")
            expected_ops = 1_000_000_000.0 / values["median"]
            v.check(f"{tag}.opsPerSecond",
                    abs(values["opsPerSecond"] - expected_ops) <= max(0.01, expected_ops * 1.0e-3),
                    f"ops={values['opsPerSecond']} expected={expected_ops}")
            limit = MEDIAN_LIMITS_NS[name]
            v.check(f"{tag}.threshold.median", values["median"] <= limit,
                    f"median={values['median']}ns limit={limit}ns")
            v.check(f"{tag}.threshold.p95", values["p95"] <= limit * P95_FACTOR,
                    f"p95={values['p95']}ns limit={limit * P95_FACTOR}ns")
        checksum = row.get("checksum")
        v.check(f"{tag}.checksum",
                isinstance(checksum, int) and not isinstance(checksum, bool), checksum)
        samples = row.get("samples")
        if v.check(f"{tag}.samples.type", isinstance(samples, list), type(samples).__name__):
            assert isinstance(samples, list)
            v.check(f"{tag}.samples.length", len(samples) == rounds, len(samples))
            bad_samples = [sample for sample in samples if not (is_finite_number(sample) and float(sample) > 0.0)]
            v.check(f"{tag}.samples.values", not bad_samples, bad_samples[:3])
            if samples and all(is_finite_number(sample) for sample in samples):
                limit = MEDIAN_LIMITS_NS[name]
                v.check(f"{tag}.threshold.samples",
                        max(float(sample) for sample in samples) <= limit * P95_FACTOR,
                        f"maxSample={max(float(sample) for sample in samples)}")
    v.check(f"{prefix}.results.complete", seen_results == set(CASE_NAMES), sorted(seen_results))

    checks = report.get("checks")
    if not v.check(f"{prefix}.checks.type", isinstance(checks, dict), type(checks).__name__):
        return
    assert isinstance(checks, dict)
    v.check(f"{prefix}.checks.keys", set(checks.keys()) == set(EXPECTED_CHECKS.keys()),
            sorted(set(checks.keys()) ^ set(EXPECTED_CHECKS.keys())))
    mismatches: list[str] = []
    for key, expected in EXPECTED_CHECKS.items():
        if key not in checks:
            mismatches.append(f"{key}=<missing>")
        elif not check_value_matches(checks[key], expected):
            mismatches.append(f"{key}: expected {expected!r}, got {checks[key]!r}")
    v.check(f"{prefix}.checks.values", not mismatches, mismatches)


def parse_json(v: Validator, name: str, text: str) -> dict | None:
    try:
        value = json.loads(text)
    except json.JSONDecodeError as error:
        v.check(name, False, f"invalid JSON: {error}")
        return None
    if not v.check(name, isinstance(value, dict), f"expected object, got {type(value).__name__}"):
        return None
    return value


def validate_mutations(v: Validator, base: dict) -> None:
    """负样本：证明校验器本身能拦住 schema / checks / 阈值 / 采样变异。"""
    def drop_result(report: dict) -> None:
        report["results"].pop()

    def bad_check(report: dict) -> None:
        report["checks"]["simulate.damage"] = 99.0

    def over_threshold(report: dict) -> None:
        row = report["results"][0]
        limit = MEDIAN_LIMITS_NS[row["name"]]
        for key in ("min", "median", "mean", "p95", "max"):
            row[key] = round(limit + 1_000.0, 3)
        row["opsPerSecond"] = round(1_000_000_000.0 / row["median"], 3)
        row["samples"] = [row["median"]] * len(row["samples"])

    def bad_samples(report: dict) -> None:
        report["results"][1]["samples"] = report["results"][1]["samples"][:-1]

    def missing_key(report: dict) -> None:
        del report["checks"]

    def swapped_order(report: dict) -> None:
        report["results"][0], report["results"][1] = report["results"][1], report["results"][0]

    mutations = [
        ("result-missing", drop_result, "results.order"),
        ("check-mismatch", bad_check, "checks.values"),
        ("threshold-median", over_threshold, "threshold.median"),
        ("samples-length", bad_samples, "samples.length"),
        ("top-key", missing_key, "top.keys"),
        ("result-order", swapped_order, "results.order"),
    ]
    for label, mutate, needle in mutations:
        report = copy.deepcopy(base)
        mutate(report)
        local = Validator()
        validate_report(local, label, report, EXPECTED_ROUNDS, EXPECTED_WARMUP)
        v.check(f"negative.{label}", bool(local.failures)
                and any(needle in failure for failure in local.failures), local.failures[:4])


def main() -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    version = version_from_gradle_properties(root)
    override = None
    if len(sys.argv) >= 3 and sys.argv[1] == "--jar":
        override = sys.argv[2]
    clean = root / "examples" / "lint" / "clean"

    if override:
        jars = [pathlib.Path(override).expanduser()]
    else:
        build_jar = root / "octant-bench" / "build" / "libs" / f"octant-bench-{version}.jar"
        dist_jar = root / "dist" / version / f"octant-bench-{version}.jar"
        missing = [str(path.relative_to(root)) for path in (build_jar, dist_jar) if not path.is_file()]
        if missing:
            return common.report(
                "bench",
                [f"missing {', '.join(missing)} (run gradlew build)"],
                "",
            )
        jars = [build_jar, dist_jar]
    _, java = common.find_jdk()
    if java is None:
        return common.report("bench", ["no JDK 21 found (set JAVA_HOME_21 or JAVA_HOME)"], "")

    gate = Validator()
    reports: dict[str, dict] = {}
    for index, jar in enumerate(jars):
        tag = "build" if index == 0 else ("dist" if index == 1 else f"jar{index}")
        label = str(jar.relative_to(root)) if jar.is_relative_to(root) else str(jar)
        validate_jar_archive(gate, f"jar.{tag}", jar)
        code, out, err = run_jar(java, jar, ["--root", str(clean), "--json",
                                             "--warmup", str(EXPECTED_WARMUP),
                                             "--rounds", str(EXPECTED_ROUNDS)])
        gate.check(f"run.{tag}.exit", code == 0,
                   f"code={code} stderr={err.strip()[:300]}")
        report = parse_json(gate, f"run.{tag}.json", out)
        if report is not None:
            reports[tag] = report
            validate_report(gate, f"report.{tag}", report, EXPECTED_ROUNDS, EXPECTED_WARMUP)
            if not override and tag == "build":
                validate_mutations(gate, report)

    if len(reports) == 2:
        left = reports["build"]
        right = reports["dist"]
        gate.check("cross.checks.equal", left.get("checks") == right.get("checks"),
                   [left.get("checks"), right.get("checks")])
        left_checksums = {row.get("name"): row.get("checksum")
                          for row in left.get("results", []) if isinstance(row, dict)}
        right_checksums = {row.get("name"): row.get("checksum")
                           for row in right.get("results", []) if isinstance(row, dict)}
        gate.check("cross.checksums.equal", left_checksums == right_checksums,
                   [left_checksums, right_checksums])

    primary = jars[0]
    code, out, err = run_jar(java, primary, ["--root", str(clean), "--text", "--warmup", "0", "--rounds", "1"])
    gate.check("text.exit", code == 0, f"code={code} stderr={err.strip()[:300]}")
    gate.check("text.status", "status: OK" in out and f"octant-bench {EXPECTED_VERSION}" in out,
               out[:200])
    gate.check("text.cases", all(f"[{name}]" in out for name in CASE_NAMES),
               [name for name in CASE_NAMES if f"[{name}]" not in out])
    gate.check("text.checks", "checks:" in out
               and all(f"\n  {key}=" in out for key in EXPECTED_CHECKS),
               [key for key in EXPECTED_CHECKS if f"\n  {key}=" not in out])
    gate.check("text.rows", out.count("    median=") == len(CASE_NAMES),
               out.count("    median="))

    code, out, err = run_jar(java, primary, ["--help"])
    gate.check("cli.help", code == 0 and "config-load" in out and "craft-filter" in out
               and "不代表真实服务端 MSPT" in out, f"code={code} out={out[:120]}")
    code, out, err = run_jar(java, primary, ["--version"])
    gate.check("cli.version", code == 0 and out == f"octant-bench {EXPECTED_VERSION}\n",
               f"code={code} out={out!r}")

    with tempfile.TemporaryDirectory(prefix="octant-bench-empty-") as temp:
        missing_root = pathlib.Path(temp) / "no-such-root"
        code, out, err = run_jar(java, primary, ["--root", str(missing_root), "--json"])
        gate.check("cli.missing-root", code == 2 and "根目录不存在" in err
                   and out == "", f"code={code} err={err.strip()[:200]}")
        incomplete = pathlib.Path(temp) / "incomplete"
        incomplete.mkdir()
        (incomplete / "octant.yml").write_text("schema-version: 1\n", encoding="utf-8")
        code, out, err = run_jar(java, primary, ["--root", str(incomplete), "--json"])
        gate.check("cli.incomplete-fixture", code == 2 and "基准夹具不完整" in err
                   and "modules/action.yml" in err, f"code={code} err={err.strip()[:200]}")

    bad_cases = [
        ("rounds-zero", ["--rounds", "0"], "--rounds"),
        ("warmup-negative", ["--warmup", "-1"], "--warmup"),
        ("unknown-option", ["--bogus"], "未知选项"),
        ("duplicate-root", ["--root", str(clean), "--root", str(clean)], "重复指定根目录"),
        ("bad-format", ["--format", "xml"], "--format"),
    ]
    for label, args, needle in bad_cases:
        code, out, err = run_jar(java, primary, args)
        gate.check(f"cli.bad.{label}", code == 2 and needle in err and out == "",
                   f"code={code} err={err.strip()[:200]}")

    wrapper = root / "tools" / "octant-bench.py"
    result = subprocess.run(
        [sys.executable, str(wrapper), "--version"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace",
        timeout=60, check=False,
    )
    gate.check("wrapper.version",
               result.returncode == 0 and result.stdout.strip() == f"octant-bench {EXPECTED_VERSION}",
               f"code={result.returncode} out={result.stdout.strip()} err={result.stderr.strip()}")
    result = subprocess.run(
        [sys.executable, str(wrapper), "--root", str(clean), "--json", "--warmup", "0", "--rounds", "1"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace",
        timeout=240, check=False,
    )
    wrapper_report = None
    if result.returncode == 0:
        try:
            wrapper_report = json.loads(result.stdout)
        except json.JSONDecodeError:
            wrapper_report = None
    gate.check("wrapper.json",
               result.returncode == 0 and isinstance(wrapper_report, dict)
               and wrapper_report.get("ok") is True
               and len(wrapper_report.get("results", [])) == len(CASE_NAMES)
               and wrapper_report.get("checks") == EXPECTED_CHECKS,
               f"code={result.returncode} out={result.stdout[:200]} err={result.stderr[:200]}")

    for jar in jars:
        print(f"verify-bench: jar={jar.relative_to(root) if jar.is_relative_to(root) else jar}")
    return common.report("bench", gate.failures, f"bench: OK ({gate.count} checks)")


if __name__ == "__main__":
    sys.exit(main())
