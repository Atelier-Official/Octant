#!/usr/bin/env python3
"""Octant 冷备自动化 / 持久化预检真实演练门禁。

读取 `tools/run-backup-drill.py` 的 `result.json`，并回到演练目录核对：
1. 四个真实服务端（Paper/Spigot × 1.21.11/26.3）初始运行、备份、破坏、篡改拒绝、
   还原、重启阶段的日志与结果字段；
2. 每个冷备目录的 manifest、payload 逐文件字节数/SHA-256、顶层布局与校验输出，
   并与当前 `dist/1.3.0` 构件哈希、当前 `tools/octant-backup.py` 哈希对齐；
3. 运行中 `/octant preflight` 只读行为（缺失备份 WARN 且不创建 backups 目录；
   还原后 fresh/latest PASS；SQLite WAL 告警与磁盘字节一致；MySQL wal=not-applicable）；
4. 真实 MySQL 8.0 隔离实例上的 mysqldump 备份、删库、缺参数拒绝、导入还原与重启；
5. Paper 1.21.11 真实保留轮转（3 次备份 retention=2 删最旧、其余可校验）；
6. 独立读取当前 SQLite 数据库验证 `probealpha/records/persist=one` 与完整性。

`--self-test` 对结果副本注入 40+ 个变异负样本，全部必须被拒绝。
"""

from __future__ import annotations

import argparse
import copy
import hashlib
import json
import pathlib
import re
import sqlite3
import sys

import verify_common as common

HEX64 = re.compile(r"^[0-9a-f]{64}$")
TIMESTAMP_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{2}:\d{2}$")
LOG_NAME_RE = re.compile(r"^[A-Za-z0-9._-]+\.log$")
PREFLIGHT_BACKUP_MARK = "state=fresh"
EXPECTED_PLATFORMS = ["paper-1.21.11", "paper-26.3", "spigot-1.21.11", "spigot-26.3"]
EXPECTED_ARTIFACTS = {
    "core121": "dist/1.3.0/Octant-1.3.0-mc1.21.jar",
    "core26": "dist/1.3.0/Octant-1.3.0-mc26.jar",
    "probeAlpha": "dist/1.3.0/dev/probe-alpha-1.3.0.jar",
    "libsZip": "dist/1.3.0/Octant-1.3.0-libs.zip",
}


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def is_hex64(value: object) -> bool:
    return isinstance(value, str) and bool(HEX64.fullmatch(value))


