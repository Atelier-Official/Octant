#!/usr/bin/env python3
"""1.3.0 菜单模型 / ItemBuilder item_model 四端日志门禁。

每份日志必须满足：
  - 恰好一行 UI model probe 通过行：A/B/C 三种图标槽位 meta 读回一致；
  - 非法 item_model 的 warning 恰好一行（同一图标连续刷新不刷屏）；
  - 无 NoSuchMethodError / LinkageError；
  - 恰好一行 /probe util 通过行且 itemBuilder=true、itemModel=true；
  - 启动日志含 Data thread-check: warn（S4 默认断言策略）。
"""

from __future__ import annotations

import argparse
import sys

import verify_common as common


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="1.3.0 菜单模型四端日志门禁")
    parser.add_argument("--logs", nargs="+", required=True, help="日志路径，空格或逗号分隔")
    parser.add_argument("--expected", type=int, default=4, help="期望日志份数（默认 4）")
    args = parser.parse_args(argv)

    logs = common.split_values(args.logs)
    failures: list[str] = []
    if len(logs) != args.expected:
        failures.append(f"expected {args.expected} logs, got {len(logs)}")

    ui_line = (
        "UI model probe: passed=true, a=true, b=true, c=true, "
        "aModel=scoria:vessel_rank_02/1001, bModel=none/none, cModel=none/1001, itemModel=true"
    )
    warn_line = "UI menu item_model ignored (expected <namespace>:<path>): bad model"

    for raw in logs:
        path = common.resolve_input(raw)
        if not path.is_file():
            failures.append(f"missing log: {path}")
            continue

        text = common.read_text(path)
        ui = common.literal_lines(text, ui_line)
        if len(ui) != 1:
            failures.append(f"{path} : UI model probe passed line count={len(ui)}")
        warn = common.literal_lines(text, warn_line)
        if len(warn) != 1:
            failures.append(f"{path} : invalid item_model warning count={len(warn)} (expected 1)")
        if "NoSuchMethodError" in text:
            failures.append(f"{path} : NoSuchMethodError present")
        if "LinkageError" in text:
            failures.append(f"{path} : LinkageError present")

        util_ok = [
            line
            for line in text.splitlines()
            if "Util probe: passed=true" in line
            and "itemBuilder=true, itemModel=true, inventories=true" in line
        ]
        if len(util_ok) != 1:
            failures.append(f"{path} : Util probe itemModel passed line count={len(util_ok)}")

        thread_check = common.literal_lines(text, "Data thread-check: warn")
        if len(thread_check) != 1:
            failures.append(f"{path} : Data thread-check: warn line count={len(thread_check)}")

    return common.report("menu-model", failures, f"menu-model: OK ({len(logs)} logs)")


if __name__ == "__main__":
    sys.exit(main())
