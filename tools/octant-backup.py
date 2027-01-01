#!/usr/bin/env python3
"""Octant 显式冷备、清单校验、还原与保留轮转工具。

设计边界（与 docs/52-备份自动化与持久化预检.md 对应）：
- 只做**显式触发**的离线冷备/校验/还原，不常驻、不自动重启服务端、不自动上传云端；
- 备份前检查服务端端口是否仍可连接，以及 plugins/Octant 下是否存在非空
  SQLite *-wal / *-journal 残留；任一命中即拒绝，避免悄悄热拷运行中的数据；
- 只通过 mysqldump 逻辑导出 MySQL（``--mysql-database`` 可选），从不拷贝 MySQL 数据目录；
- manifest.json 记录 roots / fileCount / totalBytes / 逐文件 bytes+SHA-256 / db / mysql；
  校验失败时逐项给出相对路径定位，restore 在写盘前先做完整校验并拒绝损坏备份。

典型用法：
  python tools/octant-backup.py backup --server-dir <服务器目录>
  python tools/octant-backup.py verify <备份目录>
  python tools/octant-backup.py restore <备份目录> --server-dir <服务器目录> --apply
"""

from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import time
import uuid
from dataclasses import dataclass
from typing import Any, Callable

SCHEMA_VERSION = 1
TOOL_NAME = "octant-backup"
TOOL_VERSION = "1.4.0"
MANIFEST_NAME = "manifest.json"
PAYLOAD_NAME = "payload"
MYSQL_DUMP_NAME = "mysql-dump.sql"
BACKUP_PREFIX = "octant-backup-"
DEFAULT_WORLDS = ("world", "world_nether", "world_the_end")
DEFAULT_RETENTION = 5
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
LABEL_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,23}$")
WORLD_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
MYSQL_DB_RE = re.compile(r"^[A-Za-z0-9_$-]{1,64}$")
WINDOWS_RESERVED = {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)),
                    *(f"LPT{i}" for i in range(1, 10))}


class BackupError(RuntimeError):
    """可预期的备份/还原失败：CLI 只打印消息并以非零退出。"""


@dataclass
class VerifyResult:
    ok: bool
    errors: list[str]
    manifest: dict[str, Any] | None
    file_count: int = 0
    total_bytes: int = 0


def configure_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            try:
                stream.reconfigure(encoding="utf-8", errors="replace")
            except Exception:
                pass


def sha256_file(path: pathlib.Path) -> tuple[str, int]:
    digest = hashlib.sha256()
    total = 0
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
            total += len(chunk)
    return digest.hexdigest(), total


def normalize_label(label: str) -> str:
    value = (label or "").strip()
    if not LABEL_RE.fullmatch(value):
        raise BackupError(
            f"invalid --label {label!r}: must match {LABEL_RE.pattern} (1-24 chars, letters/digits/._-)")
    return value


def safe_relative(value: Any, field: str) -> str:
    """校验并返回 POSIX 相对路径；拒绝绝对路径、反斜杠、盘符/ADS 冒号与 ..。"""
    if not isinstance(value, str) or not value:
        raise BackupError(f"{field} must be a non-empty relative path")
    if "\\" in value or ":" in value or "\x00" in value:
        raise BackupError(f"{field} contains forbidden character: {value!r}")
    if value.startswith("/") or value.endswith("/"):
        raise BackupError(f"{field} must be a relative path without leading/trailing /: {value!r}")
    parts = value.split("/")
    for part in parts:
        if part in ("", ".", ".."):
            raise BackupError(f"{field} contains unsafe segment {part!r}: {value!r}")
        if part.upper() in WINDOWS_RESERVED or part.endswith(".") or part.endswith(" "):
            raise BackupError(f"{field} contains non-portable path segment {part!r}: {value!r}")
    return value


def paths_overlap(a: pathlib.Path, b: pathlib.Path) -> bool:
    return a == b or a in b.parents or b in a.parents


def is_within(path: pathlib.Path, parent: pathlib.Path) -> bool:
    return path == parent or parent in path.parents


def parse_iso_timestamp(value: Any) -> _dt.datetime:
    if not isinstance(value, str) or not value.strip():
        raise BackupError("capturedAt must be a non-empty ISO-8601 string")
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        parsed = _dt.datetime.fromisoformat(text)
    except ValueError as error:
        raise BackupError(f"capturedAt is not valid ISO-8601: {value!r}") from error
    if parsed.tzinfo is None:
        raise BackupError(f"capturedAt must include a timezone offset: {value!r}")
    return parsed