def is_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def is_num(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def safe_rel(value: object) -> bool:
    if not isinstance(value, str) or not value or "\\" in value or ":" in value:
        return False
    if value.startswith("/") or ".." in pathlib.PurePosixPath(value).parts:
        return False
    return True


class Context:
    def __init__(self, root: pathlib.Path, out_dir: pathlib.Path | None):
        self.root = root
        self.out_dir = out_dir
        self._logs: dict[str, str | None] = {}
        self._manifests: dict[str, dict[str, object]] = {}

    def log_text(self, name: object) -> str | None:
        if self.out_dir is None or not isinstance(name, str) or not LOG_NAME_RE.fullmatch(name):
            return None
        if name not in self._logs:
            path = self.out_dir / "logs" / name
            if path.is_file():
                self._logs[name] = path.read_text(encoding="utf-8", errors="replace")
            else:
                self._logs[name] = None
        return self._logs[name]

    def manifest_info(self, rel: object) -> dict[str, object] | None:
        if self.out_dir is None or not safe_rel(rel):
            return None
        assert isinstance(rel, str)
        if rel in self._manifests:
            return self._manifests[rel]
        directory = (self.out_dir / rel).resolve()
        try:
            directory.relative_to(self.out_dir.resolve())
        except ValueError:
            return None
        if not directory.is_dir():
            return None
        manifest_path = directory / "manifest.json"
        payload = directory / "payload"
        info: dict[str, object] = {"dir": directory, "manifestPath": manifest_path,
                                   "payload": payload, "manifest": None, "manifestSha": None,
                                   "files": {}, "topLevel": [], "exists": True}
        if manifest_path.is_file():
            info["manifestSha"] = sha256_file(manifest_path)
            try:
                info["manifest"] = json.loads(manifest_path.read_text(encoding="utf-8"))
            except ValueError:
                info["manifest"] = None
        if payload.is_dir():
            files: dict[str, tuple[int, str]] = {}
            for path in sorted(payload.rglob("*")):
                if path.is_file() and not path.is_symlink():
                    rel_path = path.relative_to(payload).as_posix()
                    files[rel_path] = (path.stat().st_size, sha256_file(path))
            info["files"] = files
        info["topLevel"] = sorted(entry.name for entry in directory.iterdir())
        self._manifests[rel] = info
        return info


class Validator:
    def __init__(self, context: Context):
        self.context = context
        self.failures: list[str] = []
        self.checks = 0

    def check(self, condition: bool, message: str) -> bool:
        self.checks += 1
        if not condition:
            self.failures.append(message)
        return bool(condition)

    def eq(self, actual: object, expected: object, message: str) -> bool:
        return self.check(actual == expected, f"{message}: expected {expected!r}, got {actual!r}")

    def section(self, data: object, message: str) -> dict:
        if not isinstance(data, dict):
            self.check(False, f"{message} is not an object")
            return {}
        return data

    def array(self, data: object, message: str) -> list:
        if not isinstance(data, list):
            self.check(False, f"{message} is not an array")
            return []
        return data

    def log_contains(self, name: object, needle: object, label: str) -> bool:
        if self.context.out_dir is None:
            return True
        text = self.context.log_text(name)
        ok = isinstance(text, str) and isinstance(needle, str) and needle in text
        return self.check(ok, f"{label}: log {name!r} contains {str(needle)[:90]!r}")

    def log_exists(self, name: object, label: str) -> str:
        if not isinstance(name, str) or not LOG_NAME_RE.fullmatch(name):
            self.check(False, f"{label}: invalid log name {name!r}")
            return ""
        if self.context.out_dir is not None:
            text = self.context.log_text(name)
            self.check(text is not None, f"{label}: log missing logs/{name}")
            return text or ""
        return ""


def check_startup(v: Validator, startup: object, expected_log: str, label: str) -> str:
    s = v.section(startup, f"{label} startup")
    v.eq(s.get("log"), expected_log, f"{label} startup log name")
    v.check(is_num(s.get("wallSec")) and s["wallSec"] > 0, f"{label} startup wallSec > 0")
    v.check(is_num(s.get("reportedSec")) and s["reportedSec"] > 0, f"{label} startup reportedSec > 0")
    if is_num(s.get("wallSec")) and is_num(s.get("reportedSec")):
        v.check(s["wallSec"] + 0.01 >= s["reportedSec"], f"{label} startup wallSec >= reportedSec")
    done = s.get("doneLine")
    if v.check(isinstance(done, str) and "Done (" in done, f"{label} doneLine present"):
        if is_num(s.get("reportedSec")):
            v.check(f"Done ({s['reportedSec']:.3f}s)" in str(done), f"{label} doneLine matches reportedSec")
        v.log_contains(expected_log, done, f"{label} doneLine")
    text = v.log_exists(expected_log, label)
    if isinstance(text, str) and text:
        v.check("Octant ready:" in text, f"{label}: log records Octant ready")
    return text


def check_doctor(v: Validator, doctor: object, log_name: object, label: str) -> None:
    d = v.section(doctor, f"{label} doctor")
    v.eq(d.get("verdict"), "PASS", f"{label} doctor verdict")
    v.eq(d.get("passes"), 9, f"{label} doctor passes")
    v.eq(d.get("warns"), 0, f"{label} doctor warns")
    v.eq(d.get("fails"), 0, f"{label} doctor fails")
    raw = d.get("raw")
    v.check(isinstance(raw, str) and "Octant doctor" in raw and "verdict=PASS" in raw, f"{label} doctor raw")
    v.log_contains(log_name, raw, f"{label} doctor")


def check_data_probe(v: Validator, probe: object, expect_previous: str, log_name: object, label: str) -> None:
    p = v.section(probe, f"{label} dataProbe")
    v.eq(p.get("previous"), expect_previous, f"{label} dataProbe previous")
    v.eq(p.get("found"), "one", f"{label} dataProbe found")
    v.eq(p.get("deleted"), True, f"{label} dataProbe deleted")
    v.eq(p.get("afterDelete"), "<missing>", f"{label} dataProbe afterDelete")
    v.check(is_int(p.get("list")) and p["list"] >= 1, f"{label} dataProbe list >= 1")
    v.log_contains(log_name, p.get("raw"), f"{label} dataProbe")


def check_preflight(v: Validator, preflight: object, log_name: object, label: str,
                    expect_backup: str, backup_name: str | None,
                    wal_mode: str, wal_bytes: int | None) -> None:
    p = v.section(preflight, f"{label} preflight")
    header = v.section(p.get("header"), f"{label} preflight.header")
    raw = header.get("raw")
    match = re.search(r"Octant preflight.*PASS=(\d+)\s+WARN=(\d+)\s+FAIL=(\d+).*verdict=(PASS|WARN|FAIL)",
                      raw) if isinstance(raw, str) else None
    if v.check(match is not None, f"{label} preflight header parseable"):
        assert match is not None
        v.eq(header.get("verdict"), match.group(4), f"{label} preflight verdict matches raw")
        v.eq(header.get("passes"), int(match.group(1)), f"{label} preflight passes matches raw")
        v.eq(header.get("warns"), int(match.group(2)), f"{label} preflight warns matches raw")
        v.eq(header.get("fails"), int(match.group(3)), f"{label} preflight fails matches raw")
    v.log_contains(log_name, raw, f"{label} preflight header")
    checks = v.section(p.get("checks"), f"{label} preflight.checks")
    v.eq(sorted(checks.keys()), ["backup", "disk", "folder", "wal"], f"{label} preflight check ids")
    levels: list[str] = []
    for cid in ("folder", "disk", "wal", "backup"):
        item = v.section(checks.get(cid), f"{label} preflight {cid}")
        level = item.get("level")
        v.check(level in ("PASS", "WARN", "FAIL"), f"{label} preflight {cid} level valid")
        if isinstance(level, str):
            levels.append(level)
        v.check(isinstance(item.get("detail"), str) and len(str(item.get("detail"))) > 0,
                f"{label} preflight {cid} detail non-empty")
    folder = v.section(checks.get("folder"), f"{label} preflight folder")
    v.eq(folder.get("level"), "PASS", f"{label} preflight folder PASS")
    disk = v.section(checks.get("disk"), f"{label} preflight disk")
    v.check(disk.get("level") in ("PASS", "WARN"), f"{label} preflight disk PASS/WARN")
    if disk.get("level") == "PASS":
        v.check("minMiB=64" in str(disk.get("detail")), f"{label} preflight disk PASS detail")
    backup = v.section(checks.get("backup"), f"{label} preflight backup")
    backup_detail = str(backup.get("detail"))
    if expect_backup == "missing":
        v.eq(backup.get("level"), "WARN", f"{label} preflight backup WARN")
        v.check("state=missing" in backup_detail, f"{label} preflight backup state=missing")
    else:
        v.eq(backup.get("level"), "PASS", f"{label} preflight backup PASS")
        v.check("state=fresh" in backup_detail and "max-age-hours=168" in backup_detail,
                f"{label} preflight backup fresh detail")
        if backup_name is not None:
            v.check(f"latest={backup_name}" in backup_detail, f"{label} preflight backup latest name")
        v.check(bool(re.search(r"age-hours=\d+(?:\.\d+)?", backup_detail)), f"{label} preflight backup age-hours")
        v.log_contains(log_name, PREFLIGHT_BACKUP_MARK, f"{label} preflight fresh logged")
    wal = v.section(checks.get("wal"), f"{label} preflight wal")
    wal_detail = str(wal.get("detail"))
    if wal_mode == "mysql":
        v.eq(wal.get("level"), "PASS", f"{label} preflight wal mysql PASS")
        v.check("storage=mysql" in wal_detail and "wal=not-applicable" in wal_detail,
                f"{label} preflight wal mysql detail")
    else:
        v.check(wal.get("level") in ("PASS", "WARN"), f"{label} preflight wal sqlite level")
        if wal.get("level") == "PASS":
            v.check("storage=sqlite" in wal_detail and "wal-bytes=0" in wal_detail
                    and "state=clean" in wal_detail, f"{label} preflight wal clean detail")
            if wal_bytes is not None:
                v.eq(wal_bytes, 0, f"{label} preflight wal clean disk bytes")
        else:
            v.check("state=residual" in wal_detail and "wal-bytes=" in wal_detail,
                    f"{label} preflight wal residual detail")
            match_bytes = re.search(r"wal-bytes=(\d+)", wal_detail)
            v.check(match_bytes is not None, f"{label} preflight wal residual bytes present")
            if match_bytes is not None and wal_bytes is not None:
                v.check(int(match_bytes.group(1)) > 0 and wal_bytes > 0,
                        f"{label} preflight wal residual positive bytes")
                v.eq(int(match_bytes.group(1)), wal_bytes, f"{label} preflight wal bytes match disk")
    derived = "FAIL" if "FAIL" in levels else ("WARN" if "WARN" in levels else "PASS")
    v.eq(header.get("verdict"), derived, f"{label} preflight verdict derived from checks")
    counts = {"PASS": levels.count("PASS"), "WARN": levels.count("WARN"), "FAIL": levels.count("FAIL")}
    v.eq(header.get("passes"), counts["PASS"], f"{label} preflight passes count")
    v.eq(header.get("warns"), counts["WARN"], f"{label} preflight warns count")
    v.eq(header.get("fails"), counts["FAIL"], f"{label} preflight fails count")


def check_manifest(v: Validator, info: object, backup_rel: object, label: str,
                   expect_mysql: bool = False, expected_label: str | None = None) -> dict[str, object]:
    block = v.section(info, f"{label}.backup")
    rel = backup_rel if backup_rel is not None else block.get("rel")
    v.check(safe_rel(rel), f"{label} backup rel safe: {rel!r}")
    v.eq(block.get("rel"), rel, f"{label} backup.rel consistent")
    manifest_info = v.context.manifest_info(rel) if v.context.out_dir is not None else None
    manifest = None
    if v.context.out_dir is not None:
        if v.check(manifest_info is not None and manifest_info.get("exists") is True, f"{label} backup dir exists"):
            assert manifest_info is not None
            manifest = manifest_info.get("manifest")
            v.check(isinstance(manifest, dict), f"{label} manifest JSON object")
            v.check(manifest_info.get("manifestPath", pathlib.Path()).is_file(), f"{label} manifest.json exists")
            v.eq(manifest_info.get("manifestSha"), block.get("manifestSha256"), f"{label} manifest sha vs file")
            actual_files = manifest_info.get("files")
            actual_top = manifest_info.get("topLevel")
        else:
            actual_files = {}
            actual_top = []
    else:
        actual_files = {}
        actual_top = []
    fields = v.section(block.get("fields"), f"{label} backup fields")
    verify_fields = v.section(block.get("verifyFields"), f"{label} backup verifyFields")
    name = block.get("name")
    v.check(isinstance(name, str) and name.startswith("octant-backup-"), f"{label} backup name prefix")
    if isinstance(name, str) and safe_rel(rel):
        v.eq(pathlib.PurePosixPath(str(rel)).name, name, f"{label} backup rel basename == name")
    v.eq(fields.get("name"), name, f"{label} backup output name")
    v.check(is_hex64(block.get("manifestSha256")), f"{label} backup manifestSha256 hex")
    v.eq(fields.get("manifestSha256"), block.get("manifestSha256"), f"{label} backup output manifestSha256")
    v.eq(block.get("schemaVersion"), 1, f"{label} backup schemaVersion")
    v.eq(block.get("manifestTool"), "octant-backup", f"{label} backup manifest tool")
    v.eq(block.get("manifestToolVersion"), "1.3.0", f"{label} backup manifest toolVersion")
    v.check(isinstance(block.get("capturedAt"), str) and bool(TIMESTAMP_RE.fullmatch(str(block.get("capturedAt")))),
            f"{label} backup capturedAt format")
    if expected_label is not None:
        v.eq(block.get("label"), expected_label, f"{label} backup label")
        if isinstance(name, str) and isinstance(expected_label, str):
            v.check(name.startswith(f"octant-backup-{expected_label}-"), f"{label} backup name has label")
    v.eq(block.get("sourceUnchanged"), True, f"{label} backup source unchanged")
    v.check(is_int(block.get("sourceSnapshotFiles")) and block["sourceSnapshotFiles"] > 0,
            f"{label} backup source snapshot files > 0")
    v.eq(block.get("tempLeftovers"), [], f"{label} backup no temp leftovers")
    v.check(isinstance(block.get("output"), str) and f"backup: OK name={name}" in str(block.get("output")),
            f"{label} backup output line")
    v.eq(block.get("verifyFields", {}).get("ok"), True, f"{label} backup verify ok")
    v.check(isinstance(block.get("verifyOutput"), str) and str(block.get("verifyOutput")).startswith("verify: OK files="),
            f"{label} backup verify output prefix")
    v.check(is_num(block.get("elapsedSec")) and block["elapsedSec"] >= 0, f"{label} backup elapsedSec")
    if manifest is not None and isinstance(manifest, dict):
        m = v.section(manifest, f"{label} manifest")
        v.eq(m.get("schemaVersion"), 1, f"{label} manifest schemaVersion")
        v.eq(m.get("tool"), "octant-backup", f"{label} manifest tool")
        v.eq(m.get("toolVersion"), "1.3.0", f"{label} manifest toolVersion")
        v.eq(m.get("label"), block.get("label"), f"{label} manifest label")
        v.check(isinstance(m.get("capturedAt"), str) and bool(TIMESTAMP_RE.fullmatch(str(m.get("capturedAt")))),
                f"{label} manifest capturedAt")
        v.eq(m.get("capturedAt"), block.get("capturedAt"), f"{label} manifest capturedAt matches")
        roots = v.array(m.get("roots"), f"{label} manifest roots")
        v.eq(roots, block.get("roots"), f"{label} manifest roots match record")
        v.check("plugins/Octant" in roots and "world" in roots, f"{label} manifest roots contain plugin+world")
        v.eq(len(roots), len(set(roots)), f"{label} manifest roots unique")
        files = v.array(m.get("files"), f"{label} manifest files")
        paths = [item.get("path") if isinstance(item, dict) else None for item in files]
        v.eq(paths, sorted(paths), f"{label} manifest files sorted")
        v.eq(len(paths), len(set(paths)), f"{label} manifest files unique")
        v.check(all(safe_rel(item) for item in paths), f"{label} manifest paths safe relative")
        expect_files: dict[str, tuple[int, str]] = {}
        total = 0
        for index, item in enumerate(files):
            entry = v.section(item, f"{label} manifest files[{index}]")
            path = entry.get("path")
            size = entry.get("bytes")
            digest = entry.get("sha256")
            if isinstance(path, str) and is_int(size) and size >= 0 and is_hex64(digest):
                expect_files[path] = (int(size), str(digest))
                total += int(size)
            else:
                v.check(False, f"{label} manifest files[{index}] fields invalid")
        v.eq(len(expect_files), len(files), f"{label} manifest file entries valid")
        v.eq(m.get("fileCount"), len(files), f"{label} manifest fileCount == len(files)")
        v.eq(m.get("totalBytes"), total, f"{label} manifest totalBytes == sum(files)")
        v.eq(block.get("fileCount"), len(files), f"{label} record fileCount")
        v.eq(block.get("totalBytes"), total, f"{label} record totalBytes")
        v.eq(fields.get("files"), len(files), f"{label} output files")
        v.eq(fields.get("bytes"), total, f"{label} output bytes")
        v.eq(verify_fields.get("files"), len(files), f"{label} verify files")
        v.eq(verify_fields.get("bytes"), total, f"{label} verify bytes")
        if v.context.out_dir is not None:
            v.eq(actual_files, expect_files, f"{label} manifest payload files exact")
            allowed_top = {"manifest.json", "payload"}
            if expect_mysql:
                allowed_top.add("mysql-dump.sql")
            v.eq(sorted(str(x) for x in actual_top), sorted(allowed_top), f"{label} backup top-level allowed")
            v.eq(sorted(str(x) for x in block.get("topLevel", [])), sorted(allowed_top), f"{label} record topLevel")
        db_entry = m.get("db")
        if expect_mysql:
            v.check(db_entry is None, f"{label} manifest db entry null for mysql")
            v.check(block.get("dbEntry") is None, f"{label} record dbEntry null for mysql")
            v.check("plugins/Octant/data/octant.db" not in expect_files,
                    f"{label} mysql backup has no sqlite db file")
        else:
            v.check(isinstance(db_entry, dict), f"{label} manifest db entry object")
            if isinstance(db_entry, dict):
                v.eq(db_entry.get("path"), "plugins/Octant/data/octant.db", f"{label} db entry path")
                v.check(is_hex64(db_entry.get("sha256")) and is_int(db_entry.get("bytes")) and db_entry["bytes"] > 0,
                        f"{label} db entry hash/bytes")
                v.eq(block.get("dbEntry"), db_entry, f"{label} db entry recorded")
                v.check("plugins/Octant/data/octant.db" in expect_files, f"{label} db file present in manifest")
        if not expect_mysql:
            v.eq(m.get("mysql"), None, f"{label} manifest mysql null for sqlite")
            v.eq(block.get("mysqlEntry"), None, f"{label} record mysqlEntry null")
        else:
            mysql_entry = v.section(m.get("mysql"), f"{label} manifest mysql")
            v.eq(mysql_entry.get("dump"), "mysql-dump.sql", f"{label} manifest mysql dump name")
            v.eq(mysql_entry.get("database"), "octant_drill15", f"{label} manifest mysql database")
            v.eq(mysql_entry.get("singleTransaction"), True, f"{label} manifest mysql singleTransaction")
            v.check(is_hex64(mysql_entry.get("sha256")) and is_int(mysql_entry.get("bytes"))
                    and mysql_entry["bytes"] > 0, f"{label} manifest mysql bytes/sha")
            v.eq(block.get("manifestMysql"), mysql_entry, f"{label} record manifestMysql")
            rec_mysql = v.section(block.get("mysqlEntry"), f"{label} record mysqlEntry")
            v.eq(rec_mysql.get("sha256"), mysql_entry.get("sha256"), f"{label} record mysql sha")
            v.eq(rec_mysql.get("bytes"), mysql_entry.get("bytes"), f"{label} record mysql bytes")
            v.eq(rec_mysql.get("database"), "octant_drill15", f"{label} record mysql database")
            v.eq(rec_mysql.get("singleTransaction"), True, f"{label} record mysql singleTransaction")
            v.eq(rec_mysql.get("dump"), "mysql-dump.sql", f"{label} record mysql dump name")
            v.eq(fields.get("mysql"), f"dump:{mysql_entry.get('bytes')}:{mysql_entry.get('sha256')}",
                 f"{label} output mysql field")
            if v.context.out_dir is not None and safe_rel(rel):
                dump_path = v.context.out_dir / str(rel) / "mysql-dump.sql"
                if v.check(dump_path.is_file(), f"{label} mysql dump file exists"):
                    v.eq(dump_path.stat().st_size, mysql_entry.get("bytes"), f"{label} mysql dump size on disk")
                    v.eq(sha256_file(dump_path), mysql_entry.get("sha256"), f"{label} mysql dump sha on disk")
                    text = dump_path.read_text(encoding="utf-8", errors="replace")
                    v.check("CREATE TABLE `octant_schema`" in text, f"{label} mysql dump schema DDL")
                    v.check("CREATE TABLE `octant_entries`" in text, f"{label} mysql dump entries DDL")
                    v.check("INSERT INTO `octant_entries`" in text, f"{label} mysql dump entries INSERT")
                    v.check("probealpha" in text and "persist" in text and "'one'" in text,
                            f"{label} mysql dump contains probe row")
    return block


def check_tamper(v: Validator, tamper: object, backup_block: dict, label: str) -> None:
    t = v.section(tamper, f"{label}.tamper")
    v.eq(t.get("tamperDir"), f"{label}-tampered", f"{label} tamper dir name")
    v.eq(t.get("tamperedRel"), "payload/world/level.dat", f"{label} tampered rel")
    v.eq(t.get("verifyExit"), 2, f"{label} tampered verify exit")
    v.check(isinstance(t.get("verifyStdout"), str)
            and str(t.get("verifyStdout")).startswith("verify: FAIL errors=1"),
            f"{label} tampered verify FAIL errors=1")
    v.check("sha256 mismatch at world/level.dat expected=" in str(t.get("verifyStdout")),
            f"{label} tampered verify localized stdout")
    v.eq(t.get("verifyLocalized"), True, f"{label} tampered verifyLocalized")
    v.eq(t.get("restoreExit"), 1, f"{label} tampered restore exit")
    v.eq(t.get("restoreRefused"), True, f"{label} tampered restoreRefused")
    v.eq(t.get("restoreLocalized"), True, f"{label} tampered restoreLocalized")
    v.eq(t.get("targetUnchanged"), True, f"{label} tampered restore targetUnchanged")
    v.check("manifest verification failed; refusing to restore" in str(t.get("restoreStderr")),
            f"{label} tampered restore stderr refusal")
    v.check("sha256 mismatch at world/level.dat" in str(t.get("restoreStderr")),
            f"{label} tampered restore stderr localized")
    v.check(is_hex64(t.get("destroyedDigest")), f"{label} destroyedDigest hex")
    if v.context.out_dir is not None:
        tamper_dir = v.context.out_dir / "tamper" / f"{label}-tampered"
        if v.check(tamper_dir.is_dir(), f"{label} tamper artifact dir exists"):
            manifest_path = tamper_dir / "manifest.json"
            level = tamper_dir / "payload" / "world" / "level.dat"
            if v.check(manifest_path.is_file() and level.is_file(), f"{label} tamper manifest+level present"):
                manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
                entry = next((item for item in manifest.get("files", [])
                              if item.get("path") == "world/level.dat"), None)
                if v.check(isinstance(entry, dict), f"{label} tamper manifest level entry present"):
                    v.check(sha256_file(level) != entry.get("sha256"),
                            f"{label} tampered level.dat hash actually differs from manifest")
                    v.eq(level.stat().st_size, entry.get("bytes"), f"{label} tampered level.dat size unchanged")


def check_destroy(v: Validator, destroyed: object, backup_block: dict, label: str) -> None:
    d = v.section(destroyed, f"{label}.destroyed")
    roots = backup_block.get("roots") if isinstance(backup_block.get("roots"), list) else []
    removed = d.get("removedRoots")
    v.check(isinstance(removed, list) and sorted(removed) == sorted(roots), f"{label} destroyed roots match manifest roots")
    strays = v.array(d.get("strays"), f"{label} destroyed strays")
    v.eq(len(strays), len(roots), f"{label} destroyed stray count == roots")
    v.check("plugins/Octant/stray-after-destroy.txt" in strays, f"{label} destroyed plugin stray")
    v.eq(d.get("dbGone"), True, f"{label} destroyed dbGone")
    v.eq(d.get("levelGone"), True, f"{label} destroyed levelGone")
    v.eq(d.get("nonManagedMarker"), "plugins/OtherPlugin/keep.txt", f"{label} destroyed nonManagedMarker")


def check_restore(v: Validator, restore: object, backup_block: dict, label: str,
                  expect_mysql: str, mysql_dump: bool) -> None:
    r = v.section(restore, f"{label}.restore")
    v.eq(r.get("dryRunExit"), 0, f"{label} restore dry-run exit")
    dry = str(r.get("dryRunOutput"))
    v.check(dry.startswith("restore: DRY-RUN verified files="), f"{label} restore dry-run output prefix")
    v.eq(r.get("dryRunTargetUnchanged"), True, f"{label} restore dry-run target unchanged")
    dry_fields = v.section(r.get("dryRunFields"), f"{label} restore dryRunFields")
    v.eq(dry_fields.get("kind"), "DRY-RUN", f"{label} dryRunFields kind")
    v.eq(dry_fields.get("files"), backup_block.get("fileCount"), f"{label} dryRunFiles == manifest fileCount")
    v.eq(dry_fields.get("bytes"), backup_block.get("totalBytes"), f"{label} dryRunBytes == manifest totalBytes")
    roots = backup_block.get("roots") if isinstance(backup_block.get("roots"), list) else []
    v.eq(dry_fields.get("roots"), len(roots), f"{label} dryRunRoots == len(roots)")
    if mysql_dump:
        refused = v.section(r.get("refusedWithoutFlags"), f"{label} restore refusedWithoutFlags")
        v.eq(refused.get("exitCode"), 1, f"{label} restore no-flags exit")
        v.eq(refused.get("messagePresent"), True, f"{label} restore no-flags message")
        v.eq(refused.get("targetUnchanged"), True, f"{label} restore no-flags target unchanged")
        v.check("backup contains a MySQL dump" in str(refused.get("stderr")), f"{label} restore no-flags stderr")
    else:
        v.check("refusedWithoutFlags" not in r, f"{label} sqlite restore has no mysql-refusal block")
    v.eq(r.get("applyExit"), 0, f"{label} restore apply exit")
    apply_text = str(r.get("applyOutput"))
    v.check(apply_text.startswith("restore: OK files="), f"{label} restore apply output prefix")
    apply_fields = v.section(r.get("applyFields"), f"{label} restore applyFields")
    v.eq(apply_fields.get("kind"), "OK", f"{label} restore apply kind")
    v.eq(apply_fields.get("files"), backup_block.get("fileCount"), f"{label} restore apply files")
    v.eq(apply_fields.get("bytes"), backup_block.get("totalBytes"), f"{label} restore apply bytes")
    v.eq(apply_fields.get("mysqlValue"), expect_mysql, f"{label} restore apply mysql mode")
    v.eq(r.get("mysqlMode"), expect_mysql, f"{label} restore mysqlMode")
    v.eq(r.get("filesExact"), True, f"{label} restore filesExact")
    v.eq(r.get("restoredFiles"), backup_block.get("fileCount"), f"{label} restore restoredFiles")
    v.eq(r.get("expectedFiles"), backup_block.get("fileCount"), f"{label} restore expectedFiles")
    v.eq(r.get("extrasRemoved"), True, f"{label} restore extrasRemoved")
    v.eq(r.get("nonManagedPreserved"), True, f"{label} restore nonManagedPreserved")
    v.eq(r.get("leftovers"), [], f"{label} restore leftovers")


def check_sqlite_db(v: Validator, out_dir: pathlib.Path, work_rel: str, label: str) -> None:
    db = out_dir / work_rel / "plugins" / "Octant" / "data" / "octant.db"
    if not v.check(db.is_file(), f"{label} sqlite db exists at end"):
        return
    db_uri = db.resolve().as_posix()
    try:
        connection = sqlite3.connect(f"file:{db_uri}?mode=ro", uri=True, timeout=5)
    except sqlite3.Error as error:
        v.check(False, f"{label} sqlite open failed: {error}")
        return
    try:
        integrity = connection.execute("PRAGMA integrity_check").fetchone()[0]
        v.eq(integrity, "ok", f"{label} sqlite integrity_check")
        version = connection.execute("SELECT version FROM octant_schema ORDER BY version DESC LIMIT 1").fetchone()
        v.check(version is not None and version[0] == 1, f"{label} sqlite schema version 1")
        row = connection.execute(
            "SELECT payload FROM octant_entries WHERE domain='probealpha' AND repository='records' AND entry_id='persist'"
        ).fetchone()
        v.check(row is not None and row[0] == "one", f"{label} sqlite probealpha persist=one")
    except sqlite3.Error as error:
        v.check(False, f"{label} sqlite query failed: {error}")
    finally:
        connection.close()


def check_retention(v: Validator, retention: object, out_dir: pathlib.Path | None) -> None:
    r = v.section(retention, "paper-1.21.11.retention")
    runs = v.array(r.get("runs"), "retention runs")
    v.eq(len(runs), 3, "retention run count")
    names: list[str] = []
    for index, run_obj in enumerate(runs):
        run = v.section(run_obj, f"retention run[{index}]")
        label = f"ret{index + 1}"
        v.eq(run.get("label"), label, f"retention run[{index}] label")
        name = run.get("name")
        names.append(str(name))
        v.check(isinstance(name, str) and str(name).startswith(f"octant-backup-{label}-"),
                f"retention run[{index}] name prefix")
        fields = v.section(run.get("fields"), f"retention run[{index}] fields")
        v.eq(fields.get("name"), name, f"retention run[{index}] name matches")
        v.check(isinstance(run.get("output"), str) and f"backup: OK name={name}" in str(run.get("output")),
                f"retention run[{index}] output")
        v.check(is_num(run.get("elapsedSec")) and run["elapsedSec"] >= 0, f"retention run[{index}] elapsedSec")
    v.eq(r.get("names"), names, "retention names list")
    if len(runs) >= 3:
        last_fields = v.section(v.section(runs[2], "retention run[2]").get("fields"), "retention run[2] fields")
        v.eq(last_fields.get("pruned"), 1, "retention last run pruned=1")
        v.eq(last_fields.get("remaining"), 2, "retention last run remaining=2")
    else:
        v.check(False, "retention run count >= 3 for last run fields")
    v.eq(r.get("prunedCount"), 1, "retention prunedCount")
    v.eq(r.get("remaining"), 2, "retention remaining")
    v.eq(r.get("oldestName"), names[0] if names else None, "retention oldestName")
    v.eq(r.get("oldestRemoved"), True, "retention oldestRemoved")
    v.check(isinstance(r.get("prunedLine"), str) and names and names[0] in str(r.get("prunedLine")),
            "retention prunedLine contains oldest")
    v.eq(r.get("verifyOk"), True, "retention verifyOk")
    verified = v.array(r.get("remainingVerified"), "retention remainingVerified")
    v.eq(len(verified), 2, "retention remainingVerified count")
    v.eq([item.get("name") if isinstance(item, dict) else None for item in verified],
         names[1:] if len(names) >= 3 else [], "retention remainingVerified names")
    for index, item_obj in enumerate(verified):
        item = v.section(item_obj, f"retention remainingVerified[{index}]")
        v.check(isinstance(item.get("output"), str) and str(item.get("output")).startswith("verify: OK files="),
                f"retention remainingVerified[{index}] output")
        f = v.section(item.get("fields"), f"retention remainingVerified[{index}] fields")
        v.eq(f.get("ok"), True, f"retention remainingVerified[{index}] ok")
        if out_dir is not None:
            backup_dir = out_dir / "retention-root" / str(item.get("name"))
            if v.check(backup_dir.is_dir(), f"retention remainingVerified[{index}] dir exists"):
                v.check((backup_dir / "manifest.json").is_file(), f"retention remainingVerified[{index}] manifest exists")
    if out_dir is not None and names:
        root = out_dir / "retention-root"
        v.check(not (root / names[0]).exists(), "retention oldest dir actually removed")
        for name in names[1:]:
            v.check((root / name).is_dir(), f"retention remaining dir exists: {name}")
        v.check(not any(p.name.startswith(".tmp-") for p in root.iterdir()) if root.is_dir() else False,
                "retention root has no temp leftovers")
        v.eq(r.get("backupRootRel"), "retention-root", "retention backupRootRel")


def check_platform(v: Validator, key: str, data: object, out_dir: pathlib.Path | None) -> None:
    p = v.section(data, f"platform {key}")
    v.eq(p.get("platform"), key, f"{key} platform field")
    v.eq(p.get("spigot"), key.startswith("spigot"), f"{key} spigot flag")
    v.check(is_int(p.get("port")) and 1024 <= int(p["port"]) <= 65535 and p["port"] != 3318,
            f"{key} server port valid/non-mysql")
    startup = v.section(p.get("startup"), f"{key}.startup")
    initial_log = f"{key}-initial.log"
    restored_log = f"{key}-restored.log"
    check_startup(v, startup.get("initial"), initial_log, f"{key}.initial")
    check_startup(v, startup.get("restored"), restored_log, f"{key}.restored")

    initial = v.section(p.get("initial"), f"{key}.initial")
    storage = initial.get("storageLine")
    v.check(isinstance(storage, str) and "Data storage ready: sqlite" in storage, f"{key} initial sqlite storage line")
    v.log_contains(initial_log, storage, f"{key} initial storage line in log")
    check_data_probe(v, initial.get("dataProbe"), "<missing>", initial_log, f"{key}.initial")
    check_doctor(v, initial.get("doctor"), initial_log, f"{key}.initial")
    check_preflight(v, initial.get("preflight"), initial_log, f"{key}.initial", "missing", None,
                    "sqlite", initial.get("walBytesAtPreflight"))
    v.eq(initial.get("preflightBackupMissing"), True, f"{key} initial preflightBackupMissing")
    v.eq(initial.get("preflightCreatedBackupsDir"), False, f"{key} initial preflightCreatedBackupsDir")
    flush = v.section(initial.get("flush"), f"{key}.initial flush")
    v.eq(flush.get("dataOk"), True, f"{key} initial flush dataOk")
    v.check(isinstance(flush.get("raw"), str) and "flush: data=ok" in str(flush.get("raw")), f"{key} initial flush raw")
    v.log_contains(initial_log, flush.get("raw"), f"{key} initial flush in log")
    stop = v.section(initial.get("stop"), f"{key}.initial stop")
    v.eq(stop.get("exitCode"), 0, f"{key} initial stop exit")
    v.eq(stop.get("killed"), False, f"{key} initial stop killed")
    v.eq(initial.get("walAfterStopBytes"), 0, f"{key} initial wal checkpointed zero")
    db_file = v.section(initial.get("dbFile"), f"{key}.initial dbFile")
    v.check(is_int(db_file.get("bytes")) and db_file["bytes"] > 0 and is_hex64(db_file.get("sha256")),
            f"{key} initial dbFile size/hash")

    backup_block = check_manifest(v, p.get("backup"), None, key, expect_mysql=False,
                                  expected_label=key.split("-")[0] + key.split("-")[1])
    db_entry = v.section(backup_block.get("dbEntry"), f"{key} dbEntry")
    v.check(is_hex64(db_entry.get("sha256")) and is_int(db_entry.get("bytes")) and db_entry["bytes"] > 0,
            f"{key} backup dbEntry valid")
    check_destroy(v, p.get("destroyed"), backup_block, key)
    check_tamper(v, p.get("tamper"), backup_block, key)
    check_restore(v, p.get("restore"), backup_block, key, "none", False)

    post = v.section(p.get("postRestore"), f"{key}.postRestore")
    startup2 = v.section(p.get("startup"), f"{key}.startup")
    check_startup(v, startup2.get("restored"), restored_log, f"{key}.restored")
    storage2 = post.get("storageLine")
    v.check(isinstance(storage2, str) and "Data storage ready: sqlite" in storage2,
            f"{key} post-restore sqlite storage line")
    v.log_contains(restored_log, storage2, f"{key} post-restore storage line in log")
    check_data_probe(v, post.get("dataProbe"), "one", restored_log, f"{key}.postRestore")
    check_doctor(v, post.get("doctor"), restored_log, f"{key}.postRestore")
    check_preflight(v, post.get("preflight"), restored_log, f"{key}.postRestore", "fresh",
                    backup_block.get("name"), "sqlite", post.get("preflightWalBytesAtCheck"))
    flush2 = v.section(post.get("flush"), f"{key}.postRestore flush")
    v.eq(flush2.get("dataOk"), True, f"{key} post-restore flush dataOk")
    v.log_contains(restored_log, flush2.get("raw"), f"{key} post-restore flush in log")
    stop2 = v.section(post.get("stop"), f"{key}.postRestore stop")
    v.eq(stop2.get("exitCode"), 0, f"{key} post-restore stop exit")
    v.eq(stop2.get("killed"), False, f"{key} post-restore stop killed")
    v.eq(post.get("walAfterStopBytes"), 0, f"{key} post-restore wal checkpointed zero")
    db_file2 = v.section(post.get("dbFile"), f"{key}.postRestore dbFile")
    v.check(is_int(db_file2.get("bytes")) and db_file2["bytes"] > 0 and is_hex64(db_file2.get("sha256")),
            f"{key} post-restore dbFile size/hash")
    if out_dir is not None:
        db2 = out_dir / "work" / key / "plugins" / "Octant" / "data" / "octant.db"
        if v.check(db2.is_file(), f"{key} post-restore db exists on disk"):
            v.eq(db_file2.get("bytes"), db2.stat().st_size, f"{key} post-restore dbFile bytes == disk")
            v.eq(db_file2.get("sha256"), sha256_file(db2), f"{key} post-restore dbFile sha == disk")
        check_sqlite_db(v, out_dir, f"work/{key}", key)
    if key == "paper-1.21.11":
        check_retention(v, p.get("retention"), out_dir)
    else:
        v.check("retention" not in p, f"{key} has no retention block")


def check_mysql(v: Validator, data: object, out_dir: pathlib.Path | None) -> None:
    m = v.section(data, "mysql")
    v.check(m.get("skipped") is not True, "mysql section not skipped")
    v.eq(m.get("platform"), "spigot-1.21.11", "mysql platform")
    v.eq(m.get("database"), "octant_drill15", "mysql database")
    v.eq(m.get("port"), 3318, "mysql port")
    v.check(is_int(m.get("serverPort")) and 1024 <= int(m["serverPort"]) <= 65535 and m["serverPort"] != 3318,
            "mysql serverPort valid")
    v.eq(m.get("isolatedInstance"), True, "mysql isolatedInstance")
    v.check(isinstance(m.get("serverVersion"), str) and "mysqld.exe" in str(m.get("serverVersion")),
            "mysql serverVersion records mysqld binary")
    v.check(isinstance(m.get("runningVersion"), str) and bool(re.fullmatch(r"8\.0\.\d+", str(m.get("runningVersion")))),
            "mysql runningVersion is 8.0.x")
    v.check(isinstance(m.get("note"), str) and "隔离" in str(m.get("note")), "mysql isolation note")
    v.eq(m.get("mysqlShutdown"), True, "mysql shutdown complete")

    initial = v.section(m.get("initial"), "mysql.initial")
    log1 = "spigot-mysql-initial.log"
    log2 = "spigot-mysql-restored.log"
    check_startup(v, initial.get("startup"), log1, "mysql.initial")
    storage = initial.get("storageLine")
    v.check(isinstance(storage, str)
            and "Data storage ready: mysql 127.0.0.1:3318/octant_drill15" in storage
            and "(pool=4, prefix=octant_)" in storage, "mysql initial storageLine")
    v.log_contains(log1, storage, "mysql initial storageLine in log")
    check_data_probe(v, initial.get("dataProbe"), "<missing>", log1, "mysql.initial")
    check_doctor(v, initial.get("doctor"), log1, "mysql.initial")
    check_preflight(v, initial.get("preflight"), log1, "mysql.initial", "missing", None, "mysql", None)
    v.eq(initial.get("preflightCreatedBackupsDir"), False, "mysql initial preflightCreatedBackupsDir")
    flush = v.section(initial.get("flush"), "mysql.initial flush")
    v.eq(flush.get("dataOk"), True, "mysql initial flush dataOk")
    v.log_contains(log1, flush.get("raw"), "mysql initial flush in log")
    v.eq(initial.get("rowCount"), 1, "mysql initial rowCount")
    v.eq(initial.get("probePayload"), "one", "mysql initial probePayload")
    stop = v.section(initial.get("stop"), "mysql.initial stop")
    v.eq(stop.get("exitCode"), 0, "mysql initial stop exit")
    v.eq(stop.get("killed"), False, "mysql initial stop killed")

    backup_block = check_manifest(v, m.get("backup"), None, "mysql", expect_mysql=True, expected_label="mysql")
    v.check(is_hex64(v.section(backup_block.get("mysqlEntry"), "mysql backup mysqlEntry").get("sha256")),
            "mysql backup entry sha256")
    v.eq(v.section(backup_block.get("fields"), "mysql backup fields").get("pruned"), 0, "mysql backup pruned 0")
    v.eq(backup_block.get("sourceUnchanged"), True, "mysql backup source unchanged")

    destroyed = v.section(m.get("destroyed"), "mysql.destroyed")
    v.eq(destroyed.get("databaseDropped"), True, "mysql destroyed databaseDropped")
    check_destroy(v, destroyed, backup_block, "mysql")
    restore = v.section(m.get("restore"), "mysql.restore")
    check_restore(v, restore, backup_block, "mysql", "imported", True)
    v.eq(restore.get("rowCountAfterRestore"), 1, "mysql restore rowCountAfterRestore")
    v.eq(restore.get("probePayloadRestored"), "one", "mysql restore probePayloadRestored")
    v.eq(restore.get("schemaVersionRestored"), 1, "mysql restore schemaVersionRestored")

    post = v.section(m.get("postRestore"), "mysql.postRestore")
    check_startup(v, post.get("startup"), log2, "mysql.postRestore")
    storage2 = post.get("storageLine")
    v.check(isinstance(storage2, str)
            and "Data storage ready: mysql 127.0.0.1:3318/octant_drill15" in storage2
            and "(pool=4, prefix=octant_)" in storage2, "mysql post-restore storageLine")
    v.log_contains(log2, storage2, "mysql post-restore storageLine in log")
    check_data_probe(v, post.get("dataProbe"), "one", log2, "mysql.postRestore")
    check_doctor(v, post.get("doctor"), log2, "mysql.postRestore")
    check_preflight(v, post.get("preflight"), log2, "mysql.postRestore", "fresh",
                    backup_block.get("name"), "mysql", None)
    v.eq(v.section(post.get("preflight"), "mysql post preflight").get("header", {}).get("verdict"), "PASS",
         "mysql post-restore preflight verdict PASS")
    flush2 = v.section(post.get("flush"), "mysql.postRestore flush")
    v.eq(flush2.get("dataOk"), True, "mysql post-restore flush dataOk")
    v.log_contains(log2, flush2.get("raw"), "mysql post-restore flush in log")
    stop2 = v.section(post.get("stop"), "mysql.postRestore stop")
    v.eq(stop2.get("exitCode"), 0, "mysql post-restore stop exit")
    v.eq(stop2.get("killed"), False, "mysql post-restore stop killed")
    v.eq(post.get("finalRowCount"), 1, "mysql post-restore finalRowCount")
    v.eq(post.get("finalProbePayload"), "one", "mysql post-restore finalProbePayload")
    if out_dir is not None:
        v.check((out_dir / "logs" / "mysql-error.log").is_file(), "mysql error log exists")


def validate(data: object, context: Context) -> Validator:
    v = Validator(context)
    root = v.section(data, "result")
    v.eq(root.get("schemaVersion"), 1, "schemaVersion")
    v.eq(root.get("tool"), "octant-backup-drill", "tool")
    v.eq(root.get("passed"), True, "passed")
    v.eq(root.get("errors"), [], "errors empty")
    v.check(isinstance(root.get("generatedAt"), str)
            and re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}[+-]\d{4}", str(root.get("generatedAt"))),
            "generatedAt format")
    v.check(is_num(root.get("elapsedSec")) and root["elapsedSec"] > 0, "elapsedSec > 0")

    env = v.section(root.get("environment"), "environment")
    v.eq(env.get("backupScript"), "tools/octant-backup.py", "environment backupScript")
    v.check(is_hex64(env.get("backupScriptSha256")), "environment backupScriptSha256 hex")
    script_path = context.root / "tools" / "octant-backup.py"
    if script_path.is_file():
        v.eq(env.get("backupScriptSha256"), sha256_file(script_path), "environment backupScriptSha256 current")
    artifacts = v.section(root.get("artifacts"), "artifacts")
    for key, expected_path in EXPECTED_ARTIFACTS.items():
        art = v.section(artifacts.get(key), f"artifacts.{key}")
        v.eq(art.get("path"), expected_path, f"artifacts.{key}.path")
        v.check(is_hex64(art.get("sha256")), f"artifacts.{key}.sha256 hex")
        file_path = context.root / pathlib.PurePosixPath(expected_path)
        if v.check(file_path.is_file(), f"artifact file exists: {expected_path}"):
            v.eq(art.get("sha256"), sha256_file(file_path), f"artifacts.{key}.sha256 current dist")

    platforms = v.section(root.get("platforms"), "platforms")
    v.eq(sorted(platforms.keys()), sorted(EXPECTED_PLATFORMS), "platforms keys")
    for key in EXPECTED_PLATFORMS:
        if key in platforms:
            check_platform(v, key, platforms.get(key), context.out_dir)
    if "mysql" in root:
        check_mysql(v, root.get("mysql"), context.out_dir)
    else:
        v.check(False, "mysql section missing")
    return v


