#!/usr/bin/env python3
"""O12 平台能力位日志门禁（1.3.0 起含 ITEM_MODEL）。

每份日志必须恰好包含一行下游探针通过行，且该行满足：
  core=true
  attribute_apply == !compat
  item_model=true（1.21.11 / 26.3 四端现役基线）
  native_dialog=false
  display_interpolation=false
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="O12 平台能力位日志门禁")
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
        passed = common.literal_lines(text, "probe-downstream passed=true")
        if len(passed) != 1:
            failures.append(f"{path} : passed=true count={len(passed)}")
            continue

        line = passed[0]
        compat = common.regex_search(line, r"compat=(true|false)")
        if not compat:
            failures.append(f"{path} : missing compat marker")
            continue
        compatible = compat.group(1).lower() == "true"

        caps = common.regex_search(
            line,
            r"caps=core=(true|false) attribute_apply=(true|false) item_model=(true|false) "
            r"native_dialog=(true|false) display_interpolation=(true|false)",
        )
        if not caps:
            failures.append(f"{path} : malformed platform capability bitmask")
            continue

        core = caps.group(1).lower() == "true"
        attribute_apply = caps.group(2).lower() == "true"
        item_model = caps.group(3).lower() == "true"
        native_dialog = caps.group(4).lower() == "true"
        display_interpolation = caps.group(5).lower() == "true"

        if not core:
            failures.append(f"{path} : core capability missing")
        if attribute_apply == compatible:
            failures.append(f"{path} : attribute_apply={str(attribute_apply).lower()} conflicts with compat={str(compatible).lower()}")
        if not item_model:
            failures.append(f"{path} : item_model must be true on the 1.21.11/26.3 baseline")
        if native_dialog:
            failures.append(f"{path} : native_dialog must be false in 1.3.0")
        if display_interpolation:
            failures.append(f"{path} : display_interpolation must be false in 1.3.0")

    return common.report("platform-capabilities", failures, f"platform-capabilities: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
