#!/usr/bin/env python3
"""Octant 真实服务端性能与长稳门禁（版本从 gradle.properties 读取，默认读取 .runtime-test/perf-round18/ 四端实机结果）。
`--results <目录>` 可指向归档快照（如 `tools/perf-baseline`）；`--self-test`
对有效结果做变异负样本自检，不依赖服务端、网络、Node 或本机私有路径。
"""

from __future__ import annotations

import argparse
import copy
import hashlib
import json
import math
import pathlib
import re
import sys
from typing import Any

import verify_common as common

def _current_version() -> str:
    text = (common.REPO_ROOT / "gradle.properties").read_text(encoding="utf-8")
    match = re.search(r"^octantVersion=(.+)$", text, re.MULTILINE)
    if not match:
        raise SystemExit("octantVersion not found in gradle.properties")
    return match.group(1).strip()


EXPECTED_VERSION = _current_version()
ENDS = ("paper-1.21.11", "spigot-1.21.11", "paper-26.3", "spigot-26.3")
SPECS: dict[str, dict[str, str]] = {
    "paper-1.21.11": {"platform": "Paper", "mc": "1.21.11", "line": "1.21", "source": "paper",
                       "java": "21", "core": f"Octant-{EXPECTED_VERSION}-mc1.21.jar"},
    "spigot-1.21.11": {"platform": "Spigot", "mc": "1.21.11", "line": "1.21", "source": "nms",
                        "java": "21", "core": f"Octant-{EXPECTED_VERSION}-mc1.21.jar"},
    "paper-26.3": {"platform": "Paper", "mc": "26.3", "line": "26", "source": "paper",
                   "java": "25", "core": f"Octant-{EXPECTED_VERSION}-mc26.jar"},
    "spigot-26.3": {"platform": "Spigot", "mc": "26.3", "line": "26", "source": "nms",
                    "java": "25", "core": f"Octant-{EXPECTED_VERSION}-mc26.jar"},
}
RUNTIME_DIR = ".runtime-test/perf-round18"
HEX64 = re.compile(r"^[0-9a-f]{64}$")


def as_bool(value: Any) -> bool:
    return value is True or (isinstance(value, str) and value.strip().lower() == "true")


def as_float(value: Any) -> float | None:
    if isinstance(value, bool) or value is None:
        return None
    try:
        out = float(value)
    except (TypeError, ValueError):
        return None
    return out if math.isfinite(out) else None


def as_int(value: Any) -> int | None:
    number = as_float(value)
    if number is None or number != int(number):
        return None
    return int(number)


def get(mapping: Any, *keys: str) -> Any:
    current = mapping
    for key in keys:
        if not isinstance(current, dict) or key not in current:
            return None
        current = current[key]
    return current


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


class Gate:
    def __init__(self) -> None:
        self.count = 0
        self.failures: list[str] = []

    def check(self, name: str, condition: bool, detail: object = "") -> bool:
        self.count += 1
        if not condition:
            suffix = f" ({detail})" if detail != "" else ""
            self.failures.append(f"{name}{suffix}")
            return False
        return True

    def num(self, name: str, value: Any, low: float, high: float | None = None) -> float:
        number = as_float(value)
        ok = number is not None and number >= low and (high is None or number <= high)
        self.check(name, ok, value)
        return number if number is not None else float("nan")

    def int_eq(self, name: str, value: Any, expected: int) -> None:
        number = as_int(value)
        self.check(name, number == expected, value)

    def true(self, name: str, value: Any) -> None:
        self.check(name, as_bool(value), value)


