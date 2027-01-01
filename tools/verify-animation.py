#!/usr/bin/env python3
"""动画时间线与粒子预设门禁：每份日志必须同时包含启动期 Animation probe 与真实玩家
执行 `/probe animation` 触发的 Animation run probe，并且模块/限额日志为 16 模块口径。

检查内容：
  1. 启动探针 `Animation probe: passed=true` 恰好出现一次、零次 passed=false，
     且整行逐键匹配：cap/service/presets/shapes/demo/easing/evaluate/loop/
     conflict/stopped/limits/alias/override/enum/cleanup 为 true，active=0，
     四个负样本错误码为 PRESET_UNKNOWN / PRESET_PARAMETER_UNKNOWN /
     PRESET_PARAMETER_INVALID / PRESET_LIMIT；
  2. 玩家运行探针 `Animation run probe: passed=true` 恰好出现一次、零次 passed=false，
     且逐键匹配 play/frames=4/finished/finalValue=2.0/elapsed=3/inactive/rejected/
     action=ok/alias=ok/actionInvalid=STAGE_FAILED/timeline=ok/timelineLoop=STAGE_FAILED/
     active=0/cleaned=true；timeline=ok 证明真实玩家经 action.timeline 启动 3 tick 绑定
     （radius）并成功阻塞返回，timelineLoop 证明循环时间线被 STAGE_FAILED 拒绝；
  3. 日志包含 `Config loaded: 16/17`、`Octant ready: 16 module(s)`、
     `Animation module enabled: animations=2, failed=0, presets=6` 与默认
     `Animation limits: maxTracks=8, maxKeyframes=64, maxDurationTicks=1200,
     maxActive=64, maxParticles=256, conflict=replace, presets=6`；
  4. 逐键精确解析并拒绝缺失、重复、多余 token 或畸形分隔，避免子串假绿。

用法：
  python tools/verify-animation.py --logs a.log b.log --expected 2
  python tools/verify-animation.py --logs a.log,b.log,c.log,d.log --expected 4
"""

from __future__ import annotations

import argparse
import re
import sys

import verify_common as common

START_TOKENS = {
    "cap": "true",
    "service": "true",
    "presets": "true",
    "shapes": "true",
    "demo": "true",
    "easing": "true",
    "evaluate": "true",
    "loop": "true",
    "conflict": "true",
    "stopped": "true",
    "limits": "true",
    "alias": "true",
    "override": "true",
    "enum": "true",
    "unknown": "PRESET_UNKNOWN",
    "paramUnknown": "PRESET_PARAMETER_UNKNOWN",
    "paramInvalid": "PRESET_PARAMETER_INVALID",
    "presetLimit": "PRESET_LIMIT",
    "cleanup": "true",
    "active": "0",
}

RUN_TOKENS = {
    "play": "true",
    "frames": "4",
    "finished": "true",
    "finalValue": "2.0",
    "elapsed": "3",
    "inactive": "true",
    "rejected": "true",
    "action": "ok",
    "alias": "ok",
    "actionInvalid": "STAGE_FAILED",
    "timeline": "ok",
    "timelineLoop": "STAGE_FAILED",
    "active": "0",
    "cleaned": "true",
}

EXACT_LINES = (
    "Config loaded: 16/17 module(s) enabled in octant.yml",
    "Octant ready: 16 module(s)",
    "Animation module enabled: animations=2, failed=0, presets=6",
    "Animation limits: maxTracks=8, maxKeyframes=64, maxDurationTicks=1200, "
    "maxActive=64, maxParticles=256, conflict=replace, presets=6",
)


def check_line(path, text: str, label: str, prefix: str, expected: dict[str, str], failures: list[str]) -> None:
    marker = f"{prefix}passed=true"
    passed = common.literal_count(text, marker)
    failed = common.literal_count(text, f"{prefix}passed=false")
    total = common.literal_count(text, prefix)
    if total != 1:
        failures.append(f"{path} : {label} prefix count={total} (expected 1)")
    if passed != 1:
        failures.append(f"{path} : {label} passed=true count={passed}")
    if failed != 0:
        failures.append(f"{path} : {label} passed=false count={failed}")
    line = common.first_regex_line(text, re.escape(prefix) + r"passed=(?:true|false)")
    if line is None:
        failures.append(f"{path} : {label} probe line not found")
        return
    at = line.find(marker)
    if at < 0:
        failures.append(f"{path} : {label} malformed passed token")
        return
    rest = line[at + len(marker):].strip()
    if not rest.startswith(","):
        failures.append(f"{path} : {label} missing token separator after passed=true")
        return
    body = rest[1:].strip()
    actual: dict[str, str] = {}
    for part in body.split(", "):
        if "=" not in part:
            failures.append(f"{path} : {label} malformed token {part!r}")
            continue
        key, value = part.split("=", 1)
        if key in actual:
            failures.append(f"{path} : {label} duplicate token {key}")
        actual[key] = value
    for key, want in expected.items():
        if actual.get(key) != want:
            failures.append(f"{path} : {label} token {key}={actual.get(key)} (expected {want})")
    extra = sorted(set(actual) - set(expected))
    if extra:
        failures.append(f"{path} : {label} unexpected tokens {extra}")


def check_log(path) -> list[str]:
    failures: list[str] = []
    if not path.is_file():
        return [f"missing log: {path}"]
    text = common.read_text(path)

    check_line(path, text, "Animation probe", "Animation probe: ", START_TOKENS, failures)
    check_line(path, text, "Animation run probe", "Animation run probe: ", RUN_TOKENS, failures)

    for literal in EXACT_LINES:
        count = common.literal_count(text, literal)
        if count != 1:
            failures.append(f"{path} : expected literal once: {literal} (count={count})")
    return failures


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="动画时间线与粒子预设日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2，Paper+Spigot）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")
    for raw in logs:
        failures.extend(check_log(common.resolve_input(raw)))
    return common.report("animation-probe", failures, f"animation-probe: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
