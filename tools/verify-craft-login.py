#!/usr/bin/env python3
"""C3 离线登录恢复三份日志门禁：seed 快照、服务端重启日志恢复、玩家上线后校验。"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

SEED_DEFAULT = ".runtime-test/bot/c3-login-seed.log"
SERVER_DEFAULT = ".runtime-test/paper-1.21.11-c3/c3k.out.log"
CHECK_DEFAULT = ".runtime-test/bot/c3-login-check.log"


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="C3 离线登录恢复日志门禁")
    parser.add_argument("--seed-log", default=SEED_DEFAULT, help="离线种子日志")
    parser.add_argument("--server-log", default=SERVER_DEFAULT, help="服务端重启日志")
    parser.add_argument("--check-log", default=CHECK_DEFAULT, help="上线后校验日志")
    args = parser.parse_args(argv)

    paths = {
        "seed": common.resolve_input(args.seed_log),
        "server": common.resolve_input(args.server_log),
        "check": common.resolve_input(args.check_log),
    }
    for path in paths.values():
        if not path.is_file():
            print(f"craft-login: log not found: {path}", file=sys.stderr)
            return 1

    seed = common.read_text(paths["seed"])
    server = common.read_text(paths["server"])
    check = common.read_text(paths["check"])
    failures: list[str] = []

    if not common.regex_search(seed, r"seeded=true, quote=[0-9a-f-]+, player=780467eb-0be7-3703-8870-725dcb1014ee"):
        failures.append("seed log missing bot UUID snapshot")
    if not common.regex_search(server, r"journal=recovered=0, orphaned=0, failed=0, pending=1"):
        failures.append("server restart missing pending=1")
    if not common.regex_search(server, r"Craft journal recovered 1 snapshot\(s\) on join for OctantBot"):
        failures.append("server join recovery line missing")
    if not common.regex_search(
        check, r"passed=true, snapshotDeleted=true, inventory=true/stone=3, experience=true/total=10, cleaned=true"
    ):
        failures.append("check log missing restored inventory/experience")

    return common.report("craft-login", failures, "craft-login: OK (3 logs)")


if __name__ == "__main__":
    sys.exit(main())
