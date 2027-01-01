#!/usr/bin/env python3
"""四端下游契约门禁：每份日志必须恰好出现一次 probe-downstream passed=true，
且不得出现 passed=false。CI 在四端服务器跑完后调用，失败返回非零。

用法：
  python tools/verify-downstream-probe.py --logs a.log b.log c.log d.log --expected 4
  python tools/verify-downstream-probe.py --logs a.log,b.log,c.log,d.log
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="下游契约日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=4, help="期望日志份数（默认 4）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")

    for raw in logs:
        path = common.resolve_input(raw)
        if not path.is_file():
            failures.append(f"missing log: {path}")
            continue
        text = common.read_text(path)
        passed = common.literal_count(text, "probe-downstream passed=true")
        failed = common.literal_count(text, "probe-downstream passed=false")
        if passed != 1:
            failures.append(f"{path} : passed=true count={passed}")
        if failed != 0:
            failures.append(f"{path} : passed=false count={failed}")

    return common.report("probe-downstream", failures, f"probe-downstream: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
