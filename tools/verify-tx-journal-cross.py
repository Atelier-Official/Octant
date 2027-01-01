#!/usr/bin/env python3
"""Spigot 1.21.11 async + Paper/Spigot 26.3 sync 跨端 journal 门禁（6 项）。"""

from __future__ import annotations

import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    root = common.REPO_ROOT
    spigot = root / ".runtime-test" / "spigot-tx-1.21.11"
    paper263 = root / ".runtime-test" / "paper-tx-26.3"
    spigot263 = root / ".runtime-test" / "spigot-tx-26.3"
    bot = root / ".runtime-test" / "bot"
    expected = (
        (spigot / "spigot-tx-3.out.log", r"journal-mode=async", "spigot-server-async"),
        (bot / "journal-spigot121-tx.log", r"passed=true, open=true, journal=true, rollback=true, cleaned=true, pendingEmpty=true", "spigot-tx-real"),
        (paper263 / "paper-tx-26-3.out.log", r"journal-mode=sync", "paper263-server-sync"),
        (bot / "journal-paper263-rcon.log", r"passed=true.*journal-store=sync=true, async=true", "paper263-probe-tx"),
        (spigot263 / "spigot-tx-26-3b.out.log", r"journal-mode=sync", "spigot263-server-sync"),
        (bot / "journal-spigot263-rcon.log", r"passed=true.*journal-store=sync=true, async=true", "spigot263-probe-tx"),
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

    for server_log in (spigot / "spigot-tx-3.out.log", spigot263 / "spigot-tx-26-3b.out.log"):
        warning = common.first_regex_line(common.read_text(server_log), r"journal writer|journal flush failed|journal task failed")
        if warning is not None:
            print(f"FAIL journal-warning :: {warning.strip()}")
            return 1
    print("OK journal-no-writer-warning")

    for directory in (
        spigot / "plugins" / "Octant" / "tx" / "journal",
        paper263 / "plugins" / "Octant" / "tx" / "journal",
        spigot263 / "plugins" / "Octant" / "tx" / "journal",
    ):
        if directory.is_dir():
            left = sorted(p for p in directory.iterdir() if p.is_file())
            if left:
                print(f"FAIL journal-left :: {left[0]}")
                return 1
    print("OK journal-dirs-empty")
    print(f"tx-journal-cross: OK ({len(expected)} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
