#!/usr/bin/env python3
"""tx journal sync/async 双模式 + tx-real 在线账本日志门禁（5 项）。"""

from __future__ import annotations

import pathlib
import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    paper = root / ".runtime-test" / "paper-1.21.11-c3"
    bot = root / ".runtime-test" / "bot"
    expected = (
        (paper / "journal-sync.out.log", r"journal-mode=sync", "server-sync"),
        (bot / "journal-sync-tx.log", r"passed=true.*journal-store=sync=true, async=true", "probe-sync"),
        (paper / "journal-async.out.log", r"journal-mode=async", "server-async"),
        (bot / "journal-async-tx.log", r"passed=true.*journal-store=sync=true, async=true", "probe-async"),
        (bot / "journal-real-tx.log", r"passed=true, open=true, journal=true, rollback=true, cleaned=true, pendingEmpty=true", "probe-real-async"),
    )

    for path, pattern, label in expected:
        if not path.is_file():
            print(f"MISSING {label} :: {path}")
            return 1
        line = common.first_regex_line(common.read_text(path), pattern)
        if line is None:
            print(f"FAIL {label} :: {path}")
            return 1
        print(f"OK {label} :: {line.strip()}")

    async_server = paper / "journal-async.out.log"
    warning = common.first_regex_line(common.read_text(async_server), r"journal writer|journal flush failed|journal task failed")
    if warning is not None:
        print(f"FAIL async-warning :: {warning.strip()}")
        return 1
    print("OK async-no-writer-warning")

    journal_dir = paper / "plugins" / "Octant" / "tx" / "journal"
    if journal_dir.is_dir():
        left = sorted(p for p in journal_dir.iterdir() if p.is_file())
        if left:
            print(f"FAIL journal-left :: {left[0].name}")
            return 1
    print("OK journal-dir-empty")
    print(f"tx-journal: OK ({len(expected)} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
