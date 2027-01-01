#!/usr/bin/env python3
"""Octant 冷备自动化与持久化预检离线门禁（纯标准库）。

直接驱动 ``tools/octant-backup.py`` 的真实 CLI（备份/校验/预演/还原/保留轮转/
MySQL dump/热拷拦截/校验负样本/原子回滚）与假 mysqldump/mysql 客户端，不启动
服务端、不连接真实数据库。基线结果写入 ``.runtime-test/backup-check/result.json``；
``--self-test`` 额外对结果副本注入 20 个变异负样本，全部必须被校验器拒绝。
"""

from __future__ import annotations

import argparse
import copy
import hashlib
import importlib.util
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import time

REQUIRED_CHECKS = {
    "backup-cli-ok",
    "backup-output-fields",
    "backup-name-format",
    "backup-dir-layout",
    "manifest-schema",
    "manifest-roots",
    "manifest-filecount-bytes",
    "manifest-files-sorted",
    "manifest-files-hashes-independent",
    "manifest-db-entry",
    "manifest-mysql-none",
    "manifest-sha-matches-output",
    "backup-leaves-source-unchanged",
    "backup-no-temp-leftovers",
    "verify-cli-ok",
    "verify-output-matches",
    "dry-run-no-modify",
    "tamper-verify-sha-fails",
    "tamper-verify-sha-localized",
    "tamper-restore-refuses",
    "tamper-restore-target-unchanged",
    "restore-apply-ok",
    "restore-managed-files-exact",
    "restore-extra-managed-removed",
    "restore-nonmanaged-preserved",
    "restore-no-leftovers",
    "restore-swap-rollback-exact",
    "restore-swap-rollback-no-leftovers",
    "retention-keeps-newest",
    "retention-prunes-oldest",
    "retention-preserves-unrelated",
    "retention-preserves-corrupt",
    "custom-world-roots",
    "custom-backup-root-ok",
    "mysql-backup-ok",
    "mysql-backup-output-field",
    "mysql-manifest-entry",
    "mysql-verify-ok",
    "mysql-fake-args-env",
    "mysql-dump-failure-no-leftover",
    "mysql-tamper-dump-verify-fails",
    "mysql-tamper-dump-localized",
    "mysql-restore-requires-flags",
    "mysql-restore-refuses-tamper",
    "mysql-restore-skip-mysql",
    "mysql-restore-import-ok",
    "mysql-restore-import-calls",
    "hot-wal-refused",
    "hot-journal-refused",
    "hot-port-refused",
    "hot-port-releases-recovery",
    "overlap-backup-root-refused",
    "invalid-label-refused",
    "missing-server-refused",
    "missing-plugin-refused",
    "missing-world-refused",
    "invalid-port-refused",
    "mysqldump-without-db-refused",
    "verify-manifest-corrupt-json",
    "verify-manifest-missing",
    "verify-filecount-mismatch",
    "verify-totalbytes-mismatch",
    "verify-path-traversal",
    "verify-duplicate-path",
    "verify-bad-sha-format",
    "verify-unsorted-files",
    "verify-missing-payload-file",
    "verify-size-mismatch",
    "verify-unexpected-payload-file",
    "verify-payload-root-missing",
    "verify-payload-dir-missing",
    "verify-unexpected-top-level",
    "verify-symlink-rejected",
    "verify-missing-manifest-restore-refused",
}

HEX64 = re.compile(r"^[0-9a-f]{64}$")
NAME_RE = re.compile(r"^octant-backup-[A-Za-z0-9][A-Za-z0-9._-]{0,23}-\d{8}-\d{6}-[0-9a-f]{6}$")


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def tree_snapshot(root: pathlib.Path, exclude_prefixes: tuple[str, ...] = (), exclude_names: tuple[str, ...] = ()) -> dict[str, dict[str, object]]:
    result: dict[str, dict[str, object]] = {}
    if not root.exists():
        return result
    for current, dirnames, filenames in os.walk(root, followlinks=False):
        current_path = pathlib.Path(current)
        rel_dir = current_path.relative_to(root).as_posix()
        if rel_dir == ".":
            rel_dir = ""
        dirnames[:] = sorted(d for d in dirnames if not (
            (f"{rel_dir}/{d}" if rel_dir else d).startswith(exclude_prefixes)
            or d.startswith(".octant-restore-")
            or d.startswith("backups")
        ))
        for name in sorted(filenames):
            path = current_path / name
            rel = path.relative_to(root).as_posix()
            if any(rel.startswith(prefix) for prefix in exclude_prefixes) or name in exclude_names:
                continue
            result[rel] = {"bytes": path.stat().st_size, "sha256": sha256_file(path)}
    return result


def managed_snapshot(server: pathlib.Path, roots: list[str]) -> dict[str, dict[str, object]]:
    result: dict[str, dict[str, object]] = {}
    for root in roots:
        path = server / root
        if path.is_dir():
            for rel, info in tree_snapshot(path).items():
                result[f"{root}/{rel}"] = info
    return result


def free_closed_port() -> int:
    for _ in range(20):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as check:
            check.settimeout(0.2)
            if check.connect_ex(("127.0.0.1", port)) != 0:
                return port
    raise RuntimeError("cannot find a closed local port for fixture")


def write_fixture(server: pathlib.Path, port: int) -> None:
    if server.exists():
        shutil.rmtree(server)
    files = {
        "plugins/Octant/octant.yml": "schema-version: 1\nmodules:\n  kernel: true\n",
        "plugins/Octant/modules/data.yml": "schema-version: 1\nmodule: data\nstorage: sqlite\n",
        "plugins/Octant/action/skills/demo.yml": "schema-version: 1\nskills: {}\n",
        "plugins/Octant/data/octant.db": "SQLite-format-fixture-" + ("0123456789abcdef" * 16),
        "plugins/Octant/data/octant.db-wal": "",
        "world/level.dat": "level-dat-fixture-v1",
        "world/region/r.0.0.mca": "region-fixture-v1" * 8,
        "world/playerdata/11111111-2222-3333-4444-555555555555.dat": "player-fixture-v1",
        "world_nether/level.dat": "nether-level-fixture-v1",
        "world_the_end/level.dat": "end-level-fixture-v1",
        "plugins/OtherPlugin/config.yml": "unmanaged=true\n",
        "server.jar": "fake-server-jar",
        "server.properties": f"server-ip=127.0.0.1\nserver-port={port}\nlevel-name=world\n",
    }
    for rel, text in files.items():
        path = server / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")


def run_cli(script: pathlib.Path, args: list[str], env_extra: dict[str, str] | None = None,
            timeout: float = 90.0) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    if env_extra:
        env.update(env_extra)
    return subprocess.run(
        [sys.executable, str(script), *args], capture_output=True, text=True,
        encoding="utf-8", errors="replace", env=env, timeout=timeout,
    )