def validate_manifest(data: Any) -> dict[str, Any]:
    """严格校验 manifest 结构；任何问题抛 BackupError（带定位），不信任磁盘内容。"""
    if not isinstance(data, dict):
        raise BackupError("manifest root must be a JSON object")
    if data.get("schemaVersion") != SCHEMA_VERSION:
        raise BackupError(f"schemaVersion must be {SCHEMA_VERSION}, got {data.get('schemaVersion')!r}")
    if data.get("tool") != TOOL_NAME:
        raise BackupError(f"tool must be {TOOL_NAME!r}, got {data.get('tool')!r}")
    captured = parse_iso_timestamp(data.get("capturedAt"))

    roots_raw = data.get("roots")
    if not isinstance(roots_raw, list) or not roots_raw:
        raise BackupError("roots must be a non-empty array")
    roots: list[str] = []
    for index, raw in enumerate(roots_raw):
        root = safe_relative(raw, f"roots[{index}]")
        if root in roots:
            raise BackupError(f"roots[{index}] duplicates root {root!r}")
        roots.append(root)
    for i, left in enumerate(roots):
        for j in range(i + 1, len(roots)):
            right = roots[j]
            if left == right or right.startswith(left + "/") or left.startswith(right + "/"):
                raise BackupError(f"roots[{i}] and roots[{j}] overlap: {left!r} vs {right!r}")

    files_raw = data.get("files")
    if not isinstance(files_raw, list):
        raise BackupError("files must be an array")
    files: list[dict[str, Any]] = []
    seen: dict[str, dict[str, Any]] = {}
    total_bytes = 0
    for index, item in enumerate(files_raw):
        if not isinstance(item, dict):
            raise BackupError(f"files[{index}] must be an object")
        path = safe_relative(item.get("path"), f"files[{index}].path")
        if path in seen:
            raise BackupError(f"files[{index}].path duplicates {path!r}")
        if not any(path == root or path.startswith(root + "/") for root in roots):
            raise BackupError(f"files[{index}].path is outside roots: {path!r}")
        size = item.get("bytes")
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise BackupError(f"files[{index}].bytes must be a non-negative integer: {path!r}")
        digest = item.get("sha256")
        if not isinstance(digest, str) or not SHA256_RE.fullmatch(digest):
            raise BackupError(f"files[{index}].sha256 must be 64 lowercase hex: {path!r}")
        entry = {"path": path, "bytes": size, "sha256": digest}
        files.append(entry)
        seen[path] = entry
        total_bytes += size
    if [item["path"] for item in files] != sorted(item["path"] for item in files):
        raise BackupError("files must be sorted by path")
    if data.get("fileCount") != len(files):
        raise BackupError(f"fileCount mismatch: declared={data.get('fileCount')!r} actual={len(files)}")
    if data.get("totalBytes") != total_bytes:
        raise BackupError(f"totalBytes mismatch: declared={data.get('totalBytes')!r} actual={total_bytes}")

    db_raw = data.get("db")
    if db_raw is not None:
        if not isinstance(db_raw, dict):
            raise BackupError("db must be an object or null")
        db_rel = safe_relative(db_raw.get("path"), "db.path")
        if db_rel not in seen:
            raise BackupError(f"db.path not present in files: {db_rel!r}")
        entry = seen[db_rel]
        if db_raw.get("bytes") != entry["bytes"] or db_raw.get("sha256") != entry["sha256"]:
            raise BackupError(f"db metadata does not match files entry: {db_rel!r}")

    mysql_raw = data.get("mysql")
    if mysql_raw is not None:
        if not isinstance(mysql_raw, dict):
            raise BackupError("mysql must be an object or null")
        dump = safe_relative(mysql_raw.get("dump"), "mysql.dump")
        if "/" in dump:
            raise BackupError(f"mysql.dump must be a top-level file name: {dump!r}")
        size = mysql_raw.get("bytes")
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise BackupError("mysql.bytes must be a non-negative integer")
        digest = mysql_raw.get("sha256")
        if not isinstance(digest, str) or not SHA256_RE.fullmatch(digest):
            raise BackupError("mysql.sha256 must be 64 lowercase hex")
        database = mysql_raw.get("database")
        if not isinstance(database, str) or not MYSQL_DB_RE.fullmatch(database):
            raise BackupError(f"mysql.database is invalid: {database!r}")

    label = data.get("label")
    if label is not None and not isinstance(label, str):
        raise BackupError("label must be a string")
    tool_version = data.get("toolVersion")
    if tool_version is not None and not isinstance(tool_version, str):
        raise BackupError("toolVersion must be a string")

    normalized = dict(data)
    normalized["_captured"] = captured
    return normalized


