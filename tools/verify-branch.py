#!/usr/bin/env python3
"""动作分支与变量门禁：每份日志必须同时包含启动期 Script probe 与真实玩家执行
触发的 Script run probe，且逐项 token 全为真、启动模块完整。

检查内容：
  1. 启动探针 `Script probe: passed=true` 恰好一次、零次 passed=false，并校验
     condition/set-var 编译与诊断 token：branchCompile=ok/4/condition/1/1、
     branchInvalid=ACT015@pipeline[0].condition.condition、
     writeInvalid=ACT016@pipeline[0].set-var.name、
     branchShape=ACT007@pipeline[0].condition.then、stages=23；
  2. 玩家运行探针 `Script run probe: passed=true` 恰好一次、零次 passed=false，
     逐项 branch/assign/scope/isolated/branchFalse/nestedElse/requireAfterVar/
     precheck/types 全为 true，且 trace 体现真实阶段链（set-var combo=6、
     condition false: combo == 1、require ok: combo == 6）；
  3. 日志包含 `Octant ready: N module(s)` 与 `Script module enabled:`。

用法：
  python tools/verify-branch.py --logs a.log b.log --expected 2
  python tools/verify-branch.py --logs a.log,b.log,c.log,d.log --expected 4
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

BASE_TOKENS = (
    "capability=true",
    "variablesOk=true",
    "functionsOk=true",
    "arith=true",
    "logic=true",
    "compiled=true",
    "whitelist=SCRIPT_UNKNOWN_VARIABLE",
    "syntax=SCRIPT_SYNTAX",
    "type=SCRIPT_TYPE",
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

RUN_TOKENS = (
    "branch=true",
    "assign=true",
    "scope=true",
    "isolated=true",
    "branchFalse=true",
    "nestedElse=true",
    "requireAfterVar=true",
    "precheck=true",
    "types=true",
    "trace=",
    "set-var combo=6",
    "condition false: combo == 1",
    "require ok: combo == 6",
)


def check_log(path) -> list[str]:
    failures: list[str] = []
    if not path.is_file():
        return [f"missing log: {path}"]
    text = common.read_text(path)

    passed = common.literal_count(text, "Script probe: passed=true")
    failed = common.literal_count(text, "Script probe: passed=false")
    if passed != 1:
        failures.append(f"{path} : Script probe passed=true count={passed}")
    if failed != 0:
        failures.append(f"{path} : Script probe passed=false count={failed}")
    base_line = common.first_regex_line(text, r"Script probe: passed=true")
    if base_line is None:
        failures.append(f"{path} : Script probe passed=true line not found")
    else:
        for token in BASE_TOKENS:
            if token not in base_line:
                failures.append(f"{path} : missing base token {token}")

    run_passed = common.literal_count(text, "Script run probe: passed=true")
    run_failed = common.literal_count(text, "Script run probe: passed=false")
    if run_passed != 1:
        failures.append(f"{path} : Script run probe passed=true count={run_passed}")
    if run_failed != 0:
        failures.append(f"{path} : Script run probe passed=false count={run_failed}")
    run_line = common.first_regex_line(text, r"Script run probe: passed=true")
    if run_line is None:
        failures.append(f"{path} : Script run probe passed=true line not found")
    else:
        for token in RUN_TOKENS:
            if token not in run_line:
                failures.append(f"{path} : missing run token {token}")

    if common.regex_search(text, r"Octant ready: \d+ module\(s\)") is None:
        failures.append(f"{path} : missing Octant ready line")
    if "Script module enabled:" not in text:
        failures.append(f"{path} : missing Script module enabled line")
    return failures


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="动作分支与变量日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=2, help="期望日志份数（默认 2，Paper+Spigot）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")
    for raw in logs:
        failures.extend(check_log(common.resolve_input(raw)))
    return common.report("branch-probe", failures, f"branch-probe: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