def combined(result: subprocess.CompletedProcess[str]) -> str:
    return (result.stdout or "") + "\n" + (result.stderr or "")


def parse_kv_line(text: str, prefix: str) -> dict[str, str]:
    line = next((item for item in text.splitlines() if item.startswith(prefix)), "")
    if not line:
        return {}
    body = line[len(prefix):]
    result: dict[str, str] = {}
    for token in body.split():
        if "=" in token:
            key, value = token.split("=", 1)
            result[key] = value
    return result


def make_fake_tools(work: pathlib.Path, record: pathlib.Path) -> tuple[pathlib.Path, pathlib.Path]:
    """生成跨平台假 mysqldump / mysql 可执行包装（Windows .cmd，POSIX shell）。"""
    tools = work / "fake-tools"
    tools.mkdir(parents=True, exist_ok=True)
    impl_dump = tools / "fake_mysqldump.py"
    impl_mysql = tools / "fake_mysql.py"
    impl_dump.write_text(
        "import json, os, pathlib, sys\n"
        f"record = pathlib.Path({str(record)!r})\n"
        "args = sys.argv[1:]\n"
        "entry = {'tool': 'mysqldump', 'argv': args, 'pwd': os.environ.get('MYSQL_PWD')}\n"
        "with record.open('a', encoding='utf-8') as stream:\n"
        "    stream.write(json.dumps(entry) + '\\n')\n"
        "if os.environ.get('FAKE_MYSQLDUMP_MODE') == 'fail':\n"
        "    print('fake mysqldump failure', file=sys.stderr)\n"
        "    sys.exit(7)\n"
        "result_file = next((a.split('=', 1)[1] for a in args if a.startswith('--result-file=')), None)\n"
        "if not result_file:\n"
        "    print('missing --result-file', file=sys.stderr)\n"
        "    sys.exit(8)\n"
        "pathlib.Path(result_file).write_text(\n"
        "    '-- fake mysqldump\\nCREATE TABLE `octant_entries` (`id` int);\\n'\n"
        "    'INSERT INTO `octant_entries` VALUES (1);\\n', encoding='utf-8')\n",
        encoding="utf-8", newline="\n",
    )
    impl_mysql.write_text(
        "import hashlib, json, os, pathlib, sys\n"
        f"record = pathlib.Path({str(record)!r})\n"
        "args = sys.argv[1:]\n"
        "payload = b''\n"
        "if not any(a == '-e' for a in args) and not any(a.startswith('--execute=') for a in args):\n"
        "    payload = sys.stdin.buffer.read()\n"
        "entry = {'tool': 'mysql', 'argv': args, 'pwd': os.environ.get('MYSQL_PWD'),\n"
        "         'stdinBytes': len(payload), 'stdinSha256': hashlib.sha256(payload).hexdigest()}\n"
        "with record.open('a', encoding='utf-8') as stream:\n"
        "    stream.write(json.dumps(entry) + '\\n')\n",
        encoding="utf-8", newline="\n",
    )

    def wrapper(base: pathlib.Path, impl: pathlib.Path) -> pathlib.Path:
        if os.name == "nt":
            path = base.with_suffix(".cmd")
            path.write_text(
                f'@echo off\r\n"{sys.executable}" "{impl}" %*\r\n', encoding="utf-8", newline="")
        else:
            path = base.with_suffix(".sh")
            path.write_text(
                f'#!/bin/sh\nexec "{sys.executable}" "{impl}" "$@"\n', encoding="utf-8", newline="\n")
            path.chmod(0o755)
        return path

    return wrapper(tools / "fake_mysqldump", impl_dump), wrapper(tools / "fake_mysql", impl_mysql)