def verify_backup(backup_dir: pathlib.Path) -> VerifyResult:
    """全量校验备份目录：manifest 结构、顶层布局、payload 文件集合/大小/SHA-256、MySQL dump。"""
    errors: list[str] = []
    backup_dir = backup_dir.resolve()
    if not backup_dir.is_dir():
        return VerifyResult(False, [f"backup directory missing at {backup_dir}"], None)

    manifest_path = backup_dir / MANIFEST_NAME
    if manifest_path.is_symlink():
        return VerifyResult(False, [f"unsafe symlink at {MANIFEST_NAME}"], None)
    if not manifest_path.is_file():
        return VerifyResult(False, [f"manifest missing at {MANIFEST_NAME}"], None)
    try:
        raw = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError, json.JSONDecodeError) as error:
        return VerifyResult(False, [f"manifest invalid at {MANIFEST_NAME}: {error}"], None)
    try:
        manifest = validate_manifest(raw)
    except BackupError as error:
        return VerifyResult(False, [f"manifest invalid at {MANIFEST_NAME}: {error}"], None)

    allowed_top = {MANIFEST_NAME, PAYLOAD_NAME}
    mysql_entry = manifest.get("mysql")
    if isinstance(mysql_entry, dict):
        allowed_top.add(mysql_entry["dump"])
    try:
        for child in sorted(backup_dir.iterdir(), key=lambda p: p.name):
            if child.is_symlink():
                errors.append(f"unsafe symlink at top-level {child.name}")
            elif child.name not in allowed_top:
                errors.append(f"unexpected top-level entry at {child.name}")
    except OSError as error:
        errors.append(f"cannot list backup directory: {error}")

    payload_root = backup_dir / PAYLOAD_NAME
    if payload_root.is_symlink():
        errors.append(f"unsafe symlink at {PAYLOAD_NAME}")
    elif not payload_root.is_dir():
        errors.append(f"payload directory missing at {PAYLOAD_NAME}")
    else:
        for root in manifest["roots"]:
            root_path = payload_root / root
            if root_path.is_symlink():
                errors.append(f"unsafe symlink at payload/{root}")
            elif not root_path.is_dir():
                errors.append(f"missing root directory at {root}")

    actual: dict[str, pathlib.Path] = {}
    if payload_root.is_dir() and not payload_root.is_symlink():
        for current, dirnames, filenames in os.walk(payload_root, followlinks=False):
            current_path = pathlib.Path(current)
            for name in list(dirnames):
                candidate = current_path / name
                if candidate.is_symlink():
                    rel = candidate.relative_to(payload_root).as_posix()
                    errors.append(f"unsafe symlink at {rel}")
                    dirnames.remove(name)
            for name in filenames:
                candidate = current_path / name
                rel = candidate.relative_to(payload_root).as_posix()
                if candidate.is_symlink():
                    errors.append(f"unsafe symlink at {rel}")
                    continue
                if not candidate.is_file():
                    errors.append(f"unsafe file at {rel}")
                    continue
                actual[rel] = candidate

    expected = {item["path"]: item for item in manifest["files"]}
    for path in sorted(expected):
        entry = expected[path]
        candidate = actual.get(path)
        if candidate is None:
            errors.append(f"missing at {path}")
            continue
        try:
            size = candidate.stat().st_size
        except OSError as error:
            errors.append(f"unreadable at {path}: {error}")
            continue
        if size != entry["bytes"]:
            errors.append(f"size mismatch at {path} expected={entry['bytes']} actual={size}")
            continue
        try:
            digest, _ = sha256_file(candidate)
        except OSError as error:
            errors.append(f"unreadable at {path}: {error}")
            continue
        if digest != entry["sha256"]:
            errors.append(f"sha256 mismatch at {path} expected={entry['sha256']} actual={digest}")
    for path in sorted(set(actual) - set(expected)):
        errors.append(f"unexpected at {path}")

    if isinstance(mysql_entry, dict):
        dump_name = mysql_entry["dump"]
        dump_path = backup_dir / dump_name
        if dump_path.is_symlink():
            errors.append(f"unsafe symlink at {dump_name}")
        elif not dump_path.is_file():
            errors.append(f"missing at {dump_name}")
        else:
            try:
                digest, size = sha256_file(dump_path)
            except OSError as error:
                errors.append(f"unreadable at {dump_name}: {error}")
            else:
                if size != mysql_entry["bytes"]:
                    errors.append(
                        f"size mismatch at {dump_name} expected={mysql_entry['bytes']} actual={size}")
                elif digest != mysql_entry["sha256"]:
                    errors.append(
                        f"sha256 mismatch at {dump_name} expected={mysql_entry['sha256']} actual={digest}")

    return VerifyResult(not errors, errors, manifest, len(manifest["files"]),
                        int(manifest["totalBytes"]))


# ------------------------------------------------------------------ backup


@dataclass
class MysqlBackupOptions:
    binary: pathlib.Path
    host: str = "127.0.0.1"
    port: int = 3306
    user: str = "root"
    database: str = ""
    password: str = ""
    timeout: float = 180.0


def read_server_properties(server_dir: pathlib.Path) -> dict[str, str]:
    path = server_dir / "server.properties"
    result: dict[str, str] = {}
    if not path.is_file():
        return result
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return result
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, value = stripped.split("=", 1)
        result[key.strip()] = value.strip()
    return result


def server_listen_target(server_dir: pathlib.Path) -> tuple[str, int]:
    properties = read_server_properties(server_dir)
    raw_port = properties.get("server-port", "25565")
    try:
        port = int(raw_port)
    except ValueError as error:
        raise BackupError(f"server.properties has invalid server-port={raw_port!r}") from error
    if not 1 <= port <= 65535:
        raise BackupError(f"server.properties server-port out of range: {port}")
    host = properties.get("server-ip", "").strip()
    if host in ("", "0.0.0.0", "::", "[::]", "localhost", "127.0.0.1"):
        host = "127.0.0.1"
    if host.startswith("[") and host.endswith("]"):
        host = host[1:-1]
    return host, port


def server_port_open(server_dir: pathlib.Path, timeout: float = 0.4) -> tuple[bool, str, int]:
    """通过 server.properties 的端口判断服务端是否仍接受连接（保守 fail-closed 提示）。"""
    host, port = server_listen_target(server_dir)
    try:
        with socket.create_connection((host, port), timeout=timeout):
            return True, host, port
    except OSError:
        return False, host, port


