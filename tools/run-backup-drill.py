#!/usr/bin/env python3
"""Octant 冷备自动化 / 持久化预检真实服务端演练。

在四个真实服务端模板（Paper 1.21.11、Paper 26.3、Spigot 1.21.11、Spigot 26.3）上执行：
1. 启动 Octant 1.3.0 + probe-alpha，记录 SQLite 运行中 `/octant preflight`（只读、备份缺失告警、
   不创建 backups 目录）、`/octant doctor` PASS 与 `/octant flush`，停服；
2. 显式调用 `tools/octant-backup.py backup` 做冷备（真实文件、manifest/SHA-256、保留轮转参数）；
   独立复核 manifest 与 payload 每个文件；验证备份前后源树逐文件未变；
3. 破坏受管目录（删 `plugins/Octant` + 所有世界目录）并投放多余文件、保留非受管插件目录；
   对备份副本篡改 `world/level.dat`，验证 `verify` 逐文件定位失败、`restore --apply` 拒绝且目标树未动；
4. DRY-RUN 不动目标树，真实 `restore --apply` 精确还原（多余文件清除、非受管保留、无临时残留）；
5. 重启真实服务端：probe 读到还原数据、doctor PASS、`/octant preflight` 备份新鲜度 PASS
   （运行中 SQLite WAL 残留应如实告警并与磁盘文件字节交叉核对），再停服；
6. Paper 1.21.11 额外做一次真实保留轮转（3 次备份、retention=2，最旧备份被删除、其余可校验）。

另在独立临时 MySQL 8.0 实例（127.0.0.1:3318、库 octant_drill15，不触碰既有实例）上对
Spigot 1.21.11 执行：mysqldump 逻辑备份与 manifest 记录 → 删库 → 缺 MySQL 参数拒绝 → 脚本
`--mysql ... --mysql-recreate-database` 还原文件并导入 dump → 重启 doctor PASS / 数据可读。

典型用法：
  python tools/run-backup-drill.py --out .runtime-test/backup-drill
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import threading
import time
import zipfile

import verify_common as common

REPO_ROOT = common.REPO_ROOT
RUNTIME = REPO_ROOT / ".runtime-test"
ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
COLOR_RE = re.compile(r"§.")
BACKUP_SCRIPT = REPO_ROOT / "tools" / "octant-backup.py"
PAPER_121_TEMPLATE = RUNTIME / "perf-round13-final-paper121" / "work" / "paper-1.21.11"
PAPER_263_TEMPLATE = RUNTIME / "perf-round13-final-paper263" / "work" / "paper-26.3"
SPIGOT_121_TEMPLATE = RUNTIME / "perf-round13-final-spigot121" / "work" / "spigot-1.21.11"
SPIGOT_263_TEMPLATE = RUNTIME / "perf-round13-final-spigot263" / "work" / "spigot-26.3"
CORE_121 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc1.21.jar"
CORE_26 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc26.jar"
PROBE_ALPHA = REPO_ROOT / "dist" / "1.3.0" / "dev" / "probe-alpha-1.3.0.jar"
LIBS_ZIP = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-libs.zip"
MYSQL_BIN = pathlib.Path(r"C:\Program Files\MySQL\MySQL Server 8.0\bin")
MYSQL_PORT = 3318
MYSQL_DATABASE = "octant_drill15"
DEFAULT_ROOTS = ("plugins/Octant", "world", "world_nether", "world_the_end")
ALL_MODULES_YML = """schema-version: 1
modules:
  kernel: true
  config: true
  data: true
  text: true
  action: true
  ui: true
  item: true
  datapack: true
  resourcepack: true
  stat: true
  craft: true
  tx: true
  work: true
  economy: true
  display: true
  script: true
  animation: true
diagnostics:
  command: true
  log-module-states: true
