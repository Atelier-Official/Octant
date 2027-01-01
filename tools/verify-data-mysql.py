#!/usr/bin/env python3
"""MySQL 正式运行日志门禁：存储就绪、驱动加载、持久化探针与 data 模块启用。"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

LOG_DEFAULT = ".runtime-test/matrix/mysql-data-final.log"


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="MySQL 运行日志门禁")
    parser.add_argument("--log", default=LOG_DEFAULT, help="服务端日志路径")
    args = parser.parse_args(argv)

    log = common.resolve_input(args.log)
    if not log.is_file():
        print(f"data-mysql: log not found: {log}", file=sys.stderr)
        return 1

    text = common.read_text(log)
    failures: list[str] = []
    if not common.regex_search(text, r"Data storage ready: mysql 127\.0\.0\.1:3307/octant_test \(pool=4, prefix=octant_\)"):
        failures.append("missing MySQL storage readiness line")
    if not (
        common.regex_search(text, r"Library joined: com\.mysql:mysql-connector-j:9\.1\.0")
        or common.regex_search(text, r"Loaded library .*mysql-connector-j-9\.1\.0\.jar")
    ):
        failures.append("missing MySQL driver load line")
    if not common.regex_search(text, r"Data probe: previous=one, found=one, list=2, deleted=true, afterDelete=<missing>"):
        failures.append("missing persisted MySQL data probe result")
    if not common.regex_search(text, r"Data module enabled: mysql 127\.0\.0\.1:3307/octant_test"):
        failures.append("missing MySQL data module enabled line")

    return common.report("data-mysql", failures, "data-mysql: OK (1 log)")


if __name__ == "__main__":
    sys.exit(main())