def assert_server_stopped_for_backup(server_dir: pathlib.Path) -> None:
    running, host, port = server_port_open(server_dir)
    if running:
        raise BackupError(
            f"server appears running on {host}:{port} (server.properties): stop the server cleanly before cold backup; "
            "refusing to hot-copy live files")
    plugin_dir = server_dir / "plugins" / "Octant"
    if plugin_dir.is_dir():
        residuals: list[str] = []
        for current, dirnames, filenames in os.walk(plugin_dir, followlinks=False):
            current_path = pathlib.Path(current)
            for name in filenames:
                lower = name.lower()
                if not (lower.endswith("-wal") or lower.endswith("-journal")):
                    continue
                candidate = current_path / name
                try:
                    if candidate.is_file() and candidate.stat().st_size > 0:
                        rel = candidate.relative_to(server_dir).as_posix()
                        residuals.append(f"{rel} ({candidate.stat().st_size} bytes)")
                except OSError:
                    continue
        if residuals:
            raise BackupError(
                "SQLite WAL/journal residual detected: " + ", ".join(residuals[:3])
                + ": server may still be running or not cleanly stopped; refusing to hot-copy. "
                  "Run /octant flush and stop the server cleanly (checkpoint WAL to 0) before backing up")


def build_roots(server_dir: pathlib.Path, worlds: list[str] | None) -> list[str]:
    plugin_root = "plugins/Octant"
    if not (server_dir / plugin_root).is_dir():
        raise BackupError(f"plugin directory missing: {server_dir / plugin_root}")
    if worlds is None:
        root_names: list[str] = []
        for name in DEFAULT_WORLDS:
            candidate = server_dir / name
            if candidate.is_symlink():
                raise BackupError(f"unsafe symlink at source root: {name}")
            if candidate.is_dir():
                root_names.append(name)
        if not root_names:
            raise BackupError("no world directory found (expected at least world/)")
    else:
        root_names = []
        for raw in worlds:
            if not WORLD_RE.fullmatch(raw):
                raise BackupError(f"invalid --world name: {raw!r}")
            candidate = server_dir / raw
            if candidate.is_symlink():
                raise BackupError(f"unsafe symlink at source root: {raw}")
            if not candidate.is_dir():
                raise BackupError(f"world directory missing: {candidate}")
            if raw in root_names:
                raise BackupError(f"duplicate --world: {raw}")
            root_names.append(raw)
    return [plugin_root, *root_names]


def copy_root_into_payload(server_dir: pathlib.Path, payload_root: pathlib.Path, root: str) -> list[dict[str, Any]]:
    source = server_dir / root
    destination = payload_root / root
    destination.mkdir(parents=True, exist_ok=True)
    entries: list[dict[str, Any]] = []
    for current, dirnames, filenames in os.walk(source, followlinks=False):
        current_path = pathlib.Path(current)
        for name in list(dirnames):
            candidate = current_path / name
            if candidate.is_symlink():
                raise BackupError(f"unsafe symlink at source {candidate.relative_to(server_dir).as_posix()}")
        dirnames.sort()
        filenames.sort()
        rel_current = current_path.relative_to(source)
        target_dir = destination / rel_current
        target_dir.mkdir(parents=True, exist_ok=True)
        for name in filenames:
            candidate = current_path / name
            rel = candidate.relative_to(server_dir).as_posix()
            if candidate.is_symlink() or not candidate.is_file():
                raise BackupError(f"unsafe source file at {rel}")
            target = target_dir / name
            try:
                shutil.copy2(candidate, target)
            except OSError as error:
                raise BackupError(f"copy failed at {rel}: {error}") from error
            digest, size = sha256_file(target)
            entries.append({"path": rel, "bytes": size, "sha256": digest})
    return entries


def run_mysqldump(options: MysqlBackupOptions, target: pathlib.Path) -> dict[str, Any]:
    if not options.binary.is_file():
        raise BackupError(f"mysqldump binary missing: {options.binary}")
    if not MYSQL_DB_RE.fullmatch(options.database):
        raise BackupError(f"invalid --mysql-database: {options.database!r}")
    if not 1 <= int(options.port) <= 65535:
        raise BackupError(f"invalid --mysql-port: {options.port}")
    env = os.environ.copy()
    if options.password:
        env["MYSQL_PWD"] = options.password
    command = [
        str(options.binary),
        f"--host={options.host}",
        f"--port={options.port}",
        f"--user={options.user}",
        "--default-character-set=utf8mb4",
        "--single-transaction",
        "--skip-lock-tables",
        "--hex-blob",
        f"--result-file={target}",
        options.database,
    ]
    try:
        result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8",
                                errors="replace", env=env, timeout=options.timeout)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise BackupError(f"mysqldump failed to run: {error}") from error
    if result.returncode != 0:
        detail = ((result.stderr or "") + "\n" + (result.stdout or "")).strip()[-600:]
        raise BackupError(f"mysqldump exit={result.returncode}: {detail}")
    if not target.is_file() or target.stat().st_size <= 0:
        raise BackupError("mysqldump produced no dump file (or empty dump)")
    digest, size = sha256_file(target)
    return {
        "dump": MYSQL_DUMP_NAME,
        "bytes": size,
        "sha256": digest,
        "database": options.database,
        "singleTransaction": True,
    }