def validate_one(server: str, data: dict[str, Any], gate: Gate, root: pathlib.Path,
                 check_dist: bool = True) -> None:
    spec = SPECS[server]
    prefix = server

    def name(key: str) -> str:
        return f"{prefix}: {key}"

    gate.check(name("top.schemaVersion"), data.get("schemaVersion") == 1, data.get("schemaVersion"))
    gate.check(name("top.tool"), data.get("tool") == "octant-perf-round", data.get("tool"))
    gate.check(name("top.done"), data.get("done") is True, data.get("done"))
    gate.check(name("top.server"), data.get("server") == server, data.get("server"))
    gate.check(name("top.platform"), data.get("platform") == spec["platform"], data.get("platform"))
    gate.check(name("top.mc"), data.get("mc") == spec["mc"], data.get("mc"))
    gate.check(name("top.line"), data.get("line") == spec["line"], data.get("line"))
    gate.check(name("top.errors"), isinstance(data.get("errors"), list) and not any(
        "Error" in str(item) or "Timeout" in str(item) for item in data.get("errors") or []), data.get("errors"))

    env = data.get("environment") or {}
    gate.check(name("environment.java"), isinstance(env.get("java"), str) and bool(env.get("java")), env.get("java"))
    gate.check(name("environment.javaVersion"),
               isinstance(env.get("javaVersion"), str) and spec["java"] in env.get("javaVersion", ""), env.get("javaVersion"))
    gate.num(name("environment.cores"), env.get("cores"), 2, 512)
    gate.num(name("environment.totalMemBytes"), env.get("totalMemBytes"), 4 * 1024**3)

    artifacts = data.get("artifacts") or {}
    for key in ("serverJarSha256", "coreJarSha256", "probeJarSha256"):
        value = artifacts.get(key)
        gate.check(name(f"artifacts.{key}"), isinstance(value, str) and bool(HEX64.match(value)), value)
    if spec["platform"] == "Spigot":
        value = artifacts.get("sparkJarSha256")
        gate.check(name("artifacts.sparkJarSha256"), isinstance(value, str) and bool(HEX64.match(value)), value)
    core_jar = root / "dist" / EXPECTED_VERSION / spec["core"]
    if check_dist and core_jar.is_file():
        gate.check(name("artifacts.coreJarSha256.matchDist"),
                   artifacts.get("coreJarSha256") == sha256_file(core_jar), core_jar.name)
    probe_jar = root / "dist" / EXPECTED_VERSION / "dev" / f"probe-alpha-{EXPECTED_VERSION}.jar"
    if check_dist and probe_jar.is_file():
        gate.check(name("artifacts.probeJarSha256.matchDist"),
                   artifacts.get("probeJarSha256") == sha256_file(probe_jar), probe_jar.name)

    # ---- startup
    startup = data.get("startup") or {}
    cold_wall = gate.num(name("startup.coldWallSec"), startup.get("coldWallSec"), 1.0, 120.0)
    cold_reported = gate.num(name("startup.coldReportedSec"), startup.get("coldReportedSec"), 0.1, 120.0)
    warm_wall = gate.num(name("startup.warmWallSec"), startup.get("warmWallSec"), 1.0, 60.0)
    warm_reported = gate.num(name("startup.warmReportedSec"), startup.get("warmReportedSec"), 0.05, 60.0)
    if not math.isnan(cold_wall) and not math.isnan(warm_wall):
        gate.check(name("startup.warmFasterThanCold"), warm_wall < cold_wall, f"{warm_wall} >= {cold_wall}")
    if not math.isnan(cold_wall) and not math.isnan(cold_reported):
        gate.check(name("startup.coldReportedWithinWall"), cold_reported <= cold_wall + 0.05, cold_reported)
    if not math.isnan(warm_wall) and not math.isnan(warm_reported):
        gate.check(name("startup.warmReportedWithinWall"), warm_reported <= warm_wall + 0.05, warm_reported)

    # ---- quick
    quick = data.get("quick") or {}
    gate.check(name("quick.passed"), as_bool(quick.get("passed")), quick.get("passed"))
    probe = quick.get("probe") or {}
    for key in ("passed", "textOk", "skillOk", "displayOk", "menuOk"):
        gate.true(name(f"quick.probe.{key}"), probe.get(key))
    gate.check(name("quick.probe.msptSource"), probe.get("msptSource") == spec["source"], probe.get("msptSource"))
    if spec["source"] == "paper":
        paper_mspt = gate.num(name("quick.probe.paperMspt"), probe.get("paperMspt"), 0.1, 45.0)
        p95 = gate.num(name("quick.probe.nmsTickP95Ms"), probe.get("nmsTickP95Ms"), 0.1, 25.0)
        gate.num(name("quick.probe.paperTps"), probe.get("paperTps"), 15.0, 22.0)
        gate.check(name("quick.probe.msptBudget"), not math.isnan(paper_mspt) and paper_mspt <= 45.0, paper_mspt)
        gate.check(name("quick.probe.msptP95Budget"), not math.isnan(p95) and p95 <= 25.0, p95)
    else:
        nms_mspt = gate.num(name("quick.probe.nmsMspt"), probe.get("nmsMspt"), 0.1, 45.0)
        p95 = gate.num(name("quick.probe.nmsTickP95Ms"), probe.get("nmsTickP95Ms"), 0.1, 25.0)
        gate.num(name("quick.probe.nmsTickSamples"), probe.get("nmsTickSamples"), 100)
        gate.check(name("quick.probe.msptBudget"), not math.isnan(nms_mspt) and nms_mspt <= 45.0, nms_mspt)
        gate.check(name("quick.probe.msptP95Budget"), not math.isnan(p95) and p95 <= 25.0, p95)
    gate.num(name("quick.probe.nmsMspt"), probe.get("nmsMspt"), 0.1, 45.0)
    gate.num(name("quick.probe.heapUsedMb"), probe.get("heapUsedMb"), 1.0,
             gate.num(name("quick.probe.heapMaxMb"), probe.get("heapMaxMb"), 512.0))
    gate.num(name("quick.probe.gcCount"), probe.get("gcCount"), 0)
    gate.num(name("quick.probe.gcTimeMs"), probe.get("gcTimeMs"), 0)

    env2 = quick.get("env") or {}
    platform_ok = env2.get("platform") == spec["platform"] or (
        spec["platform"] == "Spigot" and env2.get("platform") == "CraftBukkit")
    gate.check(name("quick.env.platform"), platform_ok, env2.get("platform"))
    gate.check(name("quick.env.serverVersion"), isinstance(env2.get("serverVersion"), str) and bool(env2.get("serverVersion")))
    env_java = env2.get("java")
    gate.check(name("quick.env.java"),
               isinstance(env_java, str) and (env_java == spec["java"] or env_java.startswith(spec["java"] + ".")),
               env_java)
    gate.num(name("quick.env.maxMemoryMb"), env2.get("maxMemoryMb"), 1024.0)

    # 文本解析：命中与未命中都要覆盖 >=200 字符模板；完整 render 单独记录，不作为阈值。
    text = quick.get("text") or {}
    gate.true(name("quick.text.hitOk"), text.get("hitOk"))
    gate.true(name("quick.text.missOk"), text.get("missOk"))
    gate.num(name("quick.text.hitIterations"), text.get("hitIterations"), 1000)
    gate.num(name("quick.text.missIterations"), text.get("missIterations"), 200)
    gate.num(name("quick.text.hitChars"), text.get("hitChars"), 200)
    gate.num(name("quick.text.missChars"), text.get("missChars"), 200)
    gate.num(name("quick.text.hitUs"), text.get("hitUs"), 0.001, 10.0)
    gate.num(name("quick.text.missUs"), text.get("missUs"), 0.001, 200.0)
    gate.num(name("quick.text.renderHitUs"), text.get("renderHitUs"), 0.001, 200.0)

    # 单玩家菜单打开/刷新耗时
    menu1 = quick.get("menu1") or {}
    gate.int_eq(name("quick.menu1.slots"), menu1.get("slots"), 54)
    gate.int_eq(name("quick.menu1.rows"), menu1.get("rows"), 6)
    for key in ("opened", "refreshed", "closed", "ok"):
        gate.true(name(f"quick.menu1.{key}"), menu1.get(key))
    gate.num(name("quick.menu1.openUs"), menu1.get("openUs"), 1.0, 50_000.0)
    gate.num(name("quick.menu1.refreshUs"), menu1.get("refreshUs"), 1.0, 50_000.0)

    # 23 阶段技能真实执行（含实体生成/伤害事件）
    skill = quick.get("skill") or {}
    gate.int_eq(name("quick.skill.stages"), skill.get("stages"), 23)
    runs = gate.num(name("quick.skill.runs"), skill.get("runs"), 100)
    gate.num(name("quick.skill.okRuns"), skill.get("okRuns"), runs)
    gate.num(name("quick.skill.failedRuns"), skill.get("failedRuns"), 0, 0)
    gate.num(name("quick.skill.scheduledRuns"), skill.get("scheduledRuns"), runs)
    gate.true(name("quick.skill.ok"), skill.get("ok"))
    gate.num(name("quick.skill.events"), skill.get("events"), runs + 5)
    gate.num(name("quick.skill.armorStands"), skill.get("armorStands"), runs)
    gate.num(name("quick.skill.arrows"), skill.get("arrows"), runs)
    trace_stages = gate.num(name("quick.skill.traceStages"), skill.get("traceStages"), 23)
    trace_types = gate.num(name("quick.skill.traceTypes"), skill.get("traceTypes"), 23)
    min_types = gate.num(name("quick.skill.minTraceTypes"), skill.get("minTraceTypes"), 23)
    gate.check(name("quick.skill.traceTypesExact"), trace_types == 23 and min_types == 23,
               f"{trace_types}/{min_types}")
    gate.check(name("quick.skill.traceStagesMinimum"), trace_stages >= 23, trace_stages)
    gate.num(name("quick.skill.avgUs"), skill.get("avgUs"), 0.001, 2000.0)
    gate.num(name("quick.skill.maxUs"), skill.get("maxUs"), 0.001, 20_000.0)

    # 展示层 50/秒原始 TextDisplay 生成/回收负载（不是完整伤害飘字业务）
    display = quick.get("display") or {}
    gate.num(name("quick.display.rate"), display.get("rate"), 50, 50)
    gate.num(name("quick.display.seconds"), display.get("seconds"), 5)
    gate.num(name("quick.display.spawned"), display.get("spawned"), 250, 250)
    gate.num(name("quick.display.failures"), display.get("failures"), 0, 0)
    gate.num(name("quick.display.activePeak"), display.get("activePeak"), 1, 100)
    gate.num(name("quick.display.activeEnd"), display.get("activeEnd"), 0, 0)
    gate.num(name("quick.display.handlesAlive"), display.get("handlesAlive"), 0, 0)
    gate.true(name("quick.display.expired"), display.get("expired"))
    gate.num(name("quick.display.worldTextDisplays"), display.get("worldTextDisplays"), 0, 0)
    gate.num(name("quick.display.tickSamples"), display.get("tickSamples"), 100)
    gate.num(name("quick.display.tickAvgMs"), display.get("tickAvgMs"), 40.0, 60.0)
    gate.num(name("quick.display.tickP95Ms"), display.get("tickP95Ms"), 40.0, 60.0)
    gate.num(name("quick.display.tickMaxMs"), display.get("tickMaxMs"), 40.0, 500.0)
    gate.num(name("quick.display.tps"), display.get("tps"), 19.0, 22.0)
    gate.num(name("quick.display.avgSpawnMs"), display.get("avgSpawnMs"), 0.0, 5.0)
    gate.num(name("quick.display.maxSpawnMs"), display.get("maxSpawnMs"), 0.001, 50.0)
    gate.true(name("quick.display.ok"), display.get("ok"))

    # ---- menu: 100 玩家同时持菜单 30 秒
    menu = data.get("menu") or {}
    gate.true(name("menu.passed"), menu.get("passed"))
    gate.num(name("menu.players"), menu.get("players"), 100, 100)
    gate.num(name("menu.opened"), menu.get("opened"), 100, 100)
    gate.num(name("menu.failed"), menu.get("failed"), 0, 0)
    gate.num(name("menu.sessions"), menu.get("sessions"), 100, 100)
    gate.int_eq(name("menu.slots"), menu.get("slots"), 54)
    gate.num(name("menu.holdSec"), menu.get("holdSec"), 30)
    gate.num(name("menu.openBatchMs"), menu.get("openBatchMs"), 0.1, 1000.0)
    gate.num(name("menu.closed"), menu.get("closed"), 100, 100)
    gate.num(name("menu.tickSamples"), menu.get("tickSamples"), 500)
    gate.num(name("menu.tickAvgMs"), menu.get("tickAvgMs"), 45.0, 55.0)
    gate.num(name("menu.tickP95Ms"), menu.get("tickP95Ms"), 45.0, 60.0)
    gate.num(name("menu.tickMaxMs"), menu.get("tickMaxMs"), 40.0)
    gate.num(name("menu.tps"), menu.get("tps"), 19.0, 22.0)
    gate.true(name("menu.tickBudgetOk"), menu.get("tickBudgetOk"))
    gate.num(name("menu.heapUsedMb"), menu.get("heapUsedMb"), 1.0)
    gate.num(name("menu.entities"), menu.get("entities"), 100)
    gate.check(name("menu.msptSource"), menu.get("msptSource") == spec["source"], menu.get("msptSource"))
    if spec["source"] == "paper":
        gate.num(name("menu.paperMspt"), menu.get("paperMspt"), 0.1, 45.0)
        gate.num(name("menu.paperTps"), menu.get("paperTps"), 15.0, 22.0)
    else:
        gate.num(name("menu.nmsMspt"), menu.get("nmsMspt"), 0.1, 45.0)
        gate.num(name("menu.nmsTickSamples"), menu.get("nmsTickSamples"), 100)
        gate.num(name("menu.nmsTickP95Ms"), menu.get("nmsTickP95Ms"), 0.1, 25.0)
    gate.num(name("menu.nmsMspt"), menu.get("nmsMspt"), 0.1, 45.0)

    spark = menu.get("spark") or {}
    spark_tps = gate.num(name("menu.spark.tps1m"), spark.get("tps1m"), 18.5, 22.0)
    gate.check(name("menu.spark.tpsMatches"), not math.isnan(spark_tps), spark.get("tps"))
    for key in ("tps5s", "tps10s", "tps5m", "tps15m"):
        gate.num(name(f"menu.spark.{key}"), spark.get(key), 15.0, 22.0)
    if spec["platform"] == "Paper":
        gate.num(name("menu.spark.tickMedian1m"), spark.get("tickMedian1m"), 0.05, 20.0)
        gate.num(name("menu.spark.tickP95_1m"), spark.get("tickP95_1m"), 0.05, 50.0)
        gate.num(name("menu.spark.tickMax1m"), spark.get("tickMax1m"), 0.05)

    # ---- soak: >=30 分钟长稳
    soak = data.get("soak") or {}
    gate.true(name("soak.passed"), soak.get("passed"))
    requested = gate.num(name("soak.requestedSec"), soak.get("requestedSec"), 1800)
    elapsed = gate.num(name("soak.elapsedSec"), soak.get("elapsedSec"), 1800)
    gate.check(name("soak.elapsedCoversRequested"), not math.isnan(elapsed) and not math.isnan(requested)
               and elapsed >= requested - 1.0, f"{elapsed}/{requested}")
    casts = gate.num(name("soak.casts"), soak.get("casts"), 1800)
    gate.num(name("soak.castErrors"), soak.get("castErrors"), 0, 0)
    gate.num(name("soak.skillAvgUs"), soak.get("skillAvgUs"), 0.001, 2000.0)
    # 3600 次执行中的单次最大耗时含宿主调度/GC 瞬时尖峰（实测 14–29 ms）；
    # 平均值 <= 2000 µs 才对应 docs/12 §五的 <2 ms 基线，单次上限仅作严重卡顿护栏。
    gate.num(name("soak.skillMaxUs"), soak.get("skillMaxUs"), 0.001, 100_000.0)
    gate.num(name("soak.displaysSpawned"), soak.get("displaysSpawned"), 50_000)
    gate.num(name("soak.displayFailures"), soak.get("displayFailures"), 0, 0)
    gate.true(name("soak.displayClean"), soak.get("displayClean"))
    gate.num(name("soak.activeDisplaysEnd"), soak.get("activeDisplaysEnd"), 0, 0)
    gate.true(name("soak.entityClean"), soak.get("entityClean"))
    gate.num(name("soak.residualEntities"), soak.get("residualEntities"), 0, 0)
    gate.num(name("soak.cleanupStands"), soak.get("cleanupStands"), casts * 0.9)
    gate.num(name("soak.cleanupArrows"), soak.get("cleanupArrows"), casts * 0.9)
    gate.num(name("soak.tickSamples"), soak.get("tickSamples"), 30_000)
    gate.num(name("soak.tickAvgMs"), soak.get("tickAvgMs"), 45.0, 55.0)
    gate.num(name("soak.tickP95Ms"), soak.get("tickP95Ms"), 45.0, 60.0)
    gate.num(name("soak.tickMaxMs"), soak.get("tickMaxMs"), 40.0)
    gate.num(name("soak.tps"), soak.get("tps"), 19.0, 22.0)
    gate.check(name("soak.msptSource"), soak.get("msptSource") == spec["source"], soak.get("msptSource"))
    if spec["source"] == "paper":
        gate.num(name("soak.paperMspt"), soak.get("paperMspt"), 0.1, 45.0)
    else:
        gate.num(name("soak.nmsMspt"), soak.get("nmsMspt"), 0.1, 45.0)
        gate.num(name("soak.nmsTickSamples"), soak.get("nmsTickSamples"), 100)
        gate.num(name("soak.nmsTickP95Ms"), soak.get("nmsTickP95Ms"), 0.1, 25.0)
    gate.num(name("soak.nmsMspt"), soak.get("nmsMspt"), 0.1, 45.0)
    gate.num(name("soak.heapStartMb"), soak.get("heapStartMb"), 1.0)
    gate.num(name("soak.heapMinMb"), soak.get("heapMinMb"), 1.0)
    gate.num(name("soak.heapMaxMb"), soak.get("heapMaxMb"), 1.0, 1536.0)
    gate.num(name("soak.heapEndMb"), soak.get("heapEndMb"), 1.0, 1536.0)
    # 线性回归斜率在 GC 锯齿堆上会随采样相位漂移（实测 -1.6..7.1 MB/min，即使 heapEnd < heapStart），
    # 仅作宽范围趋势哨兵；真正防泄漏看 heapMax/heapEnd 上限、gcCount/gcTime 活动与 heapMin>0。
    gate.num(name("soak.heapSlopeMbPerMin"), soak.get("heapSlopeMbPerMin"), -15.0, 15.0)
    gate.num(name("soak.gcCount"), soak.get("gcCount"), 0)
    gate.num(name("soak.gcTimeMs"), soak.get("gcTimeMs"), 0)
    gate.num(name("soak.entitiesBefore"), soak.get("entitiesBefore"), 1)
    gate.num(name("soak.entitiesEnd"), soak.get("entitiesEnd"), 0)
    gate.num(name("soak.players"), soak.get("players"), 1)
    sample_count = gate.num(name("soak.sampleCount"), soak.get("sampleCount"), 25)
    samples = soak.get("samples")
    gate.check(name("soak.samplesSeries"),
               isinstance(samples, list) and not math.isnan(sample_count) and len(samples) == sample_count,
               len(samples) if isinstance(samples, list) else type(samples).__name__)
    gate.check(name("soak.firstError"), soak.get("firstError") == "none", soak.get("firstError"))
    soak_spark = soak.get("spark") or {}
    gate.num(name("soak.spark.tps1m"), soak_spark.get("tps1m"), 18.5, 22.0)
    if spec["platform"] == "Paper":
        gate.num(name("soak.spark.tickMedian1m"), soak_spark.get("tickMedian1m"), 0.05, 20.0)
        gate.num(name("soak.spark.tickP95_1m"), soak_spark.get("tickP95_1m"), 0.05, 50.0)


