#!/usr/bin/env python3
"""tx commit 行级释放台账日志门禁：四端（Spigot/Paper × 1.21.11/26.3）各一份日志。"""

from __future__ import annotations

import sys

import verify_common as common

LOGS = (
    "a20-tx-spigot-1.21.11.log",
    "a20-tx-paper-1.21.11.log",
    "a20-tx-spigot-26.3.log",
    "a20-tx-paper-26.3.log",
)


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    matrix = common.REPO_ROOT / ".runtime-test" / "matrix"

    ok = 0
    for name in LOGS:
        path = matrix / name
        if not path.is_file():
            print(f"MISSING {name}")
            return 1
        line = common.first_regex_line(common.read_text(path), r"passed=true, capability=true.*retry=true")
        if line is None:
            print(f"FAIL {name}")
            return 1
        print(f"OK {name} :: {line.strip()}")
        ok += 1

    if ok != len(LOGS):
        print(f"tx-release-retry: FAIL ({ok}/{len(LOGS)} logs)")
        return 1
    print(f"tx-release-retry: OK ({ok} logs)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
