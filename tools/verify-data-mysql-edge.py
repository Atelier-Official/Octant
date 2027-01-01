#!/usr/bin/env python3
"""MySQL 边界场景日志门禁：create-database false/true 两条成功日志 + 库缺失快速失败日志。"""

from __future__ import annotations

import argparse
import sys

import verify_common as common

SUCCESS_LOGS = (
    ("mysql-edge-create-false.log", "create-database:false"),
    ("mysql-edge-create-true.log", "create-database:true"),
)


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="MySQL 边界场景日志门禁")
    parser.add_argument("--dir", default=".runtime-test/matrix", help="日志目录")
    args = parser.parse_args(argv)

    log_dir = common.resolve_input(args.dir)
    failures: list[str] = []

    def read_log(name: str) -> str | None:
        path = log_dir / name
        if not path.is_file():
            failures.append(f"log not found: {path}")
            return None
        return common.read_text(path)

    for filename, label in SUCCESS_LOGS:
        text = read_log(filename)
        if text is None:
            continue
        if not common.regex_search(text, r"Data storage ready: mysql 127\.0\.0\.1:3307/octant_test"):
            failures.append(f"{label}: missing MySQL storage readiness")
        if not common.regex_search(text, r"Data module enabled: mysql 127\.0\.0\.1:3307/octant_test"):
            failures.append(f"{label}: missing MySQL module enabled")
        if not common.regex_search(text, r"Data probe: previous=one, found=one, list=2, deleted=true, afterDelete=<missing>"):
            failures.append(f"{label}: missing persisted data probe")
        if not common.regex_search(text, r"Octant ready: 14 module\(s\)"):
            failures.append(f"{label}: expected 14 modules")

    missing_text = read_log("mysql-edge-missing-db.log")
    if missing_text is not None:
        if common.regex_search(missing_text, r"Data storage ready: mysql"):
            failures.append("missing-db: unexpectedly started MySQL storage")
        if not common.regex_search(missing_text, r"module failed: data"):
            failures.append("missing-db: missing data module failure")
        if not common.regex_search(missing_text, r"Data probe: disabled"):
            failures.append("missing-db: data probe should be disabled")
        if not common.regex_search(missing_text, r"module skipped, dependency not ready: stat <- data"):
            failures.append("missing-db: stat should be skipped when data fails")
        if not common.regex_search(missing_text, r"Octant ready: 12 module\(s\)"):
            failures.append("missing-db: expected 12 modules")

    return common.report("data-mysql-edge", failures, "data-mysql-edge: OK (3 logs)")


if __name__ == "__main__":
    sys.exit(main())