def load_results(paths: list[pathlib.Path]) -> tuple[dict[str, dict[str, Any]], list[str]]:
    found: dict[str, dict[str, Any]] = {}
    problems: list[str] = []
    files: list[pathlib.Path] = []
    for path in paths:
        if path.is_dir():
            files.extend(sorted(path.rglob("*.json")))
        elif path.is_file():
            files.append(path)
        else:
            problems.append(f"results path missing: {path}")
    for file in files:
        try:
            data = json.loads(file.read_text(encoding="utf-8"))
        except (OSError, ValueError) as error:
            problems.append(f"invalid json {file}: {error}")
            continue
        server = data.get("server") if isinstance(data, dict) else None
        if server not in SPECS:
            continue
        if server in found:
            problems.append(f"duplicate result for {server}: {file}")
            continue
        found[server] = data
    return found, problems


def validate_all(results: dict[str, dict[str, Any]], root: pathlib.Path,
                 check_dist: bool = True) -> Gate:
    gate = Gate()
    for server in ENDS:
        if server in results:
            validate_one(server, results[server], gate, root, check_dist=check_dist)
        else:
            gate.check(f"missing result for {server}", False)
    for line in ("1.21", "26"):
        members = [server for server in ENDS if SPECS[server]["line"] == line and server in results]
        cores = {get(results[server], "artifacts", "coreJarSha256") for server in members}
        gate.check(f"artifacts.coreJarSha256.crossEnd[{line}]", len(cores) == 1 and len(members) == 2, sorted(cores))
    probes = {get(results[server], "artifacts", "probeJarSha256") for server in ENDS if server in results}
    gate.check("artifacts.probeJarSha256.crossEnd", len(probes) == 1 and len(
        [server for server in ENDS if server in results]) == 4, sorted(str(value) for value in probes))
    return gate