def prune_backups(backup_root: pathlib.Path, keep: int, protected: str) -> tuple[list[str], list[str], list[str]]:
    """只轮转本工具创建且 manifest 可识别的旧备份；不碰无关目录/符号链接/损坏目录。"""
    if keep < 1:
        raise BackupError("retention must be >= 1")
    managed: list[tuple[float, int, str, pathlib.Path]] = []
    root_resolved = backup_root.resolve()
    try:
        children = sorted(backup_root.iterdir(), key=lambda p: p.name)
    except OSError as error:
        return [], [f"cannot list backup root: {error}"], []
    for child in children:
        if child.is_symlink() or not child.is_dir():
            continue
        if not child.name.startswith(BACKUP_PREFIX):
            continue
        manifest = child / MANIFEST_NAME
        if not manifest.is_file() or manifest.is_symlink():
            continue
        try:
            data = json.loads(manifest.read_text(encoding="utf-8"))
            if not isinstance(data, dict) or data.get("tool") != TOOL_NAME:
                continue
            captured = parse_iso_timestamp(data.get("capturedAt"))
            manifest_mtime = manifest.stat().st_mtime_ns
        except (OSError, UnicodeDecodeError, json.JSONDecodeError, BackupError):
            continue
        managed.append((captured.timestamp(), manifest_mtime, child.name, child))
    managed.sort(key=lambda item: (item[0], item[1], item[2]))
    pruned: list[str] = []
    failed: list[str] = []
    while len(managed) > keep:
        _, _, name, child = managed[0]
        if name == protected:
            # 理论上新建备份最新；若时钟回拨导致它排最旧，也永不删除刚生成的备份。
            managed.append(managed.pop(0))
            continue
        if not is_within(child.resolve(), root_resolved) or child.resolve() == root_resolved:
            failed.append(f"{name}: outside backup root")
            managed.pop(0)
            continue
        try:
            shutil.rmtree(child)
            pruned.append(name)
            managed.pop(0)
        except OSError as error:
            failed.append(f"{name}: {error}")
            managed.pop(0)
    remaining = [item[2] for item in managed]
    return pruned, failed, remaining


def create_backup(server_dir: pathlib.Path, backup_root: pathlib.Path | None, label: str,
                  worlds: list[str] | None, retention: int, mysql_options: MysqlBackupOptions | None) -> dict[str, Any]:
    server_dir = server_dir.resolve()
    if not server_dir.is_dir():
        raise BackupError(f"server directory missing: {server_dir}")
    label = normalize_label(label)
    if retention < 1:
        raise BackupError("retention must be >= 1")
    roots = build_roots(server_dir, worlds)
    backup_root = (backup_root if backup_root is not None else server_dir / "backups" / "octant").resolve()
    for root in roots:
        source = (server_dir / root).resolve()
        if paths_overlap(backup_root, source):
            raise BackupError(f"backup root overlaps managed root {root!r}: {backup_root}")

    assert_server_stopped_for_backup(server_dir)
    backup_root.mkdir(parents=True, exist_ok=True)

    now = _dt.datetime.now().astimezone()
    stamp = now.strftime("%Y%m%d-%H%M%S")
    token = uuid.uuid4().hex[:6]
    final_name = f"{BACKUP_PREFIX}{label}-{stamp}-{token}"
    final_dir = backup_root / final_name
    temp_dir = backup_root / f".tmp-{label}-{os.getpid()}-{token}"
    if final_dir.exists() or temp_dir.exists():
        raise BackupError(f"backup target already exists: {final_name}")
    try:
        payload_root = temp_dir / PAYLOAD_NAME
        payload_root.mkdir(parents=True)
        files: list[dict[str, Any]] = []
        for root in roots:
            files.extend(copy_root_into_payload(server_dir, payload_root, root))
        files.sort(key=lambda item: item["path"])
        total_bytes = sum(int(item["bytes"]) for item in files)
        db_rel = "plugins/Octant/data/octant.db"
        db_entry = next((dict(item) for item in files if item["path"] == db_rel), None)

        mysql_entry = None
        if mysql_options is not None:
            mysql_entry = run_mysqldump(mysql_options, temp_dir / MYSQL_DUMP_NAME)

        manifest = {
            "schemaVersion": SCHEMA_VERSION,
            "tool": TOOL_NAME,
            "toolVersion": TOOL_VERSION,
            "capturedAt": now.isoformat(timespec="milliseconds"),
            "label": label,
            "roots": roots,
            "fileCount": len(files),
            "totalBytes": total_bytes,
            "db": db_entry,
            "mysql": mysql_entry,
            "files": files,
        }
        manifest_path = temp_dir / MANIFEST_NAME
        manifest_text = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
        manifest_path.write_text(manifest_text, encoding="utf-8", newline="\n")
        manifest_sha256, _ = sha256_file(manifest_path)

        self_check = verify_backup(temp_dir)
        if not self_check.ok:
            raise BackupError("self-verify failed: " + "; ".join(self_check.errors[:5]))

        os.replace(temp_dir, final_dir)
    except Exception:
        if temp_dir.exists():
            shutil.rmtree(temp_dir, ignore_errors=True)
        raise

    pruned, prune_failed, remaining = prune_backups(backup_root, retention, final_name)
    manifest_sha256, _ = sha256_file(final_dir / MANIFEST_NAME)
    return {
        "name": final_name,
        "dir": str(final_dir),
        "backupRoot": str(backup_root),
        "manifestSha256": manifest_sha256,
        "fileCount": len(files),
        "totalBytes": total_bytes,
        "roots": roots,
        "db": db_entry,
        "mysql": mysql_entry,
        "pruned": pruned,
        "pruneFailed": prune_failed,
        "remaining": remaining,
    }


