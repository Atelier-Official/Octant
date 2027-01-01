#!/usr/bin/env python3
"""O12 硬门禁日志检查（26.2/26.3 compat 服务端）。

每份日志必须恰好出现一条服务端加载期属性探针行，报告
applyAllowed=false 与 applyOffline=ATTRIBUTE_APPLY_DISABLED，同时核心能力仍在；
同日志的下游探针行必须报告 attribute_apply=false / attrApply=false。
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="O12 属性写入硬门禁日志检查")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=1, help="期望日志份数（默认 1）")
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

        text = common.read_text(path)
        probe_lines = common.literal_lines(text, "Attribute probe: passed=")
        if len(probe_lines) != 1:
            failures.append(f"{path} : attribute probe count={len(probe_lines)}")
            continue

        probe = probe_lines[0]
        if "passed=true" not in probe:
            failures.append(f"{path} : attribute probe is not passed=true")
        if "applyAllowed=false" not in probe:
            failures.append(f"{path} : applyAllowed is not false")
        if "offline=PLAYER_OFFLINE" not in probe:
            failures.append(f"{path} : offline reason is not PLAYER_OFFLINE")
        if "applyOffline=ATTRIBUTE_APPLY_DISABLED" not in probe:
            failures.append(f"{path} : applyOffline is not ATTRIBUTE_APPLY_DISABLED")
        if "online=none" not in probe:
            failures.append(f"{path} : offline server unexpectedly had an online attribute probe")
        if "capability=true" not in probe:
            failures.append(f"{path} : core ATTRIBUTE capability is missing")

        downstream_lines = common.literal_lines(text, "probe-downstream passed=true")
        if len(downstream_lines) != 1:
            failures.append(f"{path} : probe-downstream passed=true count={len(downstream_lines)}")
        else:
            downstream = downstream_lines[0]
            if "caps=core=true" not in downstream:
                failures.append(f"{path} : probe-downstream core capability is missing")
            if "attribute_apply=false" not in downstream:
                failures.append(f"{path} : probe-downstream does not report attribute_apply=false")
            if "attrApply=false" not in downstream:
                failures.append(f"{path} : probe-downstream does not report attrApply=false")

    return common.report("attribute-apply-gate", failures, f"attribute-apply-gate: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