def run_baseline(script: pathlib.Path, out: pathlib.Path) -> dict[str, object]:
    work = out / "work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True)
    checks: list[dict[str, object]] = []

    def check(name: str, condition: bool, detail: str) -> None:
        checks.append({"name": name, "ok": bool(condition), "detail": detail})

    def expect(name: str, condition: bool, detail: str) -> None:
        if name not in REQUIRED_CHECKS:
            raise RuntimeError(f"undeclared check name: {name}")
        check(name, condition, detail)

    server = work / "server"
    port = free_closed_port()
    write_fixture(server, port)
    backup_root = server / "backups" / "octant"
    default_roots = ["plugins/Octant", "world", "world_nether", "world_the_end"]
    fixture_managed = managed_snapshot(server, default_roots)

    # ---------------- baseline backup ----------------
    before_files = managed_snapshot(server, default_roots)
    result = run_cli(script, ["backup", "--server-dir", str(server), "--label", "paper"])
    backup_out = result.stdout
    fields = parse_kv_line(backup_out, "backup: OK ")
    expect("backup-cli-ok", result.returncode == 0 and backup_out.startswith("backup: OK "),
           f"exit={result.returncode} stderr={result.stderr.strip()[:200]}")
    backup_name = fields.get("name", "")
    backup_dir = backup_root / backup_name
    expect("backup-output-fields",
           bool(re.match(r"^octant-backup-paper-\d{8}-\d{6}-[0-9a-f]{6}$", backup_name))
           and fields.get("files") == "10" and fields.get("bytes") == str(sum(v["bytes"] for v in fixture_managed.values()))
           and bool(HEX64.fullmatch(fields.get("manifestSha256", "")))
           and fields.get("mysql") == "none" and fields.get("pruned") == "0" and fields.get("remaining") == "1",
           f"fields={fields}")
    expect("backup-name-format", bool(NAME_RE.fullmatch(backup_name)) and backup_dir.is_dir(),
           f"name={backup_name}")
    top_entries = sorted(p.name for p in backup_dir.iterdir()) if backup_dir.is_dir() else []
    expect("backup-dir-layout", top_entries == ["manifest.json", "payload"] and (backup_dir / "payload").is_dir(),
           f"top={top_entries}")

    manifest_path = backup_dir / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    expect("manifest-schema",
           manifest.get("schemaVersion") == 1 and manifest.get("tool") == "octant-backup"
           and manifest.get("toolVersion") == "1.4.0" and manifest.get("label") == "paper"
           and isinstance(manifest.get("capturedAt"), str) and "T" in manifest["capturedAt"],
           f"schema={manifest.get('schemaVersion')} tool={manifest.get('tool')}")
    expect("manifest-roots", manifest.get("roots") == default_roots, f"roots={manifest.get('roots')}")
    files = manifest.get("files") or []
    independent_total = sum(item["bytes"] for item in files)
    expect("manifest-filecount-bytes",
           manifest.get("fileCount") == len(files) == 10 and manifest.get("totalBytes") == independent_total,
           f"count={manifest.get('fileCount')} bytes={manifest.get('totalBytes')}/{independent_total}")
    paths = [item["path"] for item in files]
    expect("manifest-files-sorted", paths == sorted(paths) and len(paths) == len(set(paths)),
           f"first={paths[:2]} last={paths[-1:]}")
    independent_ok = True
    independent_detail = ""
    for item in files:
        target = backup_dir / "payload" / item["path"]
        if not target.is_file() or target.stat().st_size != item["bytes"] or sha256_file(target) != item["sha256"]:
            independent_ok = False
            independent_detail = item["path"]
            break
    expect("manifest-files-hashes-independent", independent_ok and len(files) == 10,
           f"mismatch={independent_detail} files={len(files)}")
    db_entry = manifest.get("db")
    db_expected = next(item for item in files if item["path"] == "plugins/Octant/data/octant.db")
    expect("manifest-db-entry", db_entry == db_expected, f"db={db_entry}")
    expect("manifest-mysql-none", manifest.get("mysql") is None, f"mysql={manifest.get('mysql')}")
    expect("manifest-sha-matches-output", sha256_file(manifest_path) == fields.get("manifestSha256"),
           f"actual={sha256_file(manifest_path)}")
    expect("backup-leaves-source-unchanged", managed_snapshot(server, default_roots) == before_files,
           "source tree changed during backup")
    temp_left = [p.name for p in backup_root.iterdir() if p.name.startswith(".tmp-")]
    expect("backup-no-temp-leftovers", not temp_left, f"temp={temp_left}")

    # ---------------- verify ----------------
    verify = run_cli(script, ["verify", str(backup_dir)])
    verify_fields = parse_kv_line(verify.stdout, "verify: OK ")
    expect("verify-cli-ok", verify.returncode == 0 and verify.stdout.startswith("verify: OK "),
           f"exit={verify.returncode} out={verify.stdout.strip()[:200]}")
    expect("verify-output-matches",
           verify_fields.get("files") == "10" and verify_fields.get("bytes") == fields.get("bytes"),
           f"verify={verify_fields}")
    # 保留一份基线备份副本：后续保留轮转测试会按策略删除默认备份目录里最旧的基线备份。
    baseline_copy = work / "baseline-valid"
    shutil.copytree(backup_dir, baseline_copy)

    # ---------------- dry-run / tamper / restore ----------------
    (server / "plugins/Octant/octant.yml").write_text("changed-after-backup\n", encoding="utf-8")
    (server / "world/level.dat").unlink()
    (server / "plugins/Octant/new-extra.yml").write_text("extra\n", encoding="utf-8")
    (server / "plugins/OtherPlugin/new-unmanaged.txt").write_text("keep-me\n", encoding="utf-8")
    modified_snapshot = managed_snapshot(server, default_roots)
    dry = run_cli(script, ["restore", str(backup_dir), "--server-dir", str(server)])
    expect("dry-run-no-modify",
           dry.returncode == 0 and "restore: DRY-RUN verified" in dry.stdout
           and "pass --apply" in dry.stdout
           and managed_snapshot(server, default_roots) == modified_snapshot
           and not list(server.glob(".octant-restore-*")),
           f"exit={dry.returncode} out={dry.stdout.strip()[:160]}")

    neg_root = work / "neg"
    neg_root.mkdir(parents=True)
    tampered = neg_root / "tampered-sha"
    shutil.copytree(backup_dir, tampered)
    level = tampered / "payload" / "world" / "level.dat"
    level_bytes = bytearray(level.read_bytes())
    level_bytes[-1] ^= 0xFF
    level.write_bytes(bytes(level_bytes))
    tamper_verify = run_cli(script, ["verify", str(tampered)])
    tamper_text = combined(tamper_verify)
    expect("tamper-verify-sha-fails", tamper_verify.returncode == 2 and tamper_text.startswith("verify: FAIL"),
           f"exit={tamper_verify.returncode} out={tamper_text.strip()[:200]}")
    expected_sha = next(item["sha256"] for item in files if item["path"] == "world/level.dat")
    expect("tamper-verify-sha-localized",
           "sha256 mismatch at world/level.dat" in tamper_text
           and f"expected={expected_sha}" in tamper_text and "actual=" in tamper_text,
           f"out={tamper_text.strip()[:300]}")

    tamper_restore = run_cli(script, ["restore", str(tampered), "--server-dir", str(server), "--apply"])
    tamper_restore_text = combined(tamper_restore)
    expect("tamper-restore-refuses",
           tamper_restore.returncode != 0 and "restore: FAILED" in tamper_restore_text
           and "sha256 mismatch at world/level.dat" in tamper_restore_text,
           f"exit={tamper_restore.returncode} out={tamper_restore_text.strip()[:260]}")
    expect("tamper-restore-target-unchanged",
           managed_snapshot(server, default_roots) == modified_snapshot
           and (server / "plugins/Octant/octant.yml").read_text(encoding="utf-8") == "changed-after-backup\n"
           and not (server / "world/level.dat").exists()
           and not list(server.glob(".octant-restore-*")),
           "target changed after refused restore")

    restore = run_cli(script, ["restore", str(backup_dir), "--server-dir", str(server), "--apply"])
    expect("restore-apply-ok",
           restore.returncode == 0 and restore.stdout.startswith("restore: OK ")
           and "mysql=none" in restore.stdout,
           f"exit={restore.returncode} out={restore.stdout.strip()[:200]} err={restore.stderr.strip()[:200]}")
    expect("restore-managed-files-exact", managed_snapshot(server, default_roots) == fixture_managed,
           "restored managed tree differs from original")
    expect("restore-extra-managed-removed", not (server / "plugins/Octant/new-extra.yml").exists(),
           "extra managed file survived restore")
    expect("restore-nonmanaged-preserved",
           (server / "plugins/OtherPlugin/new-unmanaged.txt").read_text(encoding="utf-8") == "keep-me\n"
           and (server / "server.properties").is_file() and (server / "server.jar").is_file(),
           "non-managed files were removed")
    expect("restore-no-leftovers", not list(server.glob(".octant-restore-*")),
           f"leftovers={[p.name for p in server.glob('.octant-restore-*')]}")

    # ---------------- atomic swap rollback (monkeypatch replace) ----------------
    spec = importlib.util.spec_from_file_location("octant_backup_gate_mod", script)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = mod
    spec.loader.exec_module(mod)
    rollback_server = work / "rollback-server"
    shutil.copytree(server, rollback_server, ignore=shutil.ignore_patterns("backups"))
    (rollback_server / "plugins/Octant/octant.yml").write_text("rollback-marker\n", encoding="utf-8")
    rollback_before = managed_snapshot(rollback_server, default_roots)
    calls = {"count": 0}

    def failing_replace(source: pathlib.Path, target: pathlib.Path) -> None:
        calls["count"] += 1
        if calls["count"] == 3:
            raise OSError("injected swap failure at call 3")
        os.replace(source, target)

    rollback_error = ""
    try:
        mod.restore_backup(backup_dir, rollback_server, apply=True, _replace=failing_replace)
    except Exception as error:
        rollback_error = str(error)
    expect("restore-swap-rollback-exact",
           calls["count"] >= 4 and "original roots rolled back" in rollback_error
           and managed_snapshot(rollback_server, default_roots) == rollback_before
           and (rollback_server / "plugins/Octant/octant.yml").read_text(encoding="utf-8") == "rollback-marker\n",
           f"calls={calls['count']} err={rollback_error[:200]}")
    expect("restore-swap-rollback-no-leftovers",
           not list(rollback_server.glob(".octant-restore-*")),
           f"leftovers={[p.name for p in rollback_server.glob('.octant-restore-*')]}")

    # ---------------- retention rotation ----------------
    unrelated = backup_root / "unrelated-notes"
    unrelated.mkdir(parents=True)
    (unrelated / "readme.txt").write_text("do not touch\n", encoding="utf-8")
    manual_like = backup_root / "octant-backup-manual-no-manifest"
    manual_like.mkdir(parents=True)
    (manual_like / "note.txt").write_text("also untouched\n", encoding="utf-8")
    corrupt = backup_root / "octant-backup-corrupt-20260101-000000-ffffff"
    corrupt.mkdir(parents=True)
    (corrupt / "manifest.json").write_text("{broken-json", encoding="utf-8")

    ret1 = run_cli(script, ["backup", "--server-dir", str(server), "--label", "ret", "--retention", "2"])
    time.sleep(0.05)
    ret2 = run_cli(script, ["backup", "--server-dir", str(server), "--label", "ret", "--retention", "2"])
    ret1_fields = parse_kv_line(ret1.stdout, "backup: OK ")
    ret2_fields = parse_kv_line(ret2.stdout, "backup: OK ")
    ret1_name = ret1_fields.get("name", "")
    ret2_name = ret2_fields.get("name", "")

    def valid_managed_backups() -> list[str]:
        found: list[str] = []
        for child in sorted(backup_root.iterdir(), key=lambda p: p.name):
            if not child.is_dir() or not child.name.startswith("octant-backup-"):
                continue
            mf = child / "manifest.json"
            if not mf.is_file():
                continue
            try:
                data = json.loads(mf.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            if isinstance(data, dict) and data.get("tool") == "octant-backup":
                found.append(child.name)
        return found

    valid_names = valid_managed_backups()
    expect("retention-keeps-newest",
           ret1.returncode == 0 and ret2.returncode == 0
           and set(valid_names) == {ret1_name, ret2_name} and ret2_fields.get("remaining") == "2",
           f"valid={valid_names} ret1={ret1.returncode} ret2={ret2.returncode} fields={ret2_fields}")
    expect("retention-prunes-oldest",
           not backup_dir.exists() and ret2_fields.get("pruned") == "1" and backup_name in ret2.stdout,
           f"paper_exists={backup_dir.exists()} out={ret2.stdout.strip()[:220]}")
    expect("retention-preserves-unrelated",
           (unrelated / "readme.txt").is_file() and (manual_like / "note.txt").is_file(),
           "unrelated directory removed")
    expect("retention-preserves-corrupt",
           corrupt.is_dir() and (corrupt / "manifest.json").read_text(encoding="utf-8") == "{broken-json",
           "corrupt directory removed")

    # ---------------- custom world / backup root ----------------
    custom_root = work / "custom-backups"
    custom = run_cli(script, ["backup", "--server-dir", str(server), "--label", "custom",
                              "--world", "world", "--backup-root", str(custom_root)])
    custom_fields = parse_kv_line(custom.stdout, "backup: OK ")
    custom_dir = custom_root / custom_fields.get("name", "")
    custom_manifest = json.loads((custom_dir / "manifest.json").read_text(encoding="utf-8")) \
        if (custom_dir / "manifest.json").is_file() else {}
    custom_verify = run_cli(script, ["verify", str(custom_dir)])
    expect("custom-world-roots",
           custom.returncode == 0 and custom_verify.returncode == 0
           and custom_manifest.get("roots") == ["plugins/Octant", "world"]
           and custom_fields.get("files") == "8"
           and not (custom_dir / "payload" / "world_nether").exists(),
           f"exit={custom.returncode} roots={custom_manifest.get('roots')} files={custom_fields.get('files')}")
    expect("custom-backup-root-ok",
           custom_root.is_dir() and custom_fields.get("remaining") == "1"
           and not (server / "backups" / "octant" / custom_fields.get("name", "missing")).exists(),
           f"custom_dir={custom_dir.exists()}")

    # ---------------- MySQL via fake clients ----------------
    record_file = work / "fake-tool-records.jsonl"
    fake_dump, fake_mysql = make_fake_tools(work, record_file)
    mysql_env_base = {"TEST_MYSQL_PWD": "secret-token-not-in-argv"}
    mysql_backup = run_cli(script, [
        "backup", "--server-dir", str(server), "--label", "mysql",
        "--mysqldump", str(fake_dump), "--mysql-host", "127.0.0.1", "--mysql-port", "3317",
        "--mysql-user", "root", "--mysql-database", "octant_test",
        "--mysql-password-env", "TEST_MYSQL_PWD",
    ], env_extra=mysql_env_base)
    mysql_fields = parse_kv_line(mysql_backup.stdout, "backup: OK ")
    mysql_dir = backup_root / mysql_fields.get("name", "")
    mysql_manifest = json.loads((mysql_dir / "manifest.json").read_text(encoding="utf-8")) \
        if (mysql_dir / "manifest.json").is_file() else {}
    mysql_entry = mysql_manifest.get("mysql") or {}
    dump_path = mysql_dir / "mysql-dump.sql"
    expect("mysql-backup-ok",
           mysql_backup.returncode == 0 and mysql_backup.stdout.startswith("backup: OK ")
           and dump_path.is_file() and mysql_entry.get("dump") == "mysql-dump.sql",
           f"exit={mysql_backup.returncode} err={mysql_backup.stderr.strip()[:220]}")
    expect("mysql-backup-output-field",
           mysql_fields.get("mysql") == f"dump:{dump_path.stat().st_size}:{sha256_file(dump_path)}",
           f"field={mysql_fields.get('mysql')}")
    expect("mysql-manifest-entry",
           mysql_entry.get("bytes") == dump_path.stat().st_size
           and mysql_entry.get("sha256") == sha256_file(dump_path)
           and mysql_entry.get("database") == "octant_test"
           and mysql_entry.get("singleTransaction") is True,
           f"mysql={mysql_entry}")
    mysql_verify = run_cli(script, ["verify", str(mysql_dir)])
    expect("mysql-verify-ok", mysql_verify.returncode == 0 and mysql_verify.stdout.startswith("verify: OK "),
           f"exit={mysql_verify.returncode} out={mysql_verify.stdout.strip()[:180]}")
    records = [json.loads(line) for line in record_file.read_text(encoding="utf-8").splitlines() if line.strip()]
    dump_records = [item for item in records if item.get("tool") == "mysqldump"]
    dump_argv = dump_records[-1]["argv"] if dump_records else []
    expect("mysql-fake-args-env",
           len(dump_records) == 1
           and "--single-transaction" in dump_argv and "--skip-lock-tables" in dump_argv
           and "--default-character-set=utf8mb4" in dump_argv
           and "--port=3317" in dump_argv and "--user=root" in dump_argv
           and any(a.startswith("--result-file=") for a in dump_argv)
           and dump_argv[-1] == "octant_test"
           and "secret-token-not-in-argv" not in " ".join(dump_argv)
           and dump_records[0].get("pwd") == "secret-token-not-in-argv",
           f"argv={dump_argv} pwd={dump_records[0].get('pwd') if dump_records else None}")
    before_fail_backups = set(valid_managed_backups())
    dump_fail = run_cli(script, [
        "backup", "--server-dir", str(server), "--label", "mysqlfail",
        "--mysqldump", str(fake_dump), "--mysql-database", "octant_test",
    ], env_extra={"FAKE_MYSQLDUMP_MODE": "fail"})
    expect("mysql-dump-failure-no-leftover",
           dump_fail.returncode != 0 and "mysqldump exit=7" in combined(dump_fail)
           and set(valid_managed_backups()) == before_fail_backups
           and not list(backup_root.glob(".tmp-*"))
           and not list(backup_root.glob("octant-backup-mysqlfail-*")),
           f"exit={dump_fail.returncode} err={dump_fail.stderr.strip()[:200]}")

    mysql_bad = neg_root / "mysql-tampered"
    shutil.copytree(mysql_dir, mysql_bad)
    bad_dump = mysql_bad / "mysql-dump.sql"
    raw_dump = bytearray(bad_dump.read_bytes())
    raw_dump[0] = ord("X") if raw_dump[0] != ord("X") else ord("Y")
    bad_dump.write_bytes(bytes(raw_dump))
    bad_verify = run_cli(script, ["verify", str(mysql_bad)])
    bad_verify_text = combined(bad_verify)
    expect("mysql-tamper-dump-verify-fails",
           bad_verify.returncode == 2 and "sha256 mismatch at mysql-dump.sql" in bad_verify_text,
           f"exit={bad_verify.returncode} out={bad_verify_text.strip()[:200]}")
    expect("mysql-tamper-dump-localized",
           f"expected={mysql_entry.get('sha256')}" in bad_verify_text and "actual=" in bad_verify_text,
           f"out={bad_verify_text.strip()[:260]}")

    (server / "plugins/Octant/octant.yml").write_text("mysql-tamper-marker\n", encoding="utf-8")
    snapshot_before_mysql_restore = managed_snapshot(server, default_roots)
    mysql_bad_restore = run_cli(script, [
        "restore", str(mysql_bad), "--server-dir", str(server), "--apply",
        "--mysql", str(fake_mysql), "--mysql-database", "octant_test",
    ])
    expect("mysql-restore-refuses-tamper",
           mysql_bad_restore.returncode != 0
           and "sha256 mismatch at mysql-dump.sql" in combined(mysql_bad_restore)
           and managed_snapshot(server, default_roots) == snapshot_before_mysql_restore
           and not list(server.glob(".octant-restore-*")),
           f"exit={mysql_bad_restore.returncode} out={combined(mysql_bad_restore).strip()[:220]}")
    no_flags = run_cli(script, ["restore", str(mysql_dir), "--server-dir", str(server), "--apply"])
    expect("mysql-restore-requires-flags",
           no_flags.returncode != 0 and "MySQL dump" in combined(no_flags)
           and managed_snapshot(server, default_roots) == snapshot_before_mysql_restore
           and not list(server.glob(".octant-restore-*")),
           f"exit={no_flags.returncode} out={combined(no_flags).strip()[:220]}")
    skip = run_cli(script, ["restore", str(mysql_dir), "--server-dir", str(server), "--apply", "--skip-mysql"])
    expect("mysql-restore-skip-mysql",
           skip.returncode == 0 and "mysql=skipped" in skip.stdout
           and managed_snapshot(server, default_roots) == fixture_managed,
           f"exit={skip.returncode} out={skip.stdout.strip()[:200]}")

    (server / "plugins/Octant/octant.yml").write_text("mysql-restore-marker\n", encoding="utf-8")
    (server / "world/level.dat").unlink()
    record_file.unlink(missing_ok=True)
    mysql_restore = run_cli(script, [
        "restore", str(mysql_dir), "--server-dir", str(server), "--apply",
        "--mysql", str(fake_mysql), "--mysql-host", "127.0.0.1", "--mysql-port", "3317",
        "--mysql-user", "root", "--mysql-database", "octant_test", "--mysql-recreate-database",
        "--mysql-password-env", "TEST_MYSQL_PWD",
    ], env_extra=mysql_env_base)
    expect("mysql-restore-import-ok",
           mysql_restore.returncode == 0 and "mysql=imported" in mysql_restore.stdout
           and managed_snapshot(server, default_roots) == fixture_managed,
           f"exit={mysql_restore.returncode} out={mysql_restore.stdout.strip()[:200]} err={mysql_restore.stderr.strip()[:200]}")
    mysql_records = [json.loads(line) for line in record_file.read_text(encoding="utf-8").splitlines() if line.strip()] \
        if record_file.is_file() else []
    recreate_calls = [item for item in mysql_records if "-e" in item.get("argv", [])]
    import_calls = [item for item in mysql_records if item.get("stdinBytes")]
    expect("mysql-restore-import-calls",
           len(recreate_calls) == 1 and len(import_calls) == 1
           and any("DROP DATABASE IF EXISTS `octant_test`" in a and "CREATE DATABASE `octant_test`" in a
                   for a in recreate_calls[0]["argv"])
           and import_calls[0]["argv"][-1] == "octant_test"
           and import_calls[0]["stdinBytes"] == dump_path.stat().st_size
           and import_calls[0]["stdinSha256"] == sha256_file(dump_path)
           and recreate_calls[0].get("pwd") == "secret-token-not-in-argv"
           and import_calls[0].get("pwd") == "secret-token-not-in-argv",
           f"records={mysql_records}")

    # ---------------- hot-copy guards / invalid inputs ----------------
    hot_root = work / "hot-backups"
    wal = server / "plugins/Octant/data/octant.db-wal"
    wal.write_bytes(b"W" * 64)
    wal_result = run_cli(script, ["backup", "--server-dir", str(server), "--label", "walhot",
                                  "--backup-root", str(hot_root)])
    hot_created = list(hot_root.glob("octant-backup-*")) if hot_root.exists() else []
    hot_temp = list(hot_root.glob(".tmp-*")) if hot_root.exists() else []
    expect("hot-wal-refused",
           wal_result.returncode != 0 and "SQLite WAL/journal residual detected" in combined(wal_result)
           and "octant.db-wal" in combined(wal_result)
           and not hot_created and not hot_temp,
           f"exit={wal_result.returncode} err={wal_result.stderr.strip()[:220]}")
    wal.write_bytes(b"")
    journal = server / "plugins/Octant/data/octant.db-journal"
    journal.write_bytes(b"J" * 32)
    journal_result = run_cli(script, ["backup", "--server-dir", str(server), "--label", "journalhot",
                                      "--backup-root", str(hot_root)])
    expect("hot-journal-refused",
           journal_result.returncode != 0 and "SQLite WAL/journal residual detected" in combined(journal_result)
           and "octant.db-journal" in combined(journal_result)
           and not list(hot_root.glob("octant-backup-*")),
           f"exit={journal_result.returncode} err={journal_result.stderr.strip()[:220]}")
    journal.unlink()

    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    listener.bind(("127.0.0.1", port))
    listener.listen(1)
    try:
        port_result = run_cli(script, ["backup", "--server-dir", str(server), "--label", "porthot",
                                       "--backup-root", str(hot_root)])
    finally:
        listener.close()
    expect("hot-port-refused",
           port_result.returncode != 0
           and f"server appears running on 127.0.0.1:{port}" in combined(port_result)
           and not list(hot_root.glob("octant-backup-*")),
           f"exit={port_result.returncode} err={port_result.stderr.strip()[:220]}")
    after_hot = run_cli(script, ["backup", "--server-dir", str(server), "--label", "afterhot",
                                 "--backup-root", str(hot_root)])
    expect("hot-port-releases-recovery",
           after_hot.returncode == 0 and len(list(hot_root.glob("octant-backup-*"))) == 1,
           f"exit={after_hot.returncode} err={after_hot.stderr.strip()[:200]}")

    overlap = run_cli(script, ["backup", "--server-dir", str(server), "--label", "overlap",
                               "--backup-root", str(server / "world" / "bk")])
    expect("overlap-backup-root-refused",
           overlap.returncode != 0 and "backup root overlaps managed root" in combined(overlap)
           and not (server / "world" / "bk").exists(),
           f"exit={overlap.returncode} err={overlap.stderr.strip()[:200]}")
    invalid_label = run_cli(script, ["backup", "--server-dir", str(server), "--label", "../bad"])
    expect("invalid-label-refused",
           invalid_label.returncode != 0 and "invalid --label" in combined(invalid_label),
           f"exit={invalid_label.returncode} err={invalid_label.stderr.strip()[:200]}")
    missing_server = run_cli(script, ["backup", "--server-dir", str(work / "does-not-exist")])
    expect("missing-server-refused",
           missing_server.returncode != 0 and "server directory missing" in combined(missing_server),
           f"exit={missing_server.returncode} err={missing_server.stderr.strip()[:200]}")
    no_plugin = work / "no-plugin-server"
    (no_plugin / "world").mkdir(parents=True)
    (no_plugin / "world" / "level.dat").write_text("x", encoding="utf-8")
    (no_plugin / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={free_closed_port()}\n", encoding="utf-8")
    missing_plugin = run_cli(script, ["backup", "--server-dir", str(no_plugin)])
    expect("missing-plugin-refused",
           missing_plugin.returncode != 0 and "plugin directory missing" in combined(missing_plugin),
           f"exit={missing_plugin.returncode} err={missing_plugin.stderr.strip()[:200]}")
    no_world = work / "no-world-server"
    (no_world / "plugins" / "Octant").mkdir(parents=True)
    (no_world / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={free_closed_port()}\n", encoding="utf-8")
    missing_world = run_cli(script, ["backup", "--server-dir", str(no_world)])
    expect("missing-world-refused",
           missing_world.returncode != 0 and "no world directory found" in combined(missing_world),
           f"exit={missing_world.returncode} err={missing_world.stderr.strip()[:200]}")
    bad_port_server = work / "bad-port-server"
    shutil.copytree(server, bad_port_server, ignore=shutil.ignore_patterns("backups"))
    (bad_port_server / "server.properties").write_text("server-ip=127.0.0.1\nserver-port=99999\n", encoding="utf-8")
    bad_port = run_cli(script, ["backup", "--server-dir", str(bad_port_server)])
    expect("invalid-port-refused",
           bad_port.returncode != 0 and "out of range" in combined(bad_port),
           f"exit={bad_port.returncode} err={bad_port.stderr.strip()[:200]}")
    no_db = run_cli(script, ["backup", "--server-dir", str(server), "--mysqldump", str(fake_dump)])
    expect("mysqldump-without-db-refused",
           no_db.returncode != 0 and "requires --mysql-database" in combined(no_db),
           f"exit={no_db.returncode} err={no_db.stderr.strip()[:200]}")

    # ---------------- verify negative mutations ----------------
    def copy_valid(tag: str) -> pathlib.Path:
        dest = neg_root / tag
        shutil.copytree(baseline_copy, dest)
        return dest

    def manifest_case(tag: str, mutate, expected: str, check_name: str) -> None:
        target = copy_valid(tag)
        mf = target / "manifest.json"
        data = json.loads(mf.read_text(encoding="utf-8"))
        mutate(data)
        mf.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        outcome = run_cli(script, ["verify", str(target)])
        text = combined(outcome)
        expect(check_name, outcome.returncode == 2 and expected in text,
               f"exit={outcome.returncode} expect={expected!r} out={text.strip()[:240]}")

    corrupt_json = copy_valid("corrupt-json")
    (corrupt_json / "manifest.json").write_text("{not-json", encoding="utf-8")
    out = run_cli(script, ["verify", str(corrupt_json)])
    expect("verify-manifest-corrupt-json",
           out.returncode == 2 and "manifest invalid at manifest.json" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:200]}")

    missing_manifest = copy_valid("missing-manifest")
    (missing_manifest / "manifest.json").unlink()
    out = run_cli(script, ["verify", str(missing_manifest)])
    expect("verify-manifest-missing",
           out.returncode == 2 and "manifest missing at manifest.json" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:200]}")
    server_before = managed_snapshot(server, default_roots)
    out_restore = run_cli(script, ["restore", str(missing_manifest), "--server-dir", str(server), "--apply"])
    expect("verify-missing-manifest-restore-refused",
           out_restore.returncode != 0 and "manifest missing at manifest.json" in combined(out_restore)
           and managed_snapshot(server, default_roots) == server_before
           and not list(server.glob(".octant-restore-*")),
           f"exit={out_restore.returncode} out={combined(out_restore).strip()[:220]}")

    manifest_case("filecount", lambda d: d.update(fileCount=d["fileCount"] + 1),
                  "fileCount mismatch", "verify-filecount-mismatch")
    manifest_case("totalbytes", lambda d: d.update(totalBytes=d["totalBytes"] + 1),
                  "totalBytes mismatch", "verify-totalbytes-mismatch")
    manifest_case("traversal", lambda d: d["files"][0].update(path="../escape.txt"),
                  "unsafe segment", "verify-path-traversal")
    manifest_case("duplicate", lambda d: d["files"].append(dict(d["files"][0])),
                  "duplicates", "verify-duplicate-path")
    manifest_case("badsha", lambda d: d["files"][0].update(sha256="zz"),
                  "sha256 must be 64 lowercase hex", "verify-bad-sha-format")
    manifest_case("unsorted", lambda d: d["files"].reverse(),
                  "files must be sorted", "verify-unsorted-files")

    missing_payload = copy_valid("missing-payload-file")
    (missing_payload / "payload" / "world" / "playerdata" /
     "11111111-2222-3333-4444-555555555555.dat").unlink()
    out = run_cli(script, ["verify", str(missing_payload)])
    expect("verify-missing-payload-file",
           out.returncode == 2 and "missing at world/playerdata/11111111-2222-3333-4444-555555555555.dat" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    size_payload = copy_valid("size-mismatch")
    with (size_payload / "payload" / "plugins" / "Octant" / "octant.yml").open("ab") as stream:
        stream.write(b"x")
    out = run_cli(script, ["verify", str(size_payload)])
    original_size = next(item["bytes"] for item in files if item["path"] == "plugins/Octant/octant.yml")
    expect("verify-size-mismatch",
           out.returncode == 2
           and f"size mismatch at plugins/Octant/octant.yml expected={original_size} actual={original_size + 1}" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    unexpected_payload = copy_valid("unexpected-payload")
    (unexpected_payload / "payload" / "world" / "unexpected.bin").write_bytes(b"x")
    out = run_cli(script, ["verify", str(unexpected_payload)])
    expect("verify-unexpected-payload-file",
           out.returncode == 2 and "unexpected at world/unexpected.bin" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    root_missing = copy_valid("root-missing")
    shutil.rmtree(root_missing / "payload" / "world_nether")
    out = run_cli(script, ["verify", str(root_missing)])
    expect("verify-payload-root-missing",
           out.returncode == 2 and "missing root directory at world_nether" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    payload_missing = copy_valid("payload-missing")
    shutil.rmtree(payload_missing / "payload")
    out = run_cli(script, ["verify", str(payload_missing)])
    expect("verify-payload-dir-missing",
           out.returncode == 2 and "payload directory missing at payload" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    top_stray = copy_valid("top-stray")
    (top_stray / "stray.txt").write_text("stray\n", encoding="utf-8")
    out = run_cli(script, ["verify", str(top_stray)])
    expect("verify-unexpected-top-level",
           out.returncode == 2 and "unexpected top-level entry at stray.txt" in combined(out),
           f"exit={out.returncode} out={combined(out).strip()[:220]}")

    symlink_case = copy_valid("symlink")
    try:
        os.symlink(symlink_case / "payload" / "world" / "level.dat",
                   symlink_case / "payload" / "world" / "link.dat")
    except OSError as error:
        expect("verify-symlink-rejected", False, f"cannot create symlink in fixture: {error}")
    else:
        out = run_cli(script, ["verify", str(symlink_case)])
        expect("verify-symlink-rejected",
               out.returncode == 2 and "unsafe symlink at world/link.dat" in combined(out),
               f"exit={out.returncode} out={combined(out).strip()[:220]}")

    # ---------------- result summary -> validation ----------------
    by_name = {item["name"]: item for item in checks}
    passed = all(item["ok"] for item in checks)
    metrics = {
        "baselineFiles": len(files),
        "baselineBytes": int(manifest["totalBytes"]),
        "baselineRoots": len(manifest["roots"]),
        "manifestSha256": fields.get("manifestSha256", ""),
        "negativeChecks": len([n for n in REQUIRED_CHECKS if n.startswith("verify-")]),
        "hotGuardCount": len([n for n in REQUIRED_CHECKS if n.startswith("hot-") or n == "overlap-backup-root-refused"]),
        "mysqlDumpBytes": dump_path.stat().st_size if dump_path.is_file() else 0,
        "mysqlRestoreRecovered": bool(by_name["mysql-restore-import-ok"]["ok"]),
        "tamperRestoreRefused": bool(by_name["tamper-restore-refuses"]["ok"]
                                     and by_name["tamper-restore-target-unchanged"]["ok"]),
        "restoreRollbackOk": bool(by_name["restore-swap-rollback-exact"]["ok"]
                                  and by_name["restore-swap-rollback-no-leftovers"]["ok"]),
        "retentionPrunedOldest": bool(by_name["retention-prunes-oldest"]["ok"]
                                      and by_name["retention-keeps-newest"]["ok"]),
    }
    result_obj = {
        "schemaVersion": 1,
        "tool": "octant-backup-gate",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": passed,
        "checkCount": len(checks),
        "checks": checks,
        "environment": {
            "python": sys.version.split()[0],
            "script": "tools/octant-backup.py",
            "scriptSha256": sha256_file(script),
            "fixtureFileCount": 10,
            "retentionKeep": 2,
            "platform": sys.platform,
        },
        "metrics": metrics,
    }
    return result_obj


def validate(result: object) -> list[str]:
    failures: list[str] = []

    def fail(message: str) -> None:
        failures.append(message)

    if not isinstance(result, dict):
        return ["result is not a JSON object"]
    if result.get("schemaVersion") != 1:
        fail("schemaVersion must be 1")
    if result.get("tool") != "octant-backup-gate":
        fail("tool mismatch")
    if result.get("passed") is not True:
        fail("passed must be true")
    checks = result.get("checks")
    if not isinstance(checks, list) or not checks:
        fail("checks missing")
        checks = []
    names: list[str] = []
    for index, check in enumerate(checks):
        if not isinstance(check, dict):
            fail(f"check[{index}] not object")
            continue
        name = check.get("name")
        if not isinstance(name, str) or not name:
            fail(f"check[{index}] name missing")
            continue
        names.append(name)
        if check.get("ok") is not True:
            fail(f"check failed: {name}")
        detail = check.get("detail")
        if not isinstance(detail, str) or not detail:
            fail(f"check detail missing: {name}")
    if len(names) != len(set(names)):
        fail("duplicate check names")
    missing = REQUIRED_CHECKS - set(names)
    if missing:
        fail(f"missing required checks: {sorted(missing)[:5]}")
    if result.get("checkCount") != len(checks) or len(checks) < len(REQUIRED_CHECKS):
        fail("checkCount mismatch or too small")

    env = result.get("environment") or {}
    if not isinstance(env, dict):
        return failures + ["environment missing"]
    if env.get("fixtureFileCount") != 10:
        fail("environment.fixtureFileCount must be 10")
    if env.get("retentionKeep") != 2:
        fail("environment.retentionKeep must be 2")
    if not isinstance(env.get("scriptSha256"), str) or not HEX64.fullmatch(env["scriptSha256"]):
        fail("environment.scriptSha256 invalid")
    else:
        actual_script = pathlib.Path(__file__).resolve().parent / "octant-backup.py"
        if actual_script.is_file() and env["scriptSha256"] != sha256_file(actual_script):
            fail("environment.scriptSha256 does not match tools/octant-backup.py")
    if env.get("script") != "tools/octant-backup.py":
        fail("environment.script mismatch")

    metrics = result.get("metrics") or {}
    if not isinstance(metrics, dict):
        return failures + ["metrics missing"]
    if metrics.get("baselineFiles") != env.get("fixtureFileCount"):
        fail("metrics.baselineFiles mismatch")
    if not isinstance(metrics.get("baselineBytes"), int) or metrics["baselineBytes"] <= 0:
        fail("metrics.baselineBytes invalid")
    if metrics.get("baselineRoots") != 4:
        fail("metrics.baselineRoots must be 4")
    if not isinstance(metrics.get("manifestSha256"), str) or not HEX64.fullmatch(metrics["manifestSha256"]):
        fail("metrics.manifestSha256 invalid")
    if not isinstance(metrics.get("negativeChecks"), int) or metrics["negativeChecks"] < 15:
        fail("metrics.negativeChecks too small")
    if not isinstance(metrics.get("hotGuardCount"), int) or metrics["hotGuardCount"] < 4:
        fail("metrics.hotGuardCount too small")
    if not isinstance(metrics.get("mysqlDumpBytes"), int) or metrics["mysqlDumpBytes"] <= 0:
        fail("metrics.mysqlDumpBytes invalid")
    for flag in ("mysqlRestoreRecovered", "tamperRestoreRefused", "restoreRollbackOk",
                 "retentionPrunedOldest"):
        if metrics.get(flag) is not True:
            fail(f"metrics.{flag} must be true")
    return failures


def self_test(result: dict[str, object]) -> int:
    baseline_failures = validate(result)
    if baseline_failures:
        print(f"backup: self-test baseline FAILED: {baseline_failures[0]}", file=sys.stderr)
        return 1
    cases: list[tuple[str, object]] = []

    def mutate(name: str, fn) -> None:
        clone = copy.deepcopy(result)
        fn(clone)
        cases.append((name, clone))

    mutate("passed-false", lambda d: d.update(passed=False))
    mutate("schema-2", lambda d: d.update(schemaVersion=2))
    mutate("tool-wrong", lambda d: d.update(tool="other-gate"))
    mutate("check-ok-false", lambda d: d["checks"][5].update(ok=False))
    mutate("check-missing", lambda d: d["checks"].pop(0))
    mutate("duplicate-name", lambda d: d["checks"].append(copy.deepcopy(d["checks"][0])))
    mutate("empty-name", lambda d: d["checks"][1].update(name=""))
    mutate("empty-detail", lambda d: d["checks"][2].update(detail=""))
    mutate("checkcount-wrong", lambda d: d.update(checkCount=len(d["checks"]) + 1))
    mutate("env-fixture-count", lambda d: d["environment"].update(fixtureFileCount=9))
    mutate("env-retention", lambda d: d["environment"].update(retentionKeep=3))
    mutate("env-script-sha", lambda d: d["environment"].update(scriptSha256="0" * 64))
    mutate("env-script-path", lambda d: d["environment"].update(script="tools/other.py"))
    mutate("baseline-files", lambda d: d["metrics"].update(baselineFiles=9))
    mutate("baseline-bytes-zero", lambda d: d["metrics"].update(baselineBytes=0))
    mutate("baseline-roots", lambda d: d["metrics"].update(baselineRoots=3))
    mutate("manifest-sha-invalid", lambda d: d["metrics"].update(manifestSha256="zz"))
    mutate("negative-low", lambda d: d["metrics"].update(negativeChecks=3))
    mutate("hot-low", lambda d: d["metrics"].update(hotGuardCount=1))
    mutate("mysql-bytes-zero", lambda d: d["metrics"].update(mysqlDumpBytes=0))
    mutate("rollback-false", lambda d: d["metrics"].update(restoreRollbackOk=False))
    mutate("tamper-refused-false", lambda d: d["metrics"].update(tamperRestoreRefused=False))
    mutate("retention-false", lambda d: d["metrics"].update(retentionPrunedOldest=False))

    rejected = 0
    for name, mutated in cases:
        failures = validate(mutated)
        if not failures:
            print(f"backup: self-test negative NOT rejected: {name}", file=sys.stderr)
            return 1
        rejected += 1
    print(f"backup: self-test baseline OK ({len(REQUIRED_CHECKS)} checks)")
    print(f"backup: self-test OK ({rejected} negative cases rejected)")
    return 0


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            try:
                stream.reconfigure(encoding="utf-8", errors="replace")
            except Exception:
                pass
    parser = argparse.ArgumentParser(description="Octant 冷备自动化与持久化预检离线门禁")
    parser.add_argument("--out", default=".runtime-test/backup-check")
    parser.add_argument("--script", default="tools/octant-backup.py")
    parser.add_argument("--result", default=None, help="只校验既有 result.json（不再运行演练）")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)

    repo = pathlib.Path(__file__).resolve().parent.parent
    script = (repo / args.script).resolve() if not pathlib.Path(args.script).is_absolute() else pathlib.Path(args.script)
    if not script.is_file():
        print(f"backup: FAIL script missing :: {script}", file=sys.stderr)
        return 2
    if args.result:
        result_path = pathlib.Path(args.result)
        if not result_path.is_absolute():
            result_path = (repo / result_path).resolve()
        if not result_path.is_file():
            print(f"backup: FAIL result missing :: {result_path}", file=sys.stderr)
            return 2
        data = json.loads(result_path.read_text(encoding="utf-8"))
    else:
        out = pathlib.Path(args.out)
        if not out.is_absolute():
            out = (repo / out).resolve()
        out.mkdir(parents=True, exist_ok=True)
        data = run_baseline(script, out)
        result_path = out / "result.json"
        result_path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    failures = validate(data)
    if failures:
        for failure in failures:
            print(f"backup: FAIL {failure}", file=sys.stderr)
        for check in data.get("checks", []) if isinstance(data, dict) else []:
            if isinstance(check, dict) and check.get("ok") is not True:
                print(f"  - {check.get('name')}: {check.get('detail')}", file=sys.stderr)
        return 1
    print(f"backup: OK ({data['checkCount']} checks)")
    if args.self_test:
        return self_test(data)
    return 0


if __name__ == "__main__":
    sys.exit(main())