# ----------------------------------------------------------------- restore


@dataclass
class MysqlRestoreOptions:
    binary: pathlib.Path
    host: str = "127.0.0.1"
    port: int = 3306
    user: str = "root"
    database: str = ""
    password: str = ""
    recreate_database: bool = False
    timeout: float = 300.0


def mysql_env(password: str) -> dict[str, str]:
    env = os.environ.copy()
    if password:
        env["MYSQL_PWD"] = password
    return env


def run_mysql_import(options: MysqlRestoreOptions, dump_path: pathlib.Path) -> None:
    if not options.binary.is_file():
        raise BackupError(f"mysql client binary missing: {options.binary}")
    if not MYSQL_DB_RE.fullmatch(options.database):
        raise BackupError(f"invalid --mysql-database: {options.database!r}")
    base = [
        str(options.binary), f"--host={options.host}", f"--port={options.port}",
        f"--user={options.user}", "--default-character-set=utf8mb4",
    ]
    env = mysql_env(options.password)
    if options.recreate_database:
        sql = f"DROP DATABASE IF EXISTS `{options.database}`; CREATE DATABASE `{options.database}` CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
        result = subprocess.run(base + ["-e", sql], capture_output=True, text=True, encoding="utf-8",
                                errors="replace", env=env, timeout=options.timeout)
        if result.returncode != 0:
            detail = ((result.stderr or "") + "\n" + (result.stdout or "")).strip()[-600:]
            raise BackupError(f"mysql drop/create database failed exit={result.returncode}: {detail}")
    with dump_path.open("rb") as stream:
        try:
            result = subprocess.run(base + [options.database], stdin=stream, capture_output=True,
                                    env=env, timeout=options.timeout)
        except (OSError, subprocess.TimeoutExpired) as error:
            raise BackupError(f"mysql import failed to run: {error}") from error
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace")[-600:]
        raise BackupError(f"mysql import failed exit={result.returncode}: {detail}")


def remove_path(path: pathlib.Path) -> None:
    if path.is_symlink() or path.is_file():
        path.unlink()
    elif path.is_dir():
        shutil.rmtree(path)


def _swap_roots(staging_root: pathlib.Path, old_root: pathlib.Path, server_dir: pathlib.Path,
                roots: list[str], replace: Callable[[pathlib.Path, pathlib.Path], None]) -> None:
    staging_root.mkdir(parents=True, exist_ok=True)
    old_root.mkdir(parents=True, exist_ok=True)
    moved_old: list[tuple[str, pathlib.Path, pathlib.Path]] = []
    moved_new: list[tuple[str, pathlib.Path]] = []
    try:
        for rel in roots:
            target = server_dir / rel
            staged = staging_root / rel
            old = old_root / rel
            old.parent.mkdir(parents=True, exist_ok=True)
            target.parent.mkdir(parents=True, exist_ok=True)
            if target.exists() or target.is_symlink():
                replace(target, old)
                moved_old.append((rel, target, old))
            replace(staged, target)
            moved_new.append((rel, target))
    except Exception as error:
        rollback_failed: list[str] = []
        for rel, target in reversed(moved_new):
            try:
                if target.exists() or target.is_symlink():
                    remove_path(target)
            except OSError as rollback_error:
                rollback_failed.append(f"{rel} remove new: {rollback_error}")
        for rel, target, old in reversed(moved_old):
            try:
                if old.exists() or old.is_symlink():
                    target.parent.mkdir(parents=True, exist_ok=True)
                    if target.exists() or target.is_symlink():
                        remove_path(target)
                    replace(old, target)
            except OSError as rollback_error:
                rollback_failed.append(f"{rel} restore old: {rollback_error}")
        if rollback_failed:
            raise BackupError(
                f"restore swap failed and rollback incomplete at {rollback_failed[:2]}; "
                f"previous files preserved under {old_root.name}: {error}") from error
        shutil.rmtree(old_root, ignore_errors=True)
        raise BackupError(f"restore swap failed; original roots rolled back: {error}") from error


