#!/usr/bin/env python3
"""O6 在线属性探针日志门禁。

每份日志必须恰好包含一条命令路径属性探针，满足：
  passed=true, capability=true, applyAllowed=true, offline=PLAYER_OFFLINE,
  applyOffline=PLAYER_OFFLINE
  online applied/replaced/foreign/removed 均为 true 且 ok=true
  数值增量：applied=base+1, replaced=base+2, foreign=base+3, removed=base
并恰好一条 Attribute reread clean=true 与一条下游探针通过行。
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

ONLINE_PATTERN = (
    r"online=base=([0-9.]+), applied=(true|false)@([0-9.]+), replaced=(true|false)@([0-9.]+), "
    r"foreign=(true|false)/(true|false)@([0-9.]+), removed=(true|false)@([0-9.]+), ok=(true|false)"
)


def check_log(path, failures: list[str]) -> None:
    text = common.read_text(path)
    passed = common.literal_lines(text, "Attribute probe (command): Attribute probe: passed=true")
    failed = common.literal_lines(text, "Attribute probe (command): Attribute probe: passed=false")
    reread = common.literal_lines(text, "Attribute reread: clean=true")
    downstream = common.literal_lines(text, "probe-downstream passed=true")

    if len(passed) != 1:
        failures.append(f"{path} : command passed=true count={len(passed)}")
    if len(failed) != 0:
        failures.append(f"{path} : command passed=false count={len(failed)}")
    if len(reread) != 1:
        failures.append(f"{path} : Attribute reread clean=true count={len(reread)}")
    if len(downstream) != 1:
        failures.append(f"{path} : probe-downstream passed=true count={len(downstream)}")
    else:
        downstream_line = downstream[0]
        if "caps=core=true" not in downstream_line:
            failures.append(f"{path} : probe-downstream core capability is missing")
        if "attribute_apply=true" not in downstream_line:
            failures.append(f"{path} : probe-downstream does not report attribute_apply=true")
        if "attrApply=true" not in downstream_line:
            failures.append(f"{path} : probe-downstream does not report attrApply=true")
    if len(passed) != 1:
        return

    line = passed[0]
    if "capability=true" not in line:
        failures.append(f"{path} : capability is not true")
    if "applyAllowed=true" not in line:
        failures.append(f"{path} : applyAllowed is not true")
    if "offline=PLAYER_OFFLINE" not in line:
        failures.append(f"{path} : offline reason is not PLAYER_OFFLINE")
    if "applyOffline=PLAYER_OFFLINE" not in line:
        failures.append(f"{path} : offline apply reason is not PLAYER_OFFLINE")

    match = common.regex_search(line, ONLINE_PATTERN)
    if not match:
        failures.append(f"{path} : malformed online attribute probe line")
        return

    base = float(match.group(1))
    applied = match.group(2).lower() == "true"
    applied_value = float(match.group(3))
    replaced = match.group(4).lower() == "true"
    replaced_value = float(match.group(5))
    foreign_seen = match.group(6).lower() == "true"
    foreign_cleaned = match.group(7).lower() == "true"
    foreign_value = float(match.group(8))
    removed = match.group(9).lower() == "true"
    removed_value = float(match.group(10))
    ok = match.group(11).lower() == "true"

    if not applied:
        failures.append(f"{path} : applied flag is false")
    if not replaced:
        failures.append(f"{path} : replaced flag is false")
    if not foreign_seen:
        failures.append(f"{path} : third-party modifier was not visible")
    if not foreign_cleaned:
        failures.append(f"{path} : third-party modifier was not cleaned")
    if not removed:
        failures.append(f"{path} : removed flag is false")
    if not ok:
        failures.append(f"{path} : online ok flag is false")
    if abs(applied_value - (base + 1.0)) > 0.0001:
        failures.append(f"{path} : applied value {applied_value} != base+1 ({base + 1.0})")
    if abs(replaced_value - (base + 2.0)) > 0.0001:
        failures.append(f"{path} : replaced value {replaced_value} != base+2 ({base + 2.0})")
    if abs(foreign_value - (base + 3.0)) > 0.0001:
        failures.append(f"{path} : foreign value {foreign_value} != base+3 ({base + 3.0})")
    if abs(removed_value - base) > 0.0001:
        failures.append(f"{path} : removed value {removed_value} != base {base}")


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="O6 在线属性闭环日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")

    for raw in logs:
        path = common.resolve_input(raw)
        if not path.is_file():
            failures.append(f"missing log: {path}")
            continue
        check_log(path, failures)

    return common.report("attribute-online", failures, f"attribute-online: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