def self_test(results: dict[str, dict[str, Any]], root: pathlib.Path) -> int:
    gate = validate_all(results, root, check_dist=False)
    ok = gate.count > 0 and not gate.failures
    print(f"perf: self-test baseline {'OK' if ok else 'FAILED'} ({gate.count} checks)")
    if not ok:
        for failure in gate.failures[:10]:
            print(f"perf: baseline failure: {failure}", file=sys.stderr)
        return 1
    cases: list[tuple[str, str, Any]] = []

    def mutate(server: str, key: str, fn) -> None:
        cases.append((server, key, fn))

    against = results["paper-1.21.11"]
    mutate("paper-1.21.11", "top.server", lambda d: d.update(server="spigot-26.3"))
    mutate("paper-1.21.11", "top.done", lambda d: d.update(done=False))
    mutate("paper-1.21.11", "startup.warmFasterThanCold",
           lambda d: d["startup"].update(warmWallSec=d["startup"]["coldWallSec"] + 1.0))
    mutate("paper-1.21.11", "artifacts.coreJarSha256.crossEnd",
           lambda d: d["artifacts"].update(coreJarSha256="0" * 64))
    mutate("paper-1.21.11", "artifacts.probeJarSha256.crossEnd",
           lambda d: d["artifacts"].update(probeJarSha256="1" * 64))
    mutate("paper-1.21.11", "quick.probe.passed",
           lambda d: d["quick"]["probe"].update(passed="false"))
    mutate("paper-1.21.11", "quick.text.hitUs",
           lambda d: d["quick"]["text"].update(hitUs="11.0"))
    mutate("paper-1.21.11", "quick.text.missUs",
           lambda d: d["quick"]["text"].update(missUs="250.0"))
    mutate("paper-1.21.11", "quick.skill.failedRuns",
           lambda d: d["quick"]["skill"].update(failedRuns="1"))
    mutate("paper-1.21.11", "quick.skill.avgUs",
           lambda d: d["quick"]["skill"].update(avgUs="2500.0"))
    mutate("paper-1.21.11", "quick.skill.traceTypesExact",
           lambda d: d["quick"]["skill"].update(minTraceTypes="22"))
    mutate("paper-1.21.11", "quick.display.failures",
           lambda d: d["quick"]["display"].update(failures="1"))
    mutate("paper-1.21.11", "quick.display.tickP95Ms",
           lambda d: d["quick"]["display"].update(tickP95Ms="70.0"))
    mutate("paper-1.21.11", "menu.sessions",
           lambda d: d["menu"].update(sessions="99"))
    mutate("paper-1.21.11", "menu.passed",
           lambda d: d["menu"].update(passed="false"))
    mutate("paper-1.21.11", "menu.tickBudgetOk",
           lambda d: d["menu"].update(tickBudgetOk="false"))
    mutate("paper-1.21.11", "menu.paperMspt",
           lambda d: d["menu"].update(paperMspt="46.0"))
    mutate("paper-1.21.11", "menu.spark.tps1m",
           lambda d: d["menu"]["spark"].update(tps1m=None))
    mutate("paper-1.21.11", "menu.spark.tickMedian1m",
           lambda d: d["menu"]["spark"].update(tickMedian1m=None))
    mutate("paper-1.21.11", "soak.passed",
           lambda d: d["soak"].update(passed=False))
    mutate("paper-1.21.11", "soak.elapsedCoversRequested",
           lambda d: d["soak"].update(elapsedSec="1700.0"))
    mutate("paper-1.21.11", "soak.castErrors",
           lambda d: d["soak"].update(castErrors="1"))
    mutate("paper-1.21.11", "soak.residualEntities",
           lambda d: d["soak"].update(residualEntities="1"))
    mutate("paper-1.21.11", "soak.heapSlopeMbPerMin",
           lambda d: d["soak"].update(heapSlopeMbPerMin="16.0"))
    mutate("paper-1.21.11", "soak.heapMaxMb",
           lambda d: d["soak"].update(heapMaxMb="1600.0"))
    mutate("paper-1.21.11", "soak.skillMaxUs",
           lambda d: d["soak"].update(skillMaxUs="100001.0"))
    mutate("paper-1.21.11", "soak.sampleCount",
           lambda d: d["soak"].update(sampleCount="24"))
    mutate("paper-1.21.11", "soak.displayClean",
           lambda d: d["soak"].update(displayClean=False))
    mutate("paper-1.21.11", "soak.entityClean",
           lambda d: d["soak"].update(entityClean=False))
    mutate("paper-1.21.11", "soak.firstError",
           lambda d: d["soak"].update(firstError="STAGE_FAILED:x"))
    mutate("spigot-26.3", "quick.probe.msptSource",
           lambda d: d["quick"]["probe"].update(msptSource="paper"))
    mutate("spigot-26.3", "soak.heapSlopeMbPerMin",
           lambda d: d["soak"].update(heapSlopeMbPerMin="-16.0"))

    negatives = 0
    failures: list[str] = []
    for index, (server, expected_key, fn) in enumerate(cases):
        mutated = copy.deepcopy(results)
        fn(mutated[server])
        bad = validate_all(mutated, root, check_dist=False)
        negatives += 1
        if not bad.failures:
            failures.append(f"negative #{index} ({server}/{expected_key}) was not rejected")
        elif not any(expected_key in failure for failure in bad.failures):
            failures.append(f"negative #{index} ({server}/{expected_key}) rejected without expected key: "
                            f"{bad.failures[:3]}")
    missing = copy.deepcopy(results)
    del missing["spigot-1.21.11"]
    bad = validate_all(missing, root, check_dist=False)
    negatives += 1
    if not any("missing result for spigot-1.21.11" in failure for failure in bad.failures):
        failures.append("negative missing-end was not rejected")
    if failures:
        for failure in failures:
            print(f"perf: self-test failure: {failure}", file=sys.stderr)
        return 1
    print(f"perf: self-test OK ({negatives} negative cases rejected)")
    return 0


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant 真实服务端性能与长稳门禁")
    parser.add_argument("--results", action="append", default=None,
                        help="结果 JSON 文件或目录（可多次传入；默认读取 .runtime-test/perf-round18）")
    parser.add_argument("--baseline", action="store_true",
                        help="读取仓库内 tools/perf-baseline 归档结果")
    parser.add_argument("--self-test", action="store_true", help="对有效结果做变异负样本自检")
    args = parser.parse_args(argv)
    root = common.REPO_ROOT
    if args.results:
        paths = [common.resolve_input(value) for value in args.results]
    elif args.baseline:
        paths = [root / "tools" / "perf-baseline"]
    else:
        paths = [common.resolve_input(f"{RUNTIME_DIR}/{server}.json") for server in ENDS]
    results, problems = load_results(paths)
    failures = list(problems)
    check_dist = not args.baseline
    gate = validate_all(results, root, check_dist=check_dist)
    failures.extend(gate.failures)
    total = gate.count + len(problems)
    if failures:
        for failure in failures:
            print(f"perf: {failure}", file=sys.stderr)
        print(f"perf: FAILED ({len(failures)} failures / {total} checks)", file=sys.stderr)
        return 1
    print(f"perf: OK ({gate.count} checks, 4 ends)")
    if args.self_test:
        return self_test(results, root)
    return 0


if __name__ == "__main__":
    sys.exit(main())