def restore_backup(backup_dir: pathlib.Path, server_dir: pathlib.Path, apply: bool,
                   mysql_options: MysqlRestoreOptions | None = None, skip_mysql: bool = False,
                   mysql_binary_given: bool = False, _replace: Callable[[pathlib.Path, pathlib.Path], None] = os.replace) -> dict[str, Any]:
    """校验备份后还原；校验失败或服务端仍可连接时不动 server_dir 的任何文件。"""
    backup_dir = backup_dir.resolve()
    server_dir = server_dir.resolve()
    verified = verify_backup(backup_dir)
    if not verified.ok or verified.manifest is None:
        raise BackupError("manifest verification failed; refusing to restore. " + "; ".join(verified.errors[:20]))
    manifest = verified.manifest
    if not server_dir.is_dir():
        raise BackupError(f"server directory missing: {server_dir}")

    has_mysql = isinstance(manifest.get("mysql"), dict)
    if has_mysql and not skip_mysql and not mysql_binary_given:
        raise BackupError(
            "backup contains a MySQL dump; pass --mysql <client> --mysql-database <db> to import it, "
            "or pass --skip-mysql to restore files only")
    if has_mysql and not skip_mysql and mysql_options is None:
        raise BackupError("--mysql is required when restoring a backup with MySQL dump (or pass --skip-mysql)")
    if mysql_options is not None and has_mysql:
        if not mysql_options.database:
            raise BackupError("--mysql-database is required with --mysql restore")
        if not mysql_options.binary.is_file():
            raise BackupError(f"mysql client binary missing: {mysql_options.binary}")
        if not MYSQL_DB_RE.fullmatch(mysql_options.database):
            raise BackupError(f"invalid --mysql-database: {mysql_options.database!r}")

    running, host, port = server_port_open(server_dir)
    if running:
        raise BackupError(
            f"server appears running on {host}:{port} (server.properties): stop the server cleanly before restore; "
            "refusing to touch live files")

    summary = {
        "files": verified.file_count,
        "bytes": verified.total_bytes,
        "roots": len(manifest["roots"]),
        "manifestSha256": sha256_file(backup_dir / MANIFEST_NAME)[0],
        "mysql": "none" if not has_mysql else ("skipped" if skip_mysql else "pending"),
    }
    if not apply:
        summary["dryRun"] = True
        return summary

    token = uuid.uuid4().hex[:8]
    staging = server_dir / f".octant-restore-stage-{token}"
    old_root = server_dir / f".octant-restore-old-{token}"
    staging.mkdir(parents=True)
    swapped = False
    completed = False
    try:
        for rel in manifest["roots"]:
            source = backup_dir / PAYLOAD_NAME / rel
            destination = staging / rel
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copytree(source, destination)
        # 阶段目录逐文件复核（防御复制过程中的磁盘/IO 异常）。
        for item in manifest["files"]:
            staged_file = staging / item["path"]
            if not staged_file.is_file() or staged_file.is_symlink():
                raise BackupError(f"staged file missing at {item['path']}")
            digest, size = sha256_file(staged_file)
            if size != item["bytes"] or digest != item["sha256"]:
                raise BackupError(f"staged copy mismatch at {item['path']}")

        try:
            _swap_roots(staging, old_root, server_dir, manifest["roots"], _replace)
            swapped = True
        except BackupError:
            raise
        except Exception as error:
            raise BackupError(f"restore swap failed; original roots rolled back: {error}") from error

        if has_mysql and not skip_mysql and mysql_options is not None:
            dump_path = backup_dir / manifest["mysql"]["dump"]
            try:
                run_mysql_import(mysql_options, dump_path)
            except Exception as error:
                raise BackupError(
                    f"MySQL import failed after filesystem swap; previous files preserved at "
                    f"{old_root.name}: {error}") from error
            summary["mysql"] = "imported"
        elif has_mysql and skip_mysql:
            summary["mysql"] = "skipped"
        completed = True
    finally:
        shutil.rmtree(staging, ignore_errors=True)
        if completed and swapped and old_root.exists():
            shutil.rmtree(old_root, ignore_errors=True)
    summary["dryRun"] = False
    return summary


# ---------------------------------------------------------------------- CLI


def add_mysql_backup_args(parser: argparse.ArgumentParser) -> None:
    group = parser.add_argument_group("MySQL optional")
    group.add_argument("--mysqldump", default=None, help="mysqldump executable path (enables MySQL logical dump)")
    group.add_argument("--mysql-host", default="127.0.0.1")
    group.add_argument("--mysql-port", type=int, default=3306)
    group.add_argument("--mysql-user", default="root")
    group.add_argument("--mysql-password", default=None, help="prefer --mysql-password-env; never put on shared logs")
    group.add_argument("--mysql-password-env", default=None, help="environment variable holding MySQL password")
    group.add_argument("--mysql-database", default=None, help="MySQL database name; triggers dump when set")
    group.add_argument("--mysql-timeout", type=float, default=180.0)


def resolve_password(args: argparse.Namespace) -> str:
    if getattr(args, "mysql_password", None):
        return str(args.mysql_password)
    env_name = getattr(args, "mysql_password_env", None)
    if env_name:
        value = os.environ.get(env_name)
        if value is None:
            raise BackupError(f"--mysql-password-env {env_name!r} is not set")
        return value
    return ""


def backup_options_from_args(args: argparse.Namespace) -> MysqlBackupOptions | None:
    if getattr(args, "mysql_database", None) is None:
        if getattr(args, "mysqldump", None):
            raise BackupError("--mysqldump requires --mysql-database")
        return None
    if not getattr(args, "mysqldump", None):
        raise BackupError("--mysql-database requires --mysqldump <path>")
    database = args.mysql_database
    if not MYSQL_DB_RE.fullmatch(database):
        raise BackupError(f"invalid --mysql-database: {database!r}")
    binary = pathlib.Path(args.mysqldump)
    return MysqlBackupOptions(
        binary=binary, host=args.mysql_host, port=args.mysql_port, user=args.mysql_user,
        database=database, password=resolve_password(args), timeout=args.mysql_timeout)