def self_test(data: object, context: Context) -> int:
    baseline = validate(data, context)
    if baseline.failures:
        print(f"backup-drill: self-test baseline FAILED: {baseline.failures[0]}", file=sys.stderr)
        return 1
    cases: list[tuple[str, object]] = []

    def mutate(name: str, fn) -> None:
        clone = copy.deepcopy(data)
        try:
            fn(clone)
        except Exception as error:  # pragma: no cover - mutation construction error
            raise SystemExit(f"self-test mutation construction failed for {name}: {error}")
        cases.append((name, clone))

    def plat(clone: dict, key: str = "paper-1.21.11") -> dict:
        return clone["platforms"][key]

    def initial(clone: dict, key: str = "paper-1.21.11") -> dict:
        return clone["platforms"][key]["initial"]

    def post(clone: dict, key: str = "paper-1.21.11") -> dict:
        return clone["platforms"][key]["postRestore"]

    mutate("schema-version", lambda d: d.update(schemaVersion=2))
    mutate("tool-name", lambda d: d.update(tool="other"))
    mutate("passed-false", lambda d: d.update(passed=False))
    mutate("errors-nonempty", lambda d: d["errors"].append("boom"))
    mutate("generated-at-format", lambda d: d.update(generatedAt="2027-01-01 00:00:00"))
    mutate("elapsed-zero", lambda d: d.update(elapsedSec=0))
    mutate("artifact-core121-sha", lambda d: d["artifacts"]["core121"].update(sha256="f" * 64))
    mutate("artifact-core26-path", lambda d: d["artifacts"]["core26"].update(path="dist/1.3.0/other.jar"))
    mutate("artifact-probe-path-backslash", lambda d: d["artifacts"]["probeAlpha"].update(
        path="dist\\1.3.0\\dev\\probe-alpha-1.3.0.jar"))
    mutate("env-script-sha", lambda d: d["environment"].update(backupScriptSha256="0" * 64))
    mutate("env-script-path", lambda d: d["environment"].update(backupScript="tools/other.py"))
    mutate("platform-missing", lambda d: d["platforms"].pop("spigot-26.3"))
    mutate("platform-extra", lambda d: d["platforms"].update({"paper-26.1": copy.deepcopy(d["platforms"]["paper-26.3"])}))
    mutate("platform-name-mismatch", lambda d: plat(d).update(platform="spigot-1.21.11"))
    mutate("platform-port-zero", lambda d: plat(d).update(port=0))
    mutate("platform-spigot-flag", lambda d: plat(d, "spigot-1.21.11").update(spigot=False))
    mutate("initial-startup-wall", lambda d: plat(d)["startup"]["initial"].update(wallSec=1.0))
    mutate("initial-startup-log", lambda d: plat(d)["startup"]["initial"].update(log="missing.log"))
    mutate("initial-doctor-warn", lambda d: initial(d)["doctor"].update(verdict="WARN"))
    mutate("initial-doctor-passes", lambda d: initial(d)["doctor"].update(passes=8))
    mutate("initial-storage-line", lambda d: initial(d).update(storageLine="Data storage ready: mysql"))
    mutate("initial-data-probe", lambda d: initial(d)["dataProbe"].update(found="<missing>"))
    mutate("initial-preflight-missing-to-fresh", lambda d: initial(d)["preflight"]["checks"]["backup"].update(
        detail="latest=x age-hours=0.1 max-age-hours=168 state=fresh"))
    mutate("initial-preflight-created-backups", lambda d: initial(d).update(preflightCreatedBackupsDir=True))
    mutate("initial-preflight-wal-inconsistent", lambda d: initial(d)["preflight"]["checks"]["wal"].update(
        level="WARN", detail="storage=sqlite wal-bytes=123 files=1 first=x state=residual"))
    mutate("initial-preflight-verdict", lambda d: initial(d)["preflight"]["header"].update(verdict="PASS"))
    mutate("initial-wal-after-stop", lambda d: initial(d).update(walAfterStopBytes=4096))
    mutate("initial-stop-killed", lambda d: initial(d)["stop"].update(killed=True))
    mutate("backup-manifest-sha", lambda d: plat(d)["backup"].update(manifestSha256="f" * 64))
    mutate("backup-filecount", lambda d: plat(d)["backup"].update(fileCount=plat(d)["backup"]["fileCount"] + 1))
    mutate("backup-totalbytes", lambda d: plat(d)["backup"].update(totalBytes=plat(d)["backup"]["totalBytes"] + 1))
    mutate("backup-output-files", lambda d: plat(d)["backup"]["fields"].update(files=1))
    mutate("backup-verify-output", lambda d: plat(d)["backup"].update(verifyOutput="verify: FAIL errors=1"))
    mutate("backup-source-changed", lambda d: plat(d)["backup"].update(sourceUnchanged=False))
    mutate("backup-temp-leftovers", lambda d: plat(d)["backup"].update(tempLeftovers=[".tmp-x"]))
    mutate("backup-captured-at", lambda d: plat(d)["backup"].update(capturedAt="bad"))
    mutate("backup-rel-traversal", lambda d: plat(d)["backup"].update(rel="../outside"))
    mutate("backup-mysql-not-null", lambda d: plat(d)["backup"].update(mysqlEntry={"a": 1}))
    mutate("destroy-db-still-there", lambda d: plat(d)["destroyed"].update(dbGone=False))
    mutate("destroy-roots", lambda d: plat(d)["destroyed"]["removedRoots"].append("extra"))
    mutate("destroy-nonmanaged", lambda d: plat(d)["destroyed"].update(nonManagedMarker="plugins/Other/keep.txt"))
    mutate("tamper-verify-exit", lambda d: plat(d)["tamper"].update(verifyExit=0))
    mutate("tamper-verify-localized", lambda d: plat(d)["tamper"].update(verifyStdout="verify: FAIL errors=1"))
    mutate("tamper-restore-exit", lambda d: plat(d)["tamper"].update(restoreExit=0))
    mutate("tamper-restore-refused", lambda d: plat(d)["tamper"].update(restoreRefused=False))
    mutate("tamper-target-changed", lambda d: plat(d)["tamper"].update(targetUnchanged=False))
    mutate("restore-dryrun-exit", lambda d: plat(d)["restore"].update(dryRunExit=1))
    mutate("restore-dryrun-unchanged", lambda d: plat(d)["restore"].update(dryRunTargetUnchanged=False))
    mutate("restore-dryrun-files", lambda d: plat(d)["restore"]["dryRunFields"].update(files=1))
    mutate("restore-apply-exit", lambda d: plat(d)["restore"].update(applyExit=1))
    mutate("restore-files-exact", lambda d: plat(d)["restore"].update(filesExact=False))
    mutate("restore-restored-files", lambda d: plat(d)["restore"].update(restoredFiles=1))
    mutate("restore-extras", lambda d: plat(d)["restore"].update(extrasRemoved=False))
    mutate("restore-nonmanaged", lambda d: plat(d)["restore"].update(nonManagedPreserved=False))
    mutate("restore-leftovers", lambda d: plat(d)["restore"].update(leftovers=[".octant-restore-stage-x"]))
    mutate("restore-mysql-mode", lambda d: plat(d)["restore"].update(mysqlMode="imported"))
    mutate("post-doctor-warn", lambda d: post(d)["doctor"].update(verdict="WARN"))
    mutate("post-data-probe", lambda d: post(d)["dataProbe"].update(previous="<missing>"))
    mutate("post-preflight-backup-stale", lambda d: post(d)["preflight"]["checks"]["backup"].update(
        level="WARN", detail="latest=x age-hours=200 max-age-hours=168 state=stale"))
    mutate("post-preflight-wal-inconsistent", lambda d: post(d)["preflight"]["checks"]["wal"].update(
        level="PASS", detail="storage=sqlite wal-bytes=0 state=clean"))
    mutate("post-preflight-verdict-pass", lambda d: post(d)["preflight"]["header"].update(verdict="PASS"))
    mutate("post-stop-killed", lambda d: post(d)["stop"].update(killed=True))
    mutate("post-wal-after-stop", lambda d: post(d).update(walAfterStopBytes=1024))
    mutate("post-db-sha", lambda d: post(d)["dbFile"].update(sha256="0" * 64))
    mutate("retention-runs-count", lambda d: plat(d)["retention"].update(runs=plat(d)["retention"]["runs"][:2]))
    mutate("retention-pruned-count", lambda d: plat(d)["retention"].update(prunedCount=0))
    mutate("retention-oldest-removed", lambda d: plat(d)["retention"].update(oldestRemoved=False))
    mutate("retention-remaining-verified", lambda d: plat(d)["retention"].update(remainingVerified=[]))
    mutate("retention-verify-ok", lambda d: plat(d)["retention"].update(verifyOk=False))
    mutate("retention-wrong-platform", lambda d: plat(d, "paper-26.3").update(
        retention=copy.deepcopy(d["platforms"]["paper-1.21.11"]["retention"])))
    mutate("mysql-skipped", lambda d: (d["mysql"].clear(), d["mysql"].update(skipped=True, reason="--skip-mysql")))
    mutate("mysql-version-old", lambda d: d["mysql"].update(runningVersion="5.7.44"))
    mutate("mysql-isolated-false", lambda d: d["mysql"].update(isolatedInstance=False))
    mutate("mysql-database", lambda d: d["mysql"].update(database="octant"))
    mutate("mysql-initial-storage", lambda d: d["mysql"]["initial"].update(storageLine="Data storage ready: sqlite"))
    mutate("mysql-initial-doctor", lambda d: d["mysql"]["initial"]["doctor"].update(verdict="WARN"))
    mutate("mysql-initial-rowcount", lambda d: d["mysql"]["initial"].update(rowCount=0))
    mutate("mysql-initial-preflight-wal", lambda d: d["mysql"]["initial"]["preflight"]["checks"]["wal"].update(
        detail="storage=sqlite wal-bytes=0 state=clean"))
    mutate("mysql-backup-mysql-sha", lambda d: d["mysql"]["backup"]["mysqlEntry"].update(sha256="f" * 64))
    mutate("mysql-backup-fields-mysql", lambda d: d["mysql"]["backup"]["fields"].update(mysql="none"))
    mutate("mysql-backup-verify", lambda d: d["mysql"]["backup"].update(verifyOutput="verify: FAIL errors=1"))
    mutate("mysql-destroyed-db", lambda d: d["mysql"]["destroyed"].update(databaseDropped=False))
    mutate("mysql-restore-refused-missing", lambda d: d["mysql"]["restore"].pop("refusedWithoutFlags", None))
    mutate("mysql-restore-refused-target", lambda d: d["mysql"]["restore"]["refusedWithoutFlags"].update(
        targetUnchanged=False))
    mutate("mysql-restore-mode", lambda d: d["mysql"]["restore"].update(mysqlMode="none"))
    mutate("mysql-restore-mysqlvalue", lambda d: d["mysql"]["restore"].update(mysqlMode="skipped"))
    mutate("mysql-restore-rows", lambda d: d["mysql"]["restore"].update(rowCountAfterRestore=0))
    mutate("mysql-post-doctor", lambda d: d["mysql"]["postRestore"]["doctor"].update(verdict="WARN"))
    mutate("mysql-post-preflight-verdict", lambda d: d["mysql"]["postRestore"]["preflight"]["header"].update(
        verdict="WARN"))
    mutate("mysql-post-final-rows", lambda d: d["mysql"]["postRestore"].update(finalRowCount=0))
    mutate("mysql-shutdown", lambda d: d["mysql"].update(mysqlShutdown=False))
    mutate("mysql-post-log", lambda d: d["mysql"]["postRestore"]["startup"].update(log="missing.log"))

    rejected = 0
    for name, mutated in cases:
        failures = validate(mutated, context).failures
        if not failures:
            print(f"backup-drill: self-test negative NOT rejected: {name}", file=sys.stderr)
            return 1
        rejected += 1
    print(f"backup-drill: self-test baseline OK ({baseline.checks} checks)")
    print(f"backup-drill: self-test OK ({rejected} negative cases rejected)")
    return 0


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="真实服务端冷备自动化 / 预检演练门禁")
    parser.add_argument("--out", default=".runtime-test/backup-drill", help="演练输出目录")
    parser.add_argument("--result", default=None, help="直接指定 result.json 路径（默认 <out>/result.json）")
    parser.add_argument("--self-test", action="store_true", help="运行变异负样本自检")
    args = parser.parse_args(argv)
    root = common.REPO_ROOT
    if args.result:
        result_file = common.resolve_input(args.result)
        out_dir = result_file.parent
    else:
        out_dir = common.resolve_input(args.out)
        result_file = out_dir / "result.json"
    if not result_file.is_file():
        print(f"FAIL result :: {result_file}", file=sys.stderr)
        return 2
    try:
        data = json.loads(result_file.read_text(encoding="utf-8"))
    except ValueError as error:
        print(f"FAIL result-json :: {error}", file=sys.stderr)
        return 2
    context = Context(root, out_dir)
    validator = validate(data, context)
    if validator.failures:
        for failure in validator.failures:
            print(f"backup-drill: {failure}", file=sys.stderr)
        return 1
    print(f"backup-drill: OK ({validator.checks} checks)")
    if args.self_test:
        return self_test(data, context)
    return 0


if __name__ == "__main__":
    sys.exit(main())
