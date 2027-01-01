#!/usr/bin/env python3
"""首次安装日志门禁：干净目录首装（Paper 1.21.11 / 26.3）的启动、模块、数据与产物哈希。

默认按 gradle.properties 的 octantVersion 定位 dist/<version>/ 与安装 jar；
核对旧版本夹具（如 1.2.0）时传 --version 1.2.0。
"""

from __future__ import annotations

import argparse
import hashlib
import pathlib
import re
import sys

import verify_common as common

REQUIRED_RESOURCE_LOGS = (
    r"Octant created default libraries\.yml",
    r"Octant library preparation complete: server=1, network=1",
    r"Data storage ready: sqlite",
    r"Octant ready: 7 module\(s\)",
    r"Done \(",
)
GENERATED_FILES = (
    pathlib.Path("plugins") / "Octant" / "octant.yml",
    pathlib.Path("plugins") / "Octant" / "libraries.yml",
    pathlib.Path("plugins") / "Octant" / "data" / "octant.db",
)


def read_octant_version() -> str:
    text = common.read_text(common.REPO_ROOT / "gradle.properties")
    match = re.search(r"^octantVersion\s*=\s*(\S+)\s*$", text, re.MULTILINE)
    if not match:
        raise SystemExit("release-clean: octantVersion not found in gradle.properties")
    return match.group(1)


def sha256(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest().upper()


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="首次安装日志门禁")
    parser.add_argument("--root", default=".runtime-test/release-clean", help="首装用例根目录")
    parser.add_argument("--version", default=None, help="Octant 版本（默认取 gradle.properties）")
    parser.add_argument("--dist", default=None, help="发布目录（默认 dist/<version>）")
    args = parser.parse_args(argv)

    version = args.version or read_octant_version()
    root = common.resolve_input(args.root)
    dist = common.resolve_input(args.dist) if args.dist else common.REPO_ROOT / "dist" / version

    cases = (
        {
            "name": "paper-1.21.11",
            "log": "clean-paper121.log",
            "core": f"Octant-{version}-mc1.21.jar",
            "platform": r"line=v121 server=1.21.11 java=21 compat=false",
            "attribute": r"applyAllowed=true",
        },
        {
            "name": "paper-26.3",
            "log": "clean-paper263.log",
            "core": f"Octant-{version}-mc26.jar",
            "platform": r"line=v26 server=26.3 java=25 compat=true",
            "attribute": r"applyAllowed=false",
        },
    )

    probe_name = f"probe-alpha-{version}.jar"
    dist_probe = dist / probe_name
    if not dist_probe.is_file():
        dist_probe = dist / "dev" / probe_name

    failures: list[str] = []
    for case in cases:
        name = case["name"]
        directory = root / name
        log = directory / case["log"]
        if not log.is_file():
            failures.append(f"{name}: log missing: {log}")
            continue

        installed_core = directory / "plugins" / case["core"]
        published_core = dist / case["core"]
        for label, left, right in (
            ("core", installed_core, published_core),
            ("probe-alpha", directory / "plugins" / probe_name, dist_probe),
        ):
            if not left.is_file():
                failures.append(f"{name}: installed {label} missing: {left}")
            elif not right.is_file():
                failures.append(f"{name}: published {label} missing: {right}")
            elif sha256(left) != sha256(right):
                failures.append(f"{name}: installed {label} hash differs from dist")

        text = common.read_text(log)
        required = list(REQUIRED_RESOURCE_LOGS) + [case["platform"], case["attribute"], r"receiptOk=true"]
        for pattern in required:
            if not common.regex_search(text, pattern):
                failures.append(f"{name}: missing: {pattern}")
        if common.regex_search(text, r"ERROR|Exception|Could not load|Failed to enable"):
            failures.append(f"{name}: unexpected error text in log")

        for relative in GENERATED_FILES:
            if not (directory / relative).is_file():
                failures.append(f"{name}: generated file missing: {relative}")

    return common.report("release-clean", failures, "release-clean: OK (2 logs)")


if __name__ == "__main__":
    sys.exit(main())
