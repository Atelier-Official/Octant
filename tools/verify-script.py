#!/usr/bin/env python3
"""script 条件表达式门禁：每份日志必须恰好出现一次 `Script probe: passed=true`，
且同一行逐项 token 全为真，同时确认服务端确实完成模块启动。

逐项 token：
  capability=true、variablesOk=true、functionsOk=true、arith=true、logic=true、
  string=true、funcEval=true、compiled=true、
  whitelist=SCRIPT_UNKNOWN_VARIABLE、syntax=SCRIPT_SYNTAX、type=SCRIPT_TYPE、
  missing=SCRIPT_MISSING_VARIABLE、stepLimit=SCRIPT_STEP_LIMIT、
  lengthLimit=SCRIPT_LENGTH_LIMIT、depthLimit=SCRIPT_DEPTH_LIMIT、
  requireCompile=ok/2/require、
  requireInvalid=ACT015@pipeline[0].require.condition、
  branchCompile=ok/4/condition/1/1、
  branchInvalid=ACT015@pipeline[0].condition.condition、
  writeInvalid=ACT016@pipeline[0].set-var.name、
  branchShape=ACT007@pipeline[0].condition.then、stages=23；
  同时核对 variables=17 与 functions=8（默认 modules/script.yml），
  日志中还必须出现 `Octant ready: N module(s)` 与 `Script module enabled:`。

用法：
  python tools/verify-script.py --logs a.log b.log --expected 2
  python tools/verify-script.py --logs a.log,b.log,c.log,d.log --expected 4
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

TOKENS = (
    "capability=true",
    "variablesOk=true",
    "functionsOk=true",
    "arith=true",
    "logic=true",
    "string=true",
    "funcEval=true",
    "compiled=true",
    "whitelist=SCRIPT_UNKNOWN_VARIABLE",
    "syntax=SCRIPT_SYNTAX",
    "type=SCRIPT_TYPE",
    "missing=SCRIPT_MISSING_VARIABLE",
    "stepLimit=SCRIPT_STEP_LIMIT",
    "lengthLimit=SCRIPT_LENGTH_LIMIT",
    "depthLimit=SCRIPT_DEPTH_LIMIT",
    "requireCompile=ok/2/require",
    "requireInvalid=ACT015@pipeline[0].require.condition",
    "branchCompile=ok/4/condition/1/1",
    "branchInvalid=ACT015@pipeline[0].condition.condition",
    "writeInvalid=ACT016@pipeline[0].set-var.name",
    "branchShape=ACT007@pipeline[0].condition.then",
    "stages=23",
    "variables=17",
    "functions=8",
)


def check_log(path) -> list[str]:
    failures: list[str] = []
    if not path.is_file():
        return [f"missing log: {path}"]
    text = common.read_text(path)
    passed = common.literal_count(text, "Script probe: passed=true")
    failed = common.literal_count(text, "Script probe: passed=false")
    if passed != 1:
        failures.append(f"{path} : passed=true count={passed}")
    if failed != 0:
        failures.append(f"{path} : passed=false count={failed}")
    line = common.first_regex_line(text, r"Script probe: passed=true")
    if line is None:
        failures.append(f"{path} : Script probe passed=true line not found")
    else:
        for token in TOKENS:
            if token not in line:
                failures.append(f"{path} : missing token {token}")
    if common.regex_search(text, r"Octant ready: \d+ module\(s\)") is None:
        failures.append(f"{path} : missing Octant ready line")
    if "Script module enabled:" not in text:
        failures.append(f"{path} : missing Script module enabled line")
    return failures


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="script 条件表达式日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2，Paper+Spigot）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")
    for raw in logs:
        failures.extend(check_log(common.resolve_input(raw)))
    return common.report("script-probe", failures, f"script-probe: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