"""


class DrillError(RuntimeError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise DrillError(message)


def clean_line(line: str) -> str:
    return COLOR_RE.sub("", ANSI_RE.sub("", line)).rstrip("\r\n")


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def remove_path(path: pathlib.Path) -> None:
    if path.is_symlink() or path.is_file():
        path.unlink()
    elif path.is_dir():
        shutil.rmtree(path)


def reset_dir(path: pathlib.Path) -> None:
    remove_path(path)
    path.mkdir(parents=True, exist_ok=True)


def snapshot_roots(server_dir: pathlib.Path, roots: list[str]) -> dict[str, tuple[int, str]]:
    result: dict[str, tuple[int, str]] = {}
    for root in roots:
        base = server_dir / root
        if not base.exists():
            continue
        if base.is_file():
            result[root] = (base.stat().st_size, sha256_file(base))
            continue
        for path in sorted(base.rglob("*")):
            if path.is_file() and not path.is_symlink():
                rel = path.relative_to(server_dir).as_posix()
                result[rel] = (path.stat().st_size, sha256_file(path))
    return result


def pick_port(used: set[int]) -> int:
    for _ in range(64):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.bind(("127.0.0.1", 0))
            port = int(sock.getsockname()[1])
        if port not in used and port != MYSQL_PORT:
            used.add(port)
            return port
    raise DrillError("unable to pick a free TCP port")


def java_from_home(home: pathlib.Path) -> pathlib.Path:
    exe = home / "bin" / ("java.exe" if os.name == "nt" else "java")
    require(exe.is_file(), f"java executable missing: {exe}")
    return exe


class Server:
    def __init__(self, name: str, work: pathlib.Path, logs: pathlib.Path, java: pathlib.Path):
        self.name = name
        self.work = work
        self.logs = logs
        self.java = java
        self.proc: subprocess.Popen[str] | None = None
        self.lines: list[str] = []
        self.lock = threading.Lock()
        self.cond = threading.Condition(self.lock)
        self.reader: threading.Thread | None = None
        self.log_path: pathlib.Path | None = None

    def start(self, log_name: str, timeout: int = 240) -> dict[str, object]:
        self.logs.mkdir(parents=True, exist_ok=True)
        self.log_path = self.logs / f"{log_name}.log"
        self.lines = []
        command = [
            str(self.java), "-Xms1G", "-Xmx2G", "-Dfile.encoding=UTF-8",
            "-jar", "server.jar", "--nogui",
        ]
        started = time.monotonic()
        self.proc = subprocess.Popen(
            command, cwd=str(self.work), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1,
        )
        log_stream = self.log_path.open("w", encoding="utf-8", newline="\n")

        def pump() -> None:
            try:
                assert self.proc is not None and self.proc.stdout is not None
                for raw in self.proc.stdout:
                    line = raw.rstrip("\r\n")
                    log_stream.write(line + "\n")
                    log_stream.flush()
                    with self.cond:
                        self.lines.append(line)
                        self.cond.notify_all()
            finally:
                try:
                    log_stream.close()
                finally:
                    with self.cond:
                        self.cond.notify_all()

        self.reader = threading.Thread(target=pump, daemon=True)
        self.reader.start()
        _, line = self.wait_line(r"Done \([0-9.]+s\)!", start=0, timeout=timeout)
        reported = re.search(r"Done \(([0-9.]+)s\)!", line)
        time.sleep(1.0)
        return {
            "log": self.log_path.name,
            "wallSec": round(time.monotonic() - started, 3),
            "reportedSec": float(reported.group(1)) if reported else None,
            "doneLine": line,
        }

    def mark(self) -> int:
        with self.cond:
            return len(self.lines)

    def tail(self, count: int = 18) -> str:
        with self.cond:
            return "\n".join(clean_line(line) for line in self.lines[-count:])

    def send(self, command: str) -> None:
        if self.proc is None or self.proc.poll() is not None or self.proc.stdin is None:
            raise DrillError(f"{self.name}: server not running, cannot send {command!r}")
        print(f"[{self.name}] console> {command}", flush=True)
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def wait_line(self, pattern: str, start: int = 0, timeout: float = 120.0) -> tuple[int, str]:
        regex = re.compile(pattern)
        deadline = time.monotonic() + timeout
        scanned = start
        with self.cond:
            while True:
                while scanned < len(self.lines):
                    cleaned = clean_line(self.lines[scanned])
                    if regex.search(cleaned):
                        return scanned, cleaned
                    scanned += 1
                if self.proc is not None and self.proc.poll() is not None:
                    if self.reader is not None:
                        self.reader.join(timeout=1.0)
                    while scanned < len(self.lines):
                        cleaned = clean_line(self.lines[scanned])
                        if regex.search(cleaned):
                            return scanned, cleaned
                        scanned += 1
                    raise DrillError(
                        f"{self.name}: server exited code={self.proc.returncode} while waiting /{pattern}/; log={self.log_path}\n{self.tail()}"
                    )
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise DrillError(
                        f"{self.name}: timeout {timeout}s waiting /{pattern}/; log={self.log_path}\n{self.tail()}"
                    )
                self.cond.wait(min(0.5, remaining))

    def command_wait(self, command: str, pattern: str, timeout: float = 120.0) -> tuple[int, str]:
        start = self.mark()
        self.send(command)
        return self.wait_line(pattern, start=start, timeout=timeout)

    def is_running(self) -> bool:
        return self.proc is not None and self.proc.poll() is None

    def stop(self, timeout: int = 90) -> dict[str, object]:
        if self.proc is None:
            return {"exitCode": None, "killed": False, "waitSec": 0.0}
        if self.proc.poll() is not None:
            code = self.proc.returncode
            self._join_reader()
            return {"exitCode": code, "killed": False, "waitSec": 0.0}
        start = self.mark()
        sent = time.monotonic()
        self.send("stop")
        killed = False
        try:
            self.proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            killed = True
            self.proc.kill()
            self.proc.wait(timeout=20)
        code = self.proc.returncode
        self._join_reader()
        with self.cond:
            tail = [clean_line(line) for line in self.lines[start:]]
        stop_seen = any("stopping" in line.lower() for line in tail)
        self.proc = None
        return {
            "exitCode": code,
            "killed": killed,
            "waitSec": round(time.monotonic() - sent, 3),
            "stopLine": stop_seen,
        }

    def _join_reader(self) -> None:
        if self.reader is not None:
            self.reader.join(timeout=5.0)
            self.reader = None


def tune_properties(work: pathlib.Path, port: int, motd: str) -> None:
    path = work / "server.properties"
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    overrides = {
        "online-mode": "false",
        "server-ip": "127.0.0.1",
        "server-port": str(port),
        "management-server-port": "0",
        "level-name": "world",
        "enable-rcon": "false",
        "enable-query": "false",
        "spawn-protection": "0",
        "max-players": "20",
        "white-list": "false",
        "enforce-whitelist": "false",
        "allow-nether": "false",
        "spawn-monsters": "false",
        "spawn-animals": "false",
        "spawn-npcs": "false",
        "view-distance": "2",
        "simulation-distance": "2",
        "motd": motd,
    }
    seen: set[str] = set()
    out: list[str] = []
    for line in lines:
        if "=" in line and not line.lstrip().startswith("#"):
            key = line.split("=", 1)[0]
            if key in overrides:
                out.append(f"{key}={overrides[key]}")
                seen.add(key)
                continue
        out.append(line)
    for key, value in overrides.items():
        if key not in seen:
            out.append(f"{key}={value}")
    path.write_text("\n".join(out) + "\n", encoding="utf-8", newline="\n")
    (work / "eula.txt").write_text("eula=true\n", encoding="utf-8", newline="\n")


def prepare_paper(template: pathlib.Path, work: pathlib.Path, port: int) -> None:
    require(template.is_dir(), f"missing paper template: {template}")
    reset_dir(work)
    shutil.copytree(template, work, dirs_exist_ok=True)
    for rel in ("logs", "crash-reports", "backups"):
        remove_path(work / rel)
    plugins = work / "plugins"
    for child in list(plugins.iterdir()):
        if child.name == ".paper-remapped":
            continue
        remove_path(child)
    tune_properties(work, port, "Octant backup drill paper")


def extract_libs(config: pathlib.Path) -> None:
    require(LIBS_ZIP.is_file(), f"missing libs zip: {LIBS_ZIP}")
    with zipfile.ZipFile(LIBS_ZIP) as archive:
        archive.extractall(config)


def make_mysql_data_yml(source: pathlib.Path, port: int, database: str) -> str:
    text = source.read_text(encoding="utf-8")
    replacements = [
        (r"(?m)^storage:\s*sqlite\s*$", "storage: mysql"),
        (r"(?m)^(\s*)port:\s*3306\s*$", rf"\g<1>port: {port}"),
        (r"(?m)^(\s*)database:\s*octant\s*$", rf"\g<1>database: {database}"),
    ]
    for pattern, repl in replacements:
        text, count = re.subn(pattern, repl, text, count=1)
        require(count == 1, f"failed to rewrite {pattern} in {source}")
    return text


def prepare_spigot(template: pathlib.Path, work: pathlib.Path, port: int,
                   mysql_port: int | None = None) -> None:
    require(template.is_dir(), f"missing spigot template: {template}")
    reset_dir(work)
    shutil.copytree(template, work, dirs_exist_ok=True)
    for rel in ("logs", "crash-reports", "backups"):
        remove_path(work / rel)
    plugins = work / "plugins"
    remove_path(plugins)
    plugins.mkdir(parents=True, exist_ok=True)
    tune_properties(work, port, "Octant backup drill spigot")
    template_config = PAPER_121_TEMPLATE / "plugins" / "Octant"
    config = plugins / "Octant"
    config.mkdir(parents=True, exist_ok=True)
    shutil.copy2(template_config / "libraries.yml", config / "libraries.yml")
    shutil.copytree(template_config / "modules", config / "modules")
    (config / "octant.yml").write_text(ALL_MODULES_YML, encoding="utf-8", newline="\n")
    if mysql_port is not None:
        (config / "modules" / "data.yml").write_text(
            make_mysql_data_yml(template_config / "modules" / "data.yml", mysql_port, MYSQL_DATABASE),
            encoding="utf-8", newline="\n")
    extract_libs(config)


def install_jars(work: pathlib.Path, core: pathlib.Path, probe: pathlib.Path) -> None:
    plugins = work / "plugins"
    plugins.mkdir(parents=True, exist_ok=True)
    for path in (core, probe):
        require(path.is_file(), f"missing jar: {path}")
    remove_path(plugins / "Octant.jar")
    remove_path(plugins / "probe-alpha.jar")
    remove_path(plugins / "ProbeAlpha")
    shutil.copy2(core, plugins / "Octant.jar")
    shutil.copy2(probe, plugins / "probe-alpha.jar")


def parse_doctor(line: str) -> dict[str, object]:
    match = re.search(
        r"Octant doctor.*PASS=(\d+)\s+WARN=(\d+)\s+FAIL=(\d+).*verdict=(PASS|WARN|FAIL)",
        line,
    )
    if not match:
        raise DrillError(f"doctor line not recognizable: {line}")
    return {
        "verdict": match.group(4),
        "passes": int(match.group(1)),
        "warns": int(match.group(2)),
        "fails": int(match.group(3)),
        "raw": line,
    }


def parse_preflight_header(line: str) -> dict[str, object]:
    match = re.search(
        r"Octant preflight.*PASS=(\d+)\s+WARN=(\d+)\s+FAIL=(\d+).*verdict=(PASS|WARN|FAIL)",
        line,
    )
    if not match:
        raise DrillError(f"preflight line not recognizable: {line}")
    return {
        "verdict": match.group(4),
        "passes": int(match.group(1)),
        "warns": int(match.group(2)),
        "fails": int(match.group(3)),
        "raw": line,
    }


def parse_data_probe(line: str) -> dict[str, object]:
    match = re.search(
        r"Data probe: previous=([^,]+),\s*found=([^,]+),\s*list=(\d+),\s*deleted=(\w+),\s*afterDelete=([^,\s]+)",
        line,
    )
    if not match:
        raise DrillError(f"Data probe line not recognizable: {line}")
    return {
        "previous": match.group(1),
        "found": match.group(2),
        "list": int(match.group(3)),
        "deleted": match.group(4) == "true",
        "afterDelete": match.group(5),
        "raw": line,
    }


def wait_doctor(server: Server, timeout: float = 60.0) -> dict[str, object]:
    start = server.mark()
    server.send("octant doctor")
    _, line = server.wait_line(r"Octant doctor.*verdict=", start=start, timeout=timeout)
    doctor = parse_doctor(line)
    require(doctor["verdict"] == "PASS" and doctor["fails"] == 0, f"{server.name}: doctor not PASS: {line}")
    return doctor


def wait_preflight(server: Server, timeout: float = 15.0) -> dict[str, object]:
    start = server.mark()
    server.send("octant preflight")
    idx, line = server.wait_line(r"Octant preflight.*verdict=", start=start, timeout=timeout)
    header = parse_preflight_header(line)
    check_re = re.compile(r"\[(PASS|WARN|FAIL)\]\s+(folder|disk|wal|backup)\s+(.*)$")
    checks: dict[str, dict[str, object]] = {}
    deadline = time.monotonic() + timeout
    with server.cond:
        while len(checks) < 4:
            for raw in server.lines[idx + 1:]:
                cleaned = clean_line(raw)
                match = check_re.search(cleaned)
                if match and match.group(2) not in checks:
                    checks[match.group(2)] = {
                        "level": match.group(1),
                        "detail": match.group(3).strip(),
                        "raw": cleaned,
                    }
            if len(checks) == 4:
                break
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            server.cond.wait(min(0.3, remaining))
    require(len(checks) == 4, f"{server.name}: preflight details incomplete ({sorted(checks)}): {server.tail(25)}")
    return {"header": header, "checks": checks}


def wait_flush(server: Server, timeout: float = 60.0) -> dict[str, object]:
    start = server.mark()
    server.send("octant flush")
    _, line = server.wait_line(r"flush: data=", start=start, timeout=timeout)
    require("flush: data=ok" in line, f"{server.name}: flush not ok: {line}")
    return {"raw": line, "dataOk": True}


def wait_data_probe(server: Server, start: int, expect_previous: str, timeout: float = 30.0) -> dict[str, object]:
    _, line = server.wait_line(r"Data probe: previous=", start=start, timeout=timeout)
    parsed = parse_data_probe(line)
    require(parsed["previous"] == expect_previous,
            f"{server.name}: Data probe previous={parsed['previous']} expected {expect_previous}")
    require(parsed["found"] == "one" and parsed["deleted"] is True and parsed["afterDelete"] == "<missing>",
            f"{server.name}: Data probe unexpected {line}")
    return parsed


def run_cli(args: list[str], timeout: float = 600.0, env: dict[str, str] | None = None) -> dict[str, object]:
    started = time.monotonic()
    result = subprocess.run(
        [sys.executable, str(BACKUP_SCRIPT)] + args, capture_output=True, text=True,
        encoding="utf-8", errors="replace", timeout=timeout, env=env,
    )
    return {
        "exitCode": result.returncode,
        "stdout": result.stdout,
        "stderr": result.stderr,
        "text": (result.stdout or "") + ("\n" + result.stderr if result.stderr else ""),
        "elapsedSec": round(time.monotonic() - started, 3),
    }


def parse_backup_line(stdout: str) -> dict[str, object]:
    line = next((item for item in stdout.splitlines() if item.startswith("backup: OK ")), None)
    if line is None:
        raise DrillError(f"backup output missing 'backup: OK': {stdout!r}")
    fields: dict[str, object] = {"raw": line}
    for key, value in re.findall(r"([A-Za-z][A-Za-z0-9]*)=([^\s]+)", line):
        if re.fullmatch(r"\d+", value):
            fields[key] = int(value)
        else:
            fields[key] = value
    return fields


def independent_verify_backup(backup_dir: pathlib.Path) -> dict[str, object]:
    manifest_path = backup_dir / "manifest.json"
    require(manifest_path.is_file(), f"manifest missing: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    payload = backup_dir / "payload"
    files = manifest.get("files")
    require(isinstance(files, list), "manifest files not list")
    checked = 0
    problems: list[str] = []
    declared = {item["path"]: item for item in files}
    for item in files:
        target = payload / item["path"]
        if not target.is_file():
            problems.append(f"missing at {item['path']}")
            continue
        digest = sha256_file(target)
        size = target.stat().st_size
        if size != item["bytes"] or digest != item["sha256"]:
            problems.append(f"mismatch at {item['path']}")
        else:
            checked += 1
    actual = set()
    if payload.is_dir():
        for path in payload.rglob("*"):
            if path.is_file():
                actual.add(path.relative_to(payload).as_posix())
    if actual != set(declared):
        problems.append(f"file set differs: missing={sorted(set(declared)-actual)[:3]} unexpected={sorted(actual-set(declared))[:3]}")
    top = sorted(entry.name for entry in backup_dir.iterdir())
    allowed = {"manifest.json", "payload"}
    if isinstance(manifest.get("mysql"), dict):
        allowed.add(manifest["mysql"].get("dump", "mysql-dump.sql"))
    unexpected_top = [name for name in top if name not in allowed]
    if unexpected_top:
        problems.append(f"unexpected top-level: {unexpected_top}")
    require(not problems, f"independent backup verify failed: {problems[:5]}")
    mysql = manifest.get("mysql")
    mysql_check = None
    if isinstance(mysql, dict):
        dump_path = backup_dir / mysql["dump"]
        require(dump_path.is_file(), f"mysql dump missing: {dump_path}")
        require(sha256_file(dump_path) == mysql["sha256"] and dump_path.stat().st_size == mysql["bytes"],
                "mysql dump size/sha mismatch")
        text = dump_path.read_text(encoding="utf-8", errors="replace")
        require("CREATE TABLE `octant_entries`" in text and "INSERT INTO `octant_entries`" in text,
                "mysql dump missing octant_entries DDL/DML")
        mysql_check = {
            "dump": mysql["dump"], "bytes": mysql["bytes"], "sha256": mysql["sha256"],
            "database": mysql["database"], "singleTransaction": mysql["singleTransaction"],
            "hasSchemaDdl": "CREATE TABLE `octant_schema`" in text,
            "hasEntriesDdl": "CREATE TABLE `octant_entries`" in text,
            "insertStatements": text.count("INSERT INTO `octant_entries`"),
            "containsProbeRow": "probealpha" in text and "persist" in text and "'one'" in text,
        }
    return {
        "manifestSha256": sha256_file(manifest_path),
        "fileCount": manifest["fileCount"],
        "totalBytes": manifest["totalBytes"],
        "roots": manifest["roots"],
        "filesVerified": checked,
        "declaredFiles": len(files),
        "topLevel": top,
        "mysql": mysql_check,
        "manifest": manifest,
    }


def parse_verify_output(text: str) -> dict[str, object]:
    match = re.search(r"verify: OK files=(\d+) bytes=(\d+)", text)
    if not match:
        return {"ok": False, "raw": text.strip()}
    return {"ok": True, "files": int(match.group(1)), "bytes": int(match.group(2)), "raw": match.group(0)}


def parse_restore_output(text: str) -> dict[str, object]:
    line = next((row for row in text.splitlines() if row.startswith("restore: ")), text.strip())
    fields: dict[str, object] = {"raw": line}
    kind = "UNKNOWN"
    if line.startswith("restore: DRY-RUN "):
        kind = "DRY-RUN"
    elif line.startswith("restore: OK "):
        kind = "OK"
    fields["kind"] = kind
    for key, value in re.findall(r"([A-Za-z][A-Za-z0-9]*)=([^\s]+)", line):
        if re.fullmatch(r"\d+", value):
            fields[key] = int(value)
        else:
            fields[key] = value
    fields["mysqlValue"] = re.search(r"mysql=([a-z-]+)", line).group(1) if re.search(r"mysql=([a-z-]+)", line) else None
    return fields


def destroy_managed(work: pathlib.Path, roots: list[str], nonmanaged_marker: pathlib.Path) -> dict[str, object]:
    require(nonmanaged_marker.is_file(), f"non-managed marker missing before destroy: {nonmanaged_marker}")
    removed: list[str] = []
    strays: list[str] = []
    for rel in roots:
        remove_path(work / rel)
        removed.append(rel)
        marker = work / rel / "stray-after-destroy.txt"
        marker.parent.mkdir(parents=True, exist_ok=True)
        marker.write_text(f"stray:{rel}\n", encoding="utf-8", newline="\n")
        strays.append(marker.relative_to(work).as_posix())
    return {
        "removedRoots": removed,
        "strays": strays,
        "nonManagedMarker": nonmanaged_marker.relative_to(work).as_posix(),
        "dbGone": not (work / "plugins/Octant/data/octant.db").exists(),
        "levelGone": not (work / "world/level.dat").exists(),
    }


def state_digest(work: pathlib.Path, roots: list[str]) -> str:
    digest = hashlib.sha256()
    snap = snapshot_roots(work, roots)
    for rel, (size, sha) in sorted(snap.items()):
        digest.update(f"{rel}|{size}|{sha}\n".encode("utf-8"))
    return digest.hexdigest()


def run_tamper_check(backup_dir: pathlib.Path, work: pathlib.Path, roots: list[str],
                     tamper_root: pathlib.Path, destroyed_digest: str,
                     nonmanaged_marker: pathlib.Path) -> dict[str, object]:
    remove_path(tamper_root)
    shutil.copytree(backup_dir, tamper_root)
    target = tamper_root / "payload" / "world" / "level.dat"
    require(target.is_file(), "tamper target payload/world/level.dat missing")
    data = bytearray(target.read_bytes())
    require(len(data) > 0, "level.dat unexpectedly empty")
    data[0] ^= 0x5A
    target.write_bytes(bytes(data))
    verify = run_cli(["verify", str(tamper_root)])
    verify_text = str(verify["text"])
    expect_error = "sha256 mismatch at world/level.dat expected="
    require(verify["exitCode"] == 2 and verify_text.startswith("verify: FAIL errors=1")
            and expect_error in verify_text,
            f"tampered verify not localized: exit={verify['exitCode']} text={verify_text[:500]}")
    restore = run_cli(["restore", str(tamper_root), "--server-dir", str(work), "--apply"])
    restore_text = str(restore["text"])
    require(restore["exitCode"] == 1 and "manifest verification failed; refusing to restore" in restore_text
            and expect_error in restore_text,
            f"tampered restore not refused/localized: exit={restore['exitCode']} text={restore_text[:500]}")
    unchanged = state_digest(work, roots) == destroyed_digest and nonmanaged_marker.is_file()
    require(unchanged, "tampered restore modified target tree")
    return {
        "tamperDir": tamper_root.name,
        "tamperedRel": "payload/world/level.dat",
        "verifyExit": verify["exitCode"],
        "verifyStdout": verify["stdout"].strip(),
        "verifyLocalized": expect_error in verify_text,
        "restoreExit": restore["exitCode"],
        "restoreStderr": restore["stderr"].strip(),
        "restoreRefused": "manifest verification failed; refusing to restore" in restore_text,
        "restoreLocalized": expect_error in restore_text,
        "targetUnchanged": unchanged,
        "destroyedDigest": destroyed_digest,
    }


def do_restore(backup_dir: pathlib.Path, work: pathlib.Path, roots: list[str],
               nonmanaged_marker: pathlib.Path, destroyed_digest: str,
               mysql_args: list[str] | None = None, expect_mysql: str = "none",
               attempt_no_flags: bool = False) -> dict[str, object]:
    dry = run_cli(["restore", str(backup_dir), "--server-dir", str(work)] + (mysql_args or []))
    dry_fields = parse_restore_output(str(dry["stdout"]))
    require(dry["exitCode"] == 0 and dry_fields["kind"] == "DRY-RUN", f"dry-run failed: {dry}")
    require(state_digest(work, roots) == destroyed_digest, "dry-run modified target tree")
    result: dict[str, object] = {
        "dryRunExit": dry["exitCode"],
        "dryRunOutput": str(dry["stdout"]).strip(),
        "dryRunFields": dry_fields,
        "dryRunTargetUnchanged": True,
    }
    if attempt_no_flags:
        refused = run_cli(["restore", str(backup_dir), "--server-dir", str(work), "--apply"])
        text = str(refused["text"])
        require(refused["exitCode"] == 1 and "backup contains a MySQL dump" in text,
                f"mysql restore without flags not refused: {refused}")
        require(state_digest(work, roots) == destroyed_digest, "refused mysql restore modified target tree")
        result["refusedWithoutFlags"] = {
            "exitCode": refused["exitCode"], "stderr": refused["stderr"].strip(),
            "messagePresent": "backup contains a MySQL dump" in text,
            "targetUnchanged": True,
        }
    args = ["restore", str(backup_dir), "--server-dir", str(work), "--apply"] + (mysql_args or [])
    applied = run_cli(args)
    fields = parse_restore_output(str(applied["stdout"]))
    require(applied["exitCode"] == 0 and fields["kind"] == "OK" and fields.get("mysqlValue") == expect_mysql,
            f"restore apply failed: {applied}")
    manifest = json.loads((backup_dir / "manifest.json").read_text(encoding="utf-8"))
    expected = {item["path"]: (item["bytes"], item["sha256"]) for item in manifest["files"]}
    actual = snapshot_roots(work, roots)
    files_exact = actual == expected
    require(files_exact, "restored managed files differ from manifest")
    extras_removed = all(not (work / root / "stray-after-destroy.txt").exists() for root in roots)
    require(extras_removed, "stray managed files not removed by restore")
    nonmanaged_ok = nonmanaged_marker.is_file() and nonmanaged_marker.read_text(encoding="utf-8") == "keep\n"
    require(nonmanaged_ok, "non-managed plugin marker lost after restore")
    leftovers = sorted(p.name for p in work.iterdir() if p.name.startswith(".octant-restore-"))
    require(not leftovers, f"restore leftovers present: {leftovers}")
    result.update({
        "applyExit": applied["exitCode"],
        "applyOutput": str(applied["stdout"]).strip(),
        "applyFields": fields,
        "filesExact": files_exact,
        "restoredFiles": len(actual),
        "expectedFiles": len(expected),
        "extrasRemoved": extras_removed,
        "nonManagedPreserved": nonmanaged_ok,
        "leftovers": leftovers,
        "mysqlMode": fields.get("mysqlValue"),
    })
    return result


def run_sqlite_platform(key: str, platform: str, template: pathlib.Path, work: pathlib.Path,
                        logs: pathlib.Path, out: pathlib.Path, java: pathlib.Path,
                        core: pathlib.Path, probe: pathlib.Path, spigot: bool,
                        used_ports: set[int]) -> dict[str, object]:
    print(f"[phase] {key}: prepare", flush=True)
    port = pick_port(used_ports)
    if spigot:
        prepare_spigot(template, work, port)
    else:
        prepare_paper(template, work, port)
    install_jars(work, core, probe)
    nonmanaged = work / "plugins" / "OtherPlugin" / "keep.txt"
    nonmanaged.parent.mkdir(parents=True, exist_ok=True)
    nonmanaged.write_text("keep\n", encoding="utf-8", newline="\n")
    server = Server(key, work, logs, java)
    info: dict[str, object] = {
        "platform": platform,
        "template": str(template),
        "port": port,
        "spigot": spigot,
        "startup": {},
    }
    try:
        # ---------- initial run ----------
        startup = server.start(f"{key}-initial")
        info["startup"]["initial"] = startup
        print(f"[phase] {key}: started initial wall={startup['wallSec']}s", flush=True)
        server.wait_line(r"Octant ready:", start=0, timeout=30)
        storage_line = server.wait_line(r"Data storage ready: sqlite", start=0, timeout=20)[1]
        data_probe = wait_data_probe(server, 0, "<missing>")
        doctor = wait_doctor(server)
        preflt = wait_preflight(server)
        backup_dir_path = work / "backups"
        backups_created = backup_dir_path.exists()
        require(not backups_created, "preflight created backups directory (must be read-only)")
        require(preflt["checks"]["backup"]["level"] == "WARN"
                and "state=missing" in str(preflt["checks"]["backup"]["detail"]),
                f"{key}: preflight backup check expected WARN state=missing: {preflt}")
        require(preflt["checks"]["folder"]["level"] == "PASS", f"{key}: preflight folder not PASS: {preflt}")
        wal_file = work / "plugins/Octant/data/octant.db-wal"
        wal_live = wal_file.stat().st_size if wal_file.exists() else 0
        wal_check = preflt["checks"]["wal"]
        if wal_check["level"] == "WARN":
            require("state=residual" in str(wal_check["detail"]) and wal_live > 0,
                    f"{key}: preflight wal WARN inconsistent with disk: {wal_check} live={wal_live}")
        else:
            require("state=clean" in str(wal_check["detail"]) and wal_live == 0,
                    f"{key}: preflight wal PASS inconsistent with disk: {wal_check} live={wal_live}")
        flush = wait_flush(server)
        stop = server.stop()
        require(stop["exitCode"] == 0 and not stop["killed"], f"{key}: initial stop abnormal: {stop}")
        db = work / "plugins/Octant/data/octant.db"
        require(db.is_file(), f"{key}: sqlite db missing after initial stop")
        wal_after_stop = (db.parent / "octant.db-wal").stat().st_size if (db.parent / "octant.db-wal").exists() else 0
        info["initial"] = {
            "startup": startup,
            "storageLine": storage_line,
            "dataProbe": data_probe,
            "doctor": doctor,
            "preflight": preflt,
            "preflightBackupMissing": True,
            "preflightCreatedBackupsDir": backups_created,
            "walBytesAtPreflight": wal_live,
            "flush": flush,
            "stop": stop,
            "dbFile": {"bytes": db.stat().st_size, "sha256": sha256_file(db)},
            "walAfterStopBytes": wal_after_stop,
        }
        print(f"[phase] {key}: initial doctor PASS={doctor['passes']} preflight={preflt['header']['verdict']}", flush=True)

        # ---------- cold backup ----------
        roots = [root for root in DEFAULT_ROOTS if (work / root).is_dir()]
        require("plugins/Octant" in roots and "world" in roots, f"{key}: unexpected roots {roots}")
        before = snapshot_roots(work, roots)
        label = key.split("-")[0] + key.split("-")[1]
        backup_cli = run_cli(["backup", "--server-dir", str(work), "--label", label, "--retention", "2"])
        require(backup_cli["exitCode"] == 0, f"{key}: backup failed: {backup_cli}")
        fields = parse_backup_line(str(backup_cli["stdout"]))
        backup_dir = work / "backups" / "octant" / str(fields["name"])
        require(backup_dir.is_dir(), f"{key}: backup dir missing: {backup_dir}")
        after = snapshot_roots(work, roots)
        source_unchanged = before == after
        require(source_unchanged, f"{key}: backup modified source tree")
        verify_cli = run_cli(["verify", str(backup_dir)])
        verify_fields = parse_verify_output(str(verify_cli["stdout"]))
        require(verify_cli["exitCode"] == 0 and verify_fields.get("ok") is True, f"{key}: verify failed: {verify_cli}")
        independent = independent_verify_backup(backup_dir)
        manifest_path = backup_dir / "manifest.json"
        require(independent["manifestSha256"] == sha256_file(manifest_path)
                and independent["manifestSha256"] == fields.get("manifestSha256"),
                f"{key}: manifest sha mismatch")
        require(fields.get("files") == independent["fileCount"] and fields.get("bytes") == independent["totalBytes"],
                f"{key}: backup output counts mismatch")
        require(verify_fields.get("files") == independent["fileCount"]
                and verify_fields.get("bytes") == independent["totalBytes"], f"{key}: verify counts mismatch")
        temp_leftovers = sorted(p.name for p in (work / "backups" / "octant").iterdir() if p.name.startswith(".tmp-"))
        require(not temp_leftovers, f"{key}: backup temp leftovers {temp_leftovers}")
        backup_info = {
            "name": fields["name"],
            "label": label,
            "dir": str(backup_dir),
            "rel": backup_dir.relative_to(out).as_posix(),
            "output": str(backup_cli["stdout"]).strip(),
            "fields": fields,
            "verifyOutput": str(verify_cli["stdout"]).strip(),
            "verifyFields": verify_fields,
            "manifestSha256": independent["manifestSha256"],
            "fileCount": independent["fileCount"],
            "totalBytes": independent["totalBytes"],
            "roots": independent["roots"],
            "dbEntry": independent["manifest"].get("db"),
            "topLevel": independent["topLevel"],
            "sourceUnchanged": source_unchanged,
            "sourceSnapshotFiles": len(before),
            "tempLeftovers": temp_leftovers,
            "capturedAt": independent["manifest"].get("capturedAt"),
            "schemaVersion": independent["manifest"].get("schemaVersion"),
            "manifestTool": independent["manifest"].get("tool"),
            "manifestToolVersion": independent["manifest"].get("toolVersion"),
            "mysqlEntry": independent["manifest"].get("mysql"),
            "elapsedSec": backup_cli["elapsedSec"],
        }
        info["backup"] = backup_info
        print(f"[phase] {key}: backup OK files={independent['fileCount']} bytes={independent['totalBytes']}", flush=True)

        # ---------- destroy + tamper refusal + restore ----------
        destroyed = destroy_managed(work, roots, nonmanaged)
        require(destroyed["dbGone"] and destroyed["levelGone"], f"{key}: destroy incomplete: {destroyed}")
        destroyed_digest = state_digest(work, roots)
        tamper_root = out / "tamper" / f"{key}-tampered"
        tamper = run_tamper_check(backup_dir, work, roots, tamper_root, destroyed_digest, nonmanaged)
        print(f"[phase] {key}: tampered restore refused/localized", flush=True)
        restore = do_restore(backup_dir, work, roots, nonmanaged, destroyed_digest)
        info["destroyed"] = destroyed
        info["tamper"] = tamper
        info["restore"] = restore
        print(f"[phase] {key}: restore OK files={restore['restoredFiles']}", flush=True)

        # ---------- restart after restore ----------
        startup2 = server.start(f"{key}-restored")
        info["startup"]["restored"] = startup2
        server.wait_line(r"Octant ready:", start=0, timeout=30)
        storage_line2 = server.wait_line(r"Data storage ready: sqlite", start=0, timeout=20)[1]
        data_probe2 = wait_data_probe(server, 0, "one")
        doctor2 = wait_doctor(server)
        preflt2 = wait_preflight(server)
        require(preflt2["checks"]["folder"]["level"] == "PASS", f"{key}: post-restore folder not PASS: {preflt2}")
        require(preflt2["checks"]["backup"]["level"] == "PASS"
                and "state=fresh" in str(preflt2["checks"]["backup"]["detail"])
                and f"latest={fields['name']}" in str(preflt2["checks"]["backup"]["detail"]),
                f"{key}: post-restore backup not fresh/latest: {preflt2}")
        wal_file2 = work / "plugins/Octant/data/octant.db-wal"
        wal_live2 = wal_file2.stat().st_size if wal_file2.exists() else 0
        wal_check2 = preflt2["checks"]["wal"]
        if wal_check2["level"] == "WARN":
            require("state=residual" in str(wal_check2["detail"]) and wal_live2 > 0,
                    f"{key}: post-restore wal WARN inconsistent: {wal_check2} live={wal_live2}")
        else:
            require("state=clean" in str(wal_check2["detail"]) and wal_live2 == 0,
                    f"{key}: post-restore wal PASS inconsistent: {wal_check2} live={wal_live2}")
        levels = [str(check["level"]) for check in preflt2["checks"].values()]
        expected_verdict = "FAIL" if "FAIL" in levels else ("WARN" if "WARN" in levels else "PASS")
        require(preflt2["header"]["verdict"] == expected_verdict,
                f"{key}: post-restore preflight verdict inconsistent: {preflt2}")
        flush2 = wait_flush(server)
        stop2 = server.stop()
        require(stop2["exitCode"] == 0 and not stop2["killed"], f"{key}: restored stop abnormal: {stop2}")
        db2 = work / "plugins/Octant/data/octant.db"
        wal_after_stop2 = (db2.parent / "octant.db-wal").stat().st_size if (db2.parent / "octant.db-wal").exists() else 0
        info["postRestore"] = {
            "startup": startup2,
            "storageLine": storage_line2,
            "dataProbe": data_probe2,
            "doctor": doctor2,
            "preflight": preflt2,
            "preflightWalBytesAtCheck": wal_live2,
            "flush": flush2,
            "stop": stop2,
            "dbFile": {"bytes": db2.stat().st_size, "sha256": sha256_file(db2)},
            "walAfterStopBytes": wal_after_stop2,
        }
        print(f"[phase] {key}: post-restore doctor PASS={doctor2['passes']} preflight={preflt2['header']['verdict']} wal={wal_check2['level']}", flush=True)
        return info
    finally:
        if server.is_running():
            try:
                server.stop(timeout=30)
            except Exception:
                if server.proc is not None:
                    server.proc.kill()
                    try:
                        server.proc.wait(timeout=10)
                    except Exception:
                        pass
            server.proc = None


def run_retention_live(info: dict[str, object], work: pathlib.Path, out: pathlib.Path, port: int) -> dict[str, object]:
    retention_root = out / "retention-root"
    remove_path(retention_root)
    runs: list[dict[str, object]] = []
    for label in ("ret1", "ret2", "ret3"):
        cli = run_cli(["backup", "--server-dir", str(work), "--backup-root", str(retention_root),
                       "--label", label, "--retention", "2"])
        require(cli["exitCode"] == 0, f"retention backup {label} failed: {cli}")
        fields = parse_backup_line(str(cli["stdout"]))
        runs.append({"label": label, "name": fields["name"], "fields": fields,
                     "output": str(cli["stdout"]).strip(), "elapsedSec": cli["elapsedSec"]})
    last = runs[-1]
    names = [str(run["name"]) for run in runs]
    pruned = str(last["fields"].get("pruned"))
    require(pruned == "1" and last["fields"].get("remaining") == 2,
            f"retention did not prune expected: {last}")
    pruned_line = next((line for line in str(last["output"]).splitlines() if line.startswith("backup-pruned: ")), "")
    oldest = names[0]
    require(oldest in pruned_line, f"retention pruned wrong backup: {pruned_line} expected {oldest}")
    oldest_removed = not (retention_root / oldest).exists()
    require(oldest_removed, f"oldest backup still exists: {oldest}")
    remaining = [name for name in names[1:]]
    verify_results = []
    for name in remaining:
        require((retention_root / name).is_dir(), f"remaining backup missing: {name}")
        cli = run_cli(["verify", str(retention_root / name)])
        parsed = parse_verify_output(str(cli["stdout"]))
        require(cli["exitCode"] == 0 and parsed.get("ok") is True, f"remaining backup verify failed: {name}")
        verify_results.append({"name": name, "output": str(cli["stdout"]).strip(), "fields": parsed})
    return {
        "backupRoot": str(retention_root),
        "backupRootRel": retention_root.relative_to(out).as_posix(),
        "runs": runs,
        "names": names,
        "prunedLine": pruned_line,
        "prunedCount": 1,
        "remaining": 2,
        "oldestName": oldest,
        "oldestRemoved": oldest_removed,
        "remainingVerified": verify_results,
        "verifyOk": True,
    }


class MySqlInstance:
    def __init__(self, base_bin: pathlib.Path, root: pathlib.Path, logs: pathlib.Path, port: int):
        self.bin = base_bin
        self.base = base_bin.parent
        self.root = root
        self.logs = logs
        self.port = port
        self.data = root / "data"
        self.proc: subprocess.Popen[bytes] | None = None

    def port_in_use(self) -> bool:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.settimeout(0.5)
            return sock.connect_ex(("127.0.0.1", self.port)) == 0

    def version(self) -> str:
        result = subprocess.run([str(self.bin / "mysqld.exe"), "--version"], capture_output=True,
                                text=True, encoding="utf-8", errors="replace")
        return (result.stdout or result.stderr or "").strip()

    def initialize(self) -> None:
        if self.port_in_use():
            raise DrillError(f"MySQL port {self.port} already in use; refusing to touch existing instance")
        reset_dir(self.root)
        cmd = [str(self.bin / "mysqld.exe"), "--no-defaults", "--initialize-insecure",
               f"--basedir={self.base}", f"--datadir={self.data}", "--console"]
        result = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
        (self.root / "initialize.log").write_text((result.stdout or "") + (result.stderr or ""), encoding="utf-8")
        require(result.returncode == 0, f"mysqld --initialize-insecure failed: {(result.stderr or result.stdout)[-800:]}")

    def start(self, timeout: int = 60) -> None:
        if self.port_in_use():
            raise DrillError(f"MySQL port {self.port} already in use before start")
        self.logs.mkdir(parents=True, exist_ok=True)
        cmd = [str(self.bin / "mysqld.exe"), "--no-defaults", f"--basedir={self.base}",
               f"--datadir={self.data}", f"--port={self.port}", "--bind-address=127.0.0.1",
               "--mysqlx=0", "--skip-log-bin", f"--pid-file={self.root / 'mysqld.pid'}",
               f"--log-error={self.logs / 'mysql-error.log'}"]
        self.proc = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                error_log = (self.logs / "mysql-error.log").read_text(encoding="utf-8", errors="replace")[-1500:]
                raise DrillError(f"mysqld exited early code={self.proc.returncode}: {error_log}")
            if self.ping():
                return
            time.sleep(0.5)
        raise DrillError(f"mysqld not ready within {timeout}s")

    def ping(self) -> bool:
        result = subprocess.run(
            [str(self.bin / "mysqladmin.exe"), "--no-defaults", "-h127.0.0.1", f"-P{self.port}", "-uroot", "ping"],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=10)
        return result.returncode == 0

    def shutdown(self, timeout: int = 30) -> None:
        try:
            subprocess.run([str(self.bin / "mysqladmin.exe"), "--no-defaults", "-h127.0.0.1",
                            f"-P{self.port}", "-uroot", "shutdown"], capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=30)
        except Exception:
            pass
        if self.proc is not None:
            try:
                self.proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                try:
                    self.proc.wait(timeout=10)
                except Exception:
                    pass
            finally:
                self.proc = None
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline and self.port_in_use():
            time.sleep(0.2)

    def query(self, sql: str) -> tuple[int, str]:
        result = subprocess.run(
            [str(self.bin / "mysql.exe"), "--no-defaults", "-h127.0.0.1", f"-P{self.port}", "-uroot",
             "--default-character-set=utf8mb4", "-N", "-B", "-e", sql],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
        return result.returncode, ((result.stdout or "") + (result.stderr or "")).strip()


def run_mysql_platform(out: pathlib.Path, logs: pathlib.Path, java21: pathlib.Path,
                       used_ports: set[int]) -> dict[str, object]:
    print("[phase] mysql: initialize isolated instance", flush=True)
    work = out / "work" / "spigot-121-mysql"
    mysql_root = out / "mysql"
    mysql = MySqlInstance(MYSQL_BIN, mysql_root, logs, MYSQL_PORT)
    port = pick_port(used_ports)
    info: dict[str, object] = {
        "platform": "spigot-1.21.11",
        "database": MYSQL_DATABASE,
        "port": MYSQL_PORT,
        "serverPort": port,
        "isolatedInstance": True,
        "serverVersion": mysql.version(),
        "note": "项目自有隔离实例；不连接、不操作本机既有 3307/其他实例",
    }
    server = Server("spigot-mysql", work, logs, java21)
    mysql_started = False
    try:
        require(MYSQL_BIN.is_dir(), f"missing MySQL bin: {MYSQL_BIN}")
        for name in ("mysqld.exe", "mysql.exe", "mysqladmin.exe", "mysqldump.exe"):
            require((MYSQL_BIN / name).is_file(), f"missing MySQL binary {MYSQL_BIN / name}")
        mysql.initialize()
        prepare_spigot(SPIGOT_121_TEMPLATE, work, port, mysql_port=MYSQL_PORT)
        install_jars(work, CORE_121, PROBE_ALPHA)
        nonmanaged = work / "plugins" / "OtherPlugin" / "keep.txt"
        nonmanaged.parent.mkdir(parents=True, exist_ok=True)
        nonmanaged.write_text("keep\n", encoding="utf-8", newline="\n")
        mysql.start()
        mysql_started = True
        code, version_out = mysql.query("SELECT VERSION()")
        require(code == 0 and version_out, f"mysql SELECT VERSION failed: {version_out}")
        info["runningVersion"] = version_out.splitlines()[0]

        print("[phase] mysql: spigot initial start", flush=True)
        startup = server.start("spigot-mysql-initial")
        storage_line = server.wait_line(
            r"Data storage ready: mysql 127\.0\.0\.1:3318/octant_drill15", start=0, timeout=30)[1]
        require("(pool=4, prefix=octant_)" in storage_line, f"unexpected storage line: {storage_line}")
        data_probe = wait_data_probe(server, 0, "<missing>")
        doctor = wait_doctor(server)
        preflt = wait_preflight(server)
        require(not (work / "backups").exists(), "mysql preflight created backups directory")
        require(preflt["checks"]["backup"]["level"] == "WARN"
                and "state=missing" in str(preflt["checks"]["backup"]["detail"]),
                f"mysql initial preflight backup not missing: {preflt}")
        require(preflt["checks"]["wal"]["level"] == "PASS"
                and "wal=not-applicable" in str(preflt["checks"]["wal"]["detail"]),
                f"mysql preflight wal should be not-applicable: {preflt}")
        flush = wait_flush(server)
        code, row_out = mysql.query(
            f"SELECT COUNT(*) FROM `{MYSQL_DATABASE}`.`octant_entries` WHERE domain='probealpha' AND repository='records';")
        require(code == 0 and row_out.strip() == "1", f"mysql initial probe row unexpected: {row_out}")
        code, payload_out = mysql.query(
            f"SELECT payload FROM `{MYSQL_DATABASE}`.`octant_entries` WHERE domain='probealpha' AND repository='records' AND entry_id='persist';")
        require(code == 0 and payload_out.strip() == "one", f"mysql initial probe payload unexpected: {payload_out}")
        stop = server.stop()
        require(stop["exitCode"] == 0 and not stop["killed"], f"mysql initial stop abnormal: {stop}")
        info["initial"] = {
            "startup": startup, "storageLine": storage_line, "dataProbe": data_probe,
            "doctor": doctor, "preflight": preflt, "preflightCreatedBackupsDir": False,
            "flush": flush, "rowCount": 1, "probePayload": "one", "stop": stop,
        }
        print(f"[phase] mysql: initial doctor PASS={doctor['passes']} preflight={preflt['header']['verdict']}", flush=True)

        # ---------- backup with mysqldump ----------
        roots = [root for root in DEFAULT_ROOTS if (work / root).is_dir()]
        before = snapshot_roots(work, roots)
        mysqldump = str(MYSQL_BIN / "mysqldump.exe")
        backup_cli = run_cli([
            "backup", "--server-dir", str(work), "--label", "mysql", "--retention", "2",
            "--mysqldump", mysqldump, "--mysql-host", "127.0.0.1", "--mysql-port", str(MYSQL_PORT),
            "--mysql-user", "root", "--mysql-database", MYSQL_DATABASE,
        ])
        require(backup_cli["exitCode"] == 0, f"mysql backup failed: {backup_cli}")
        fields = parse_backup_line(str(backup_cli["stdout"]))
        require(str(fields.get("mysql", "")).startswith("dump:"), f"mysql backup output missing dump: {fields}")
        backup_dir = work / "backups" / "octant" / str(fields["name"])
        require(backup_dir.is_dir(), f"mysql backup dir missing: {backup_dir}")
        after = snapshot_roots(work, roots)
        require(before == after, "mysql backup modified source tree")
        verify_cli = run_cli(["verify", str(backup_dir)])
        verify_fields = parse_verify_output(str(verify_cli["stdout"]))
        require(verify_cli["exitCode"] == 0 and verify_fields.get("ok") is True, f"mysql backup verify failed: {verify_cli}")
        independent = independent_verify_backup(backup_dir)
        require(independent["mysql"] is not None, "mysql manifest entry missing")
        mysql_entry = independent["mysql"]
        require(str(fields.get("mysql")) == f"dump:{mysql_entry['bytes']}:{mysql_entry['sha256']}",
                f"mysql backup output dump mismatch: {fields.get('mysql')}")
        require(mysql_entry["hasSchemaDdl"] and mysql_entry["hasEntriesDdl"]
                and mysql_entry["insertStatements"] >= 1 and mysql_entry["containsProbeRow"],
                f"mysql dump content invalid: {mysql_entry}")
        require(independent["manifestSha256"] == fields.get("manifestSha256"), "mysql manifest sha mismatch")
        info["backup"] = {
            "name": fields["name"], "label": "mysql", "dir": str(backup_dir),
            "rel": backup_dir.relative_to(out).as_posix(), "output": str(backup_cli["stdout"]).strip(),
            "fields": fields, "verifyOutput": str(verify_cli["stdout"]).strip(), "verifyFields": verify_fields,
            "manifestSha256": independent["manifestSha256"], "fileCount": independent["fileCount"],
            "totalBytes": independent["totalBytes"], "roots": independent["roots"],
            "mysqlEntry": mysql_entry, "manifestMysql": independent["manifest"].get("mysql"),
            "topLevel": independent["topLevel"], "sourceUnchanged": before == after,
            "sourceSnapshotFiles": len(before),
            "tempLeftovers": sorted(p.name for p in (work / "backups" / "octant").iterdir()
                                    if p.name.startswith(".tmp-")),
            "dbEntry": independent["manifest"].get("db"), "elapsedSec": backup_cli["elapsedSec"],
            "schemaVersion": independent["manifest"].get("schemaVersion"),
            "manifestTool": independent["manifest"].get("tool"),
            "manifestToolVersion": independent["manifest"].get("toolVersion"),
            "capturedAt": independent["manifest"].get("capturedAt"),
            "dumpFile": str(backup_dir / mysql_entry["dump"]),
        }
        print(f"[phase] mysql: backup OK dump={mysql_entry['bytes']}B sha={mysql_entry['sha256'][:12]}", flush=True)

        # ---------- destroy DB + files, refuse without flags, restore ----------
        code, drop_out = mysql.query(f"DROP DATABASE IF EXISTS `{MYSQL_DATABASE}`")
        require(code == 0, f"DROP DATABASE failed: {drop_out}")
        code, exists_out = mysql.query(f"SHOW DATABASES LIKE '{MYSQL_DATABASE}'")
        require(code == 0 and exists_out.strip() == "", f"database still exists after drop: {exists_out}")
        destroyed = destroy_managed(work, roots, nonmanaged)
        require(destroyed["dbGone"] and destroyed["levelGone"], f"mysql destroy incomplete: {destroyed}")
        destroyed_digest = state_digest(work, roots)
        restore = do_restore(
            backup_dir, work, roots, nonmanaged, destroyed_digest,
            mysql_args=["--mysql", str(MYSQL_BIN / "mysql.exe"), "--mysql-host", "127.0.0.1",
                        "--mysql-port", str(MYSQL_PORT), "--mysql-user", "root",
                        "--mysql-database", MYSQL_DATABASE, "--mysql-recreate-database"],
            expect_mysql="imported", attempt_no_flags=True)
        code, db_exists = mysql.query(f"SHOW DATABASES LIKE '{MYSQL_DATABASE}'")
        require(code == 0 and db_exists.strip() == MYSQL_DATABASE, f"database not recreated: {db_exists}")
        code, row_out = mysql.query(
            f"SELECT COUNT(*) FROM `{MYSQL_DATABASE}`.`octant_entries` WHERE domain='probealpha' AND repository='records';")
        require(code == 0 and row_out.strip() == "1", f"mysql row not restored: {row_out}")
        code, payload_out = mysql.query(
            f"SELECT payload FROM `{MYSQL_DATABASE}`.`octant_entries` WHERE domain='probealpha' AND repository='records' AND entry_id='persist';")
        require(code == 0 and payload_out.strip() == "one", f"mysql payload not restored: {payload_out}")
        code, schema_out = mysql.query(
            f"SELECT version FROM `{MYSQL_DATABASE}`.`octant_schema` ORDER BY version DESC LIMIT 1;")
        require(code == 0 and schema_out.strip() == "1", f"mysql schema version unexpected: {schema_out}")
        info["destroyed"] = {"databaseDropped": True, **destroyed}
        info["restore"] = {**restore, "rowCountAfterRestore": 1, "probePayloadRestored": "one",
                           "schemaVersionRestored": 1}
        print("[phase] mysql: restore with mysql import OK", flush=True)

        # ---------- restart after restore ----------
        startup2 = server.start("spigot-mysql-restored")
        storage_line2 = server.wait_line(
            r"Data storage ready: mysql 127\.0\.0\.1:3318/octant_drill15", start=0, timeout=30)[1]
        data_probe2 = wait_data_probe(server, 0, "one")
        doctor2 = wait_doctor(server)
        preflt2 = wait_preflight(server)
        require(preflt2["checks"]["backup"]["level"] == "PASS"
                and "state=fresh" in str(preflt2["checks"]["backup"]["detail"])
                and f"latest={fields['name']}" in str(preflt2["checks"]["backup"]["detail"]),
                f"mysql post-restore backup not fresh: {preflt2}")
        require(preflt2["checks"]["wal"]["level"] == "PASS"
                and "wal=not-applicable" in str(preflt2["checks"]["wal"]["detail"]),
                f"mysql post-restore wal not not-applicable: {preflt2}")
        levels = [str(check["level"]) for check in preflt2["checks"].values()]
        expected_verdict = "FAIL" if "FAIL" in levels else ("WARN" if "WARN" in levels else "PASS")
        require(preflt2["header"]["verdict"] == expected_verdict,
                f"mysql post-restore preflight verdict inconsistent: {preflt2}")
        flush2 = wait_flush(server)
        stop2 = server.stop()
        require(stop2["exitCode"] == 0 and not stop2["killed"], f"mysql restored stop abnormal: {stop2}")
        code, final_count = mysql.query(
            f"SELECT COUNT(*) FROM `{MYSQL_DATABASE}`.`octant_entries` WHERE domain='probealpha' AND repository='records';")
        require(code == 0 and final_count.strip() == "1", f"mysql final row count unexpected: {final_count}")
        info["postRestore"] = {
            "startup": startup2, "storageLine": storage_line2, "dataProbe": data_probe2,
            "doctor": doctor2, "preflight": preflt2, "flush": flush2, "stop": stop2,
            "finalRowCount": 1, "finalProbePayload": payload_out.strip(),
        }
        print(f"[phase] mysql: post-restore doctor PASS={doctor2['passes']} preflight={preflt2['header']['verdict']}", flush=True)
        return info
    finally:
        if server.is_running():
            try:
                server.stop(timeout=30)
            except Exception:
                if server.proc is not None:
                    server.proc.kill()
                    try:
                        server.proc.wait(timeout=10)
                    except Exception:
                        pass
            server.proc = None
        if mysql_started or mysql.port_in_use() or (mysql.proc is not None and mysql.proc.poll() is None):
            try:
                mysql.shutdown()
            except Exception as error:
                print(f"[warn] mysql shutdown cleanup failed: {error}", file=sys.stderr)
        info["mysqlShutdown"] = not mysql.port_in_use()


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Octant 冷备自动化 / 预检四端 + MySQL 真实演练")
    parser.add_argument("--out", default=str(RUNTIME / "backup-drill"))
    parser.add_argument("--paper121-template", default=None)
    parser.add_argument("--paper263-template", default=None)
    parser.add_argument("--spigot121-template", default=None)
    parser.add_argument("--spigot263-template", default=None)
    parser.add_argument("--skip-mysql", action="store_true")
    parser.add_argument("--java21-home", default=r"F:\System\java\jdk-21.0.6")
    parser.add_argument("--java26-home", default=r"F:\System\java\jdk-25.0.2")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    args = parse_args(argv)
    out = common.resolve_input(args.out)
    out.mkdir(parents=True, exist_ok=True)
    java21 = java_from_home(common.resolve_input(args.java21_home))
    java26 = java_from_home(common.resolve_input(args.java26_home))
    templates = {
        "paper-1.21.11": common.resolve_input(args.paper121_template) if args.paper121_template else PAPER_121_TEMPLATE,
        "paper-26.3": common.resolve_input(args.paper263_template) if args.paper263_template else PAPER_263_TEMPLATE,
        "spigot-1.21.11": common.resolve_input(args.spigot121_template) if args.spigot121_template else SPIGOT_121_TEMPLATE,
        "spigot-26.3": common.resolve_input(args.spigot263_template) if args.spigot263_template else SPIGOT_263_TEMPLATE,
    }
    for label, path in (
        ("core121", CORE_121), ("core26", CORE_26), ("probeAlpha", PROBE_ALPHA),
        ("libsZip", LIBS_ZIP), ("backupScript", BACKUP_SCRIPT),
    ):
        if not path.is_file():
            print(f"backup-drill: FAILED (missing {label}: {path})", file=sys.stderr)
            return 2
    for name in ("work", "logs", "tamper", "mysql", "retention-root", "logs"):
        remove_path(out / name)
    logs = out / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    result: dict[str, object] = {
        "schemaVersion": 1,
        "tool": "octant-backup-drill",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": False,
        "environment": {
            "host": socket.gethostname(),
            "python": sys.version.split()[0],
            "platform": sys.platform,
            "java21": str(java21),
            "java26": str(java26),
            "backupScript": "tools/octant-backup.py",
            "backupScriptSha256": sha256_file(BACKUP_SCRIPT),
        },
        "artifacts": {
            "core121": {"path": "dist/1.3.0/Octant-1.3.0-mc1.21.jar", "sha256": sha256_file(CORE_121)},
            "core26": {"path": "dist/1.3.0/Octant-1.3.0-mc26.jar", "sha256": sha256_file(CORE_26)},
            "probeAlpha": {"path": "dist/1.3.0/dev/probe-alpha-1.3.0.jar", "sha256": sha256_file(PROBE_ALPHA)},
            "libsZip": {"path": "dist/1.3.0/Octant-1.3.0-libs.zip", "sha256": sha256_file(LIBS_ZIP)},
        },
        "platforms": {},
        "mysql": None,
        "errors": [],
    }
    used_ports: set[int] = {MYSQL_PORT}
    started = time.monotonic()
    code = 0
    try:
        specs = [
            ("paper-1.21.11", "paper-1.21.11", "paper-1.21.11", CORE_121, java21, False),
            ("paper-26.3", "paper-26.3", "paper-26.3", CORE_26, java26, False),
            ("spigot-1.21.11", "spigot-1.21.11", "spigot-1.21.11", CORE_121, java21, True),
            ("spigot-26.3", "spigot-26.3", "spigot-26.3", CORE_26, java26, True),
        ]
        for key, platform, tpl_key, core, java, spigot in specs:
            work = out / "work" / key
            platform_result = run_sqlite_platform(
                key, platform, templates[tpl_key], work, logs, out, java, core, PROBE_ALPHA,
                spigot, used_ports)
            result["platforms"][key] = platform_result
            if key == "paper-1.21.11":
                print("[phase] paper-1.21.11: live retention rotation", flush=True)
                platform_result["retention"] = run_retention_live(
                    platform_result, work, out, int(platform_result["port"]))
                print("[phase] paper-1.21.11: retention OK", flush=True)
        if args.skip_mysql:
            result["mysql"] = {"skipped": True, "reason": "--skip-mysql"}
        else:
            result["mysql"] = run_mysql_platform(out, logs, java21, used_ports)
        result["passed"] = True
    except DrillError as error:
        result["errors"].append(str(error))
        print(f"backup-drill: FAILED: {error}", file=sys.stderr)
        code = 1
    except Exception as error:  # noqa: BLE001
        result["errors"].append(f"{type(error).__name__}: {error}")
        print(f"backup-drill: FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        code = 1
    result["elapsedSec"] = round(time.monotonic() - started, 3)
    (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if code == 0:
        print(f"backup-drill: OK platforms={len(result['platforms'])} elapsed={result['elapsedSec']}s", flush=True)
    return code


if __name__ == "__main__":
    sys.exit(main())