def cmd_backup(args: argparse.Namespace) -> int:
    server_dir = pathlib.Path(args.server_dir)
    backup_root = pathlib.Path(args.backup_root) if args.backup_root else None
    options = backup_options_from_args(args)
    result = create_backup(server_dir, backup_root, args.label, args.world, args.retention, options)
    mysql_text = "none"
    if result["mysql"]:
        mysql_text = f"dump:{result['mysql']['bytes']}:{result['mysql']['sha256']}"
    pruned = ",".join(result["pruned"]) if result["pruned"] else "none"
    print(
        f"backup: OK name={result['name']} files={result['fileCount']} bytes={result['totalBytes']} "
        f"manifestSha256={result['manifestSha256']} mysql={mysql_text} "
        f"pruned={len(result['pruned'])} remaining={len(result['remaining'])}")
    print(f"backup-dir: {result['dir']}")
    if result["pruned"]:
        print(f"backup-pruned: {pruned}")
    if result["pruneFailed"]:
        for problem in result["pruneFailed"]:
            print(f"backup-prune-warning: {problem}", file=sys.stderr)
        return 1
    return 0


def cmd_verify(args: argparse.Namespace) -> int:
    result = verify_backup(pathlib.Path(args.backup_dir))
    if result.ok:
        print(f"verify: OK files={result.file_count} bytes={result.total_bytes}")
        return 0
    print(f"verify: FAIL errors={len(result.errors)}")
    for error in result.errors:
        print(f"  - {error}")
    return 2


def cmd_restore(args: argparse.Namespace) -> int:
    backup_dir = pathlib.Path(args.backup_dir)
    server_dir = pathlib.Path(args.server_dir)
    mysql_options = None
    mysql_binary_given = bool(args.mysql)
    if args.mysql:
        if not args.mysql_database:
            raise BackupError("--mysql requires --mysql-database")
        mysql_options = MysqlRestoreOptions(
            binary=pathlib.Path(args.mysql), host=args.mysql_host, port=args.mysql_port,
            user=args.mysql_user, database=args.mysql_database,
            password=resolve_password(args), recreate_database=args.mysql_recreate_database,
            timeout=args.mysql_timeout)
    result = restore_backup(backup_dir, server_dir, apply=args.apply, mysql_options=mysql_options,
                            skip_mysql=args.skip_mysql, mysql_binary_given=mysql_binary_given)
    if result["dryRun"]:
        print(f"restore: DRY-RUN verified files={result['files']} bytes={result['bytes']} "
              f"roots={result['roots']} manifestSha256={result['manifestSha256']} (pass --apply to restore)")
        return 0
    print(f"restore: OK files={result['files']} bytes={result['bytes']} roots={result['roots']} "
          f"manifestSha256={result['manifestSha256']} mysql={result['mysql']}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Octant explicit cold backup / verify / restore tool (offline, no auto-restart, no upload)")
    subparsers = parser.add_subparsers(dest="command", required=True)

    backup = subparsers.add_parser("backup", help="create a verified cold backup (server must be stopped)")
    backup.add_argument("--server-dir", required=True)
    backup.add_argument("--backup-root", default=None, help="default: <server-dir>/backups/octant")
    backup.add_argument("--label", default="manual")
    backup.add_argument("--world", action="append", default=None,
                        help="world directory name to include (repeatable); default: world, world_nether, world_the_end")
    backup.add_argument("--retention", type=int, default=DEFAULT_RETENTION)
    add_mysql_backup_args(backup)
    backup.set_defaults(func=cmd_backup)

    verify = subparsers.add_parser("verify", help="verify manifest and every payload file/sha256")
    verify.add_argument("backup_dir")
    verify.set_defaults(func=cmd_verify)

    restore = subparsers.add_parser("restore", help="verify then restore a backup into server dir")
    restore.add_argument("backup_dir")
    restore.add_argument("--server-dir", required=True)
    restore.add_argument("--apply", action="store_true", help="actually modify server dir (default is dry-run)")
    restore.add_argument("--skip-mysql", action="store_true",
                         help="restore files only when backup contains a MySQL dump")
    restore.add_argument("--mysql", default=None, help="mysql client executable path to import dump")
    restore.add_argument("--mysql-host", default="127.0.0.1")
    restore.add_argument("--mysql-port", type=int, default=3306)
    restore.add_argument("--mysql-user", default="root")
    restore.add_argument("--mysql-password", default=None)
    restore.add_argument("--mysql-password-env", default=None)
    restore.add_argument("--mysql-database", default=None)
    restore.add_argument("--mysql-recreate-database", action="store_true",
                         help="DROP and CREATE the target database before importing dump")
    restore.add_argument("--mysql-timeout", type=float, default=300.0)
    restore.set_defaults(func=cmd_restore)
    return parser


def main(argv: list[str] | None = None) -> int:
    configure_stdio()
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return int(args.func(args))
    except BackupError as error:
        print(f"{args.command}: FAILED: {error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print(f"{args.command}: FAILED: interrupted", file=sys.stderr)
        return 130
    except OSError as error:
        print(f"{args.command}: FAILED: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
