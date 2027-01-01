#!/usr/bin/env python3
"""C3 真实玩家炼制探针日志门禁（mineflayer 机器人 OctantBot 全链路）。"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

LOG_DEFAULT = ".runtime-test/bot/c3-probe9.log"

REQUIRED = (
    r"BOT_SPAWN=true username=OctantBot version=1\.21\.11",
    r"passed=true, player=OctantBot",
    r"missing=TRANSACTION_FAILED/true",
    r"success=true/exp=5",
    r"successState=COMPLETED",
    r"successStone=0,successDiamond=1",
    r"commitFailure=true",
    r"fee=TRANSACTION_FAILED/untouched=true",
    r"full=COMPLETED/inventory=0/dropped=1/ok=true",
    r"fatal=NONE",
)


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="C3 真实玩家炼制探针日志门禁")
    parser.add_argument("--log", default=LOG_DEFAULT, help="探针日志路径")
    args = parser.parse_args(argv)

    log = common.resolve_input(args.log)
    if not log.is_file():
        print(f"craft-real: log not found: {log}", file=sys.stderr)
        return 1

    text = common.read_text(log)
    failures: list[str] = []
    for pattern in REQUIRED:
        if not common.regex_search(text, pattern):
            failures.append(f"missing: {pattern}")
    if common.regex_search(text, r"passed=false"):
        failures.append("probe reported passed=false")

    return common.report("craft-real", failures, "craft-real: OK (1 log)")


if __name__ == "__main__":
    sys.exit(main())
