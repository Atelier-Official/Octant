#!/usr/bin/env python3
"""服主工具门禁：每份日志必须恰好出现一次 `Ops probe: passed=true`，
且同一行逐项 token 全为真，同时确认服务端确实完成模块启动。

逐项 token：
  doctor=PASS（9 项检查全 PASS，无 WARN/FAIL）、flush=true、dump=true、
  dumpRedacted=true、permDenied=true、tab=true、reloadBoundary=true、reloadAll=true、
  checks>=9；日志中还必须出现 `Octant ready: N module(s)`。

用法：
  python tools/verify-ops.py --logs a.log b.log --expected 2
  python tools/verify-ops.py --logs a.log,b.log,c.log,d.log --expected 4
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

TOKENS = (
    "doctor=PASS",
    "flush=true",
    "dump=true",
    "dumpRedacted=true",
    "permDenied=true",
    "tab=true",
    "reloadBoundary=true",
    "reloadAll=true",
)
MIN_CHECKS = 9


def check_log(path) -> list[str]:
    failures: list[str] = []
    if not path.is_file():
        return [f"missing log: {path}"]
    text = common.read_text(path)
    passed = common.literal_count(text, "Ops probe: passed=true")
    failed = common.literal_count(text, "Ops probe: passed=false")
    if passed != 1:
        failures.append(f"{path} : passed=true count={passed}")
    if failed != 0:
        failures.append(f"{path} : passed=false count={failed}")
    line = common.first_regex_line(text, r"Ops probe: passed=true")
    if line is None:
        failures.append(f"{path} : Ops probe passed=true line not found")
    else:
        for token in TOKENS:
            if token not in line:
                failures.append(f"{path} : missing token {token}")
        match = common.regex_search(line, r"checks=(\d+)")
        if match is None:
            failures.append(f"{path} : missing checks=<n>")
        elif int(match.group(1)) < MIN_CHECKS:
            failures.append(f"{path} : checks={match.group(1)} < {MIN_CHECKS}")
    if common.regex_search(text, r"Octant ready: \d+ module\(s\)") is None:
        failures.append(f"{path} : missing Octant ready line")
    return failures


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="服主工具日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2，Paper+Spigot）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")
    for raw in logs:
        failures.extend(check_log(common.resolve_input(raw)))
    return common.report("ops-probe", failures, f"ops-probe: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
