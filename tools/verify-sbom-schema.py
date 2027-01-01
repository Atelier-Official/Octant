#!/usr/bin/env python3
"""用 CycloneDX 官方 1.5 JSON Schema 校验发布 SBOM。

Schema 文件随仓库放在 tools/schema/cyclonedx-1.5/，不联网；需要 Python 依赖
`jsonschema`（缺失时退出码 2 并给出安装命令，不影响其他离线门禁）。

    python tools/verify-sbom-schema.py [--sbom dist/release/Octant-<ver>-sbom.cdx.json]
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys

import verify_common as common

SCHEMA_DIR = common.REPO_ROOT / "tools" / "schema" / "cyclonedx-1.5"
SCHEMA_URIS = {
    "bom-1.5.schema.json": "http://cyclonedx.org/schema/bom-1.5.schema.json",
    "jsf-0.82.schema.json": "http://cyclonedx.org/schema/jsf-0.82.schema.json",
    "spdx.schema.json": "http://cyclonedx.org/schema/spdx.schema.json",
}


def default_sbom() -> pathlib.Path | None:
    candidates = sorted((common.REPO_ROOT / "dist" / "release").glob("Octant-*-sbom.cdx.json"))
    return candidates[-1] if candidates else None


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="CycloneDX 1.5 JSON Schema 校验")
    parser.add_argument("--sbom", default=None, help="SBOM JSON 路径（默认 dist/release 下最新一份）")
    parser.add_argument("--schema-dir", default=str(SCHEMA_DIR), help="CycloneDX 1.5 schema 目录")
    args = parser.parse_args(argv)

    try:
        from jsonschema import Draft7Validator
        from referencing import Registry, Resource
        from referencing.jsonschema import DRAFT7
    except ImportError:
        print(
            "sbom-schema: missing dependency 'jsonschema'; install with: python -m pip install jsonschema",
            file=sys.stderr,
        )
        return 2

    sbom_path = common.resolve_input(args.sbom) if args.sbom else default_sbom()
    if sbom_path is None or not sbom_path.is_file():
        print(f"sbom-schema: missing SBOM {sbom_path}", file=sys.stderr)
        return 1
    schema_dir = pathlib.Path(args.schema_dir)
    if not schema_dir.is_absolute():
        schema_dir = common.REPO_ROOT / schema_dir
    if not schema_dir.is_dir():
        print(f"sbom-schema: missing schema dir {schema_dir}", file=sys.stderr)
        return 1

    try:
        schemas = {
            name: json.loads((schema_dir / name).read_text(encoding="utf-8"))
            for name in SCHEMA_URIS
        }
        instance = json.loads(sbom_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        print(f"sbom-schema: cannot load schema/SBOM: {exc}", file=sys.stderr)
        return 1

    registry = Registry().with_resources(
        [
            (uri, Resource.from_contents(schemas[name], default_specification=DRAFT7))
            for name, uri in SCHEMA_URIS.items()
        ]
    )
    validator = Draft7Validator(schemas["bom-1.5.schema.json"], registry=registry)
    errors = sorted(validator.iter_errors(instance), key=lambda e: list(e.absolute_path))
    if errors:
        for error in errors[:20]:
            path = "/".join(str(part) for part in error.absolute_path) or "<root>"
            print(f"sbom-schema: ERROR {path}: {error.message}", file=sys.stderr)
        print(f"sbom-schema: FAILED ({len(errors)} error(s), {sbom_path.name})", file=sys.stderr)
        return 1

    components = instance.get("components")
    count = len(components) if isinstance(components, list) else 0
    spec = instance.get("specVersion", "?")
    print(f"sbom-schema: OK (CycloneDX {spec}, {count} components, {sbom_path.name})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
