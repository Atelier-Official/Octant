#!/usr/bin/env python3
"""真实服务端性能与长稳采集编排器（轮 13）。

在干净或复用工作目录启动 Paper/Spigot × 1.21.11/26.3，部署当前 Octant 构件与
probe-alpha，使用 mineflayer 机器人把真实玩家送入服务端，再通过服务端控制台
触发 probe-alpha 的 perf / perf-menu / perf-soak 命令并采集日志与 JSON。

依赖：本机 Java 21、Python 3.10+、Node.js 与 .runtime-test/bot/node_modules 里的
mineflayer；26.3 端需要 .runtime-test/viaproxy/ViaProxy.jar。脚本不访问网络，
不读取任何令牌或账号信息；服务端全离线模式，只监听 127.0.0.1。

典型用法：
  python tools/run-perf-round.py --server paper-1.21.11 --mode probe \
      --probe-jar probe-alpha/build/libs/probe-alpha-1.3.0.jar --out .runtime-test/perf-round13
  python tools/run-perf-round.py --server paper-1.21.11 --mode soak --soak-seconds 1800 \
      --probe-jar dist/1.3.0/dev/probe-alpha-1.3.0.jar --out .runtime-test/perf-round13
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import platform
import queue
import re
import shutil
import socket
import subprocess
import sys
import threading
import time
from typing import Any

import verify_common as common

REPO_ROOT = common.REPO_ROOT
RUNTIME = REPO_ROOT / ".runtime-test"


def _current_version() -> str:
    text = (REPO_ROOT / "gradle.properties").read_text(encoding="utf-8")
    match = re.search(r"^octantVersion=(.+)$", text, re.MULTILINE)
    if not match:
        raise SystemExit("octantVersion not found in gradle.properties")
    return match.group(1).strip()


VERSION = _current_version()
# 服务端自身运行时缓存（非世界/插件/配置）：从模板目录预置到全新工作目录，
# 避免把 Maven/Paper 首次下载耗时算进“冷启动”，并保证离线可复现。
RUNTIME_CACHE_DIRS = ("cache", "libraries", "versions", "bundler", ".paper")

PROFILES: dict[str, dict[str, Any]] = {
    "paper-1.21.11": {
        "platform": "Paper", "mc": "1.21.11", "line": "1.21", "template": "paper-1.21.11",
        "core": f"dist/{VERSION}/Octant-{VERSION}-mc1.21.jar", "port": 56611,
        "proxy": None, "proxy_port": None, "proxy_template": None, "bot_version": "1.21.11",
        "spark": False, "java": r"F:\System\java\jdk-21.0.6\bin\java.exe",
    },
    "spigot-1.21.11": {
        "platform": "Spigot", "mc": "1.21.11", "line": "1.21", "template": "spigot-1.21.11",
        "core": f"dist/{VERSION}/Octant-{VERSION}-mc1.21.jar", "port": 56613,
        "proxy": None, "proxy_port": None, "proxy_template": None, "bot_version": "1.21.11",
        "spark": True, "java": r"F:\System\java\jdk-21.0.6\bin\java.exe",
    },
    "paper-26.3": {
        "platform": "Paper", "mc": "26.3", "line": "26", "template": "paper-26.3",
        "core": f"dist/{VERSION}/Octant-{VERSION}-mc26.jar", "port": 56612,
        "proxy": "ViaProxy.jar", "proxy_port": 56812,
        "proxy_template": "viaproxy-ui-paper-26.3.yml", "bot_version": "1.20.4",
        "spark": False, "java": r"F:\System\java\jdk-25.0.2\bin\java.exe",
    },
    "spigot-26.3": {
        "platform": "Spigot", "mc": "26.3", "line": "26", "template": "spigot-26.3",
        "core": f"dist/{VERSION}/Octant-{VERSION}-mc26.jar", "port": 56614,
        "proxy": "ViaProxy.jar", "proxy_port": 56814,
        "proxy_template": "viaproxy-ui-spigot-26.3.yml", "bot_version": "1.20.4",
        "spark": True, "java": r"F:\System\java\jdk-25.0.2\bin\java.exe",
    },
}

ALL_MODULES_YML = """# 轮 13 性能与长稳探针：全部 17 个服务端模块启用。
schema-version: 1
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

ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
FIELD_RE = re.compile(r"([A-Za-z][A-Za-z0-9_]*)=([^,\s]+)")


def resolve_java(value: str | None) -> str:
    if value:
        return value
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = common.tool_in_home(java_home, "java")
        if candidate:
            return str(candidate)
    if pathlib.Path(r"F:\System\java\jdk-21.0.6\bin\java.exe").is_file():
        return r"F:\System\java\jdk-21.0.6\bin\java.exe"
    return shutil.which("java") or "java"


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def clean_line(line: str) -> str:
    return ANSI_RE.sub("", line).rstrip("\r\n")


def fields(line: str) -> dict[str, str]:
    """解析 Perf 行中 key=value 字段；只取 ASCII 词法键与不含空白的短值。"""
    if ":" in line:
        line = line.split(":", 1)[1]
    result: dict[str, str] = {}
    for key, value in FIELD_RE.findall(line):
        result[key] = value
    return result


def parse_flag(value: str | None) -> bool:
    return str(value).lower() == "true"


def parse_float(value: str | None, default: float = -1.0) -> float:
    try:
        return float(str(value))
    except (TypeError, ValueError):
        return default


def parse_int(value: str | None, default: int = -1) -> int:
    try:
        return int(float(str(value)))
    except (TypeError, ValueError):
        return default


class LineReader:
    """后台读取进程 stdout，写入日志文件并放进队列。"""

    def __init__(self, process: subprocess.Popen[str], log_path: pathlib.Path):
        self.process = process
        self.log_path = log_path
        self.queue: queue.Queue[str | None] = queue.Queue()
        self.log_path.parent.mkdir(parents=True, exist_ok=True)
        self._stream = log_path.open("w", encoding="utf-8", newline="\n")
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def _run(self) -> None:
        try:
            assert self.process.stdout is not None
            for raw in self.process.stdout:
                line = raw.rstrip("\r\n")
                self._stream.write(line + "\n")
                self._stream.flush()
                self.queue.put(line)
        finally:
            self.queue.put(None)
            try:
                self._stream.close()
            except OSError:
                pass


class Runner:
    def __init__(self, args: argparse.Namespace, profile: dict[str, Any]):
        self.args = args
        self.profile = profile
        self.name = args.server
        self.out = common.resolve_input(args.out)
        self.work = common.resolve_input(args.work_dir) if args.work_dir else self.out / "work" / self.name
        self.logs = self.out / "logs"
        self.logs.mkdir(parents=True, exist_ok=True)
        if args.java:
            self.java = args.java
        elif pathlib.Path(profile["java"]).is_file():
            self.java = profile["java"]
        else:
            self.java = resolve_java(None)
        proxy_java = r"F:\System\java\jdk-21.0.6\bin\java.exe"
        self.proxy_java = proxy_java if pathlib.Path(proxy_java).is_file() else self.java
        self.server_jar = (
            common.resolve_input(args.server_jar)
            if args.server_jar
            else RUNTIME / "ui-model-run" / profile["template"] / "server.jar"
        )
        self.core_jar = common.resolve_input(args.core_jar) if args.core_jar else REPO_ROOT / profile["core"]
        self.probe_jar = common.resolve_input(args.probe_jar)
        self.spark_jar = (
            common.resolve_input(args.spark_jar)
            if args.spark_jar
            else RUNTIME / "perf-tools" / "spark-1.10.204-bukkit.jar"
        )
        self.node = args.node
        self.bot_version = args.bot_version or profile["bot_version"]
        self.bot_script = REPO_ROOT / "tools" / "perf-bot.cjs"
        self.viaproxy_jar = RUNTIME / "viaproxy" / profile["proxy"] if profile["proxy"] else None
        self.port = args.port or profile["port"]
        self.proxy_port = args.proxy_port or profile["proxy_port"]
        self.server_process: subprocess.Popen[str] | None = None
        self.server_reader: LineReader | None = None
        self.proxy_process: subprocess.Popen[str] | None = None
        self.proxy_reader: LineReader | None = None
        self.bot_process: subprocess.Popen[str] | None = None
        self.bot_reader: LineReader | None = None
        self.result: dict[str, Any] = {
            "schemaVersion": 1,
            "tool": "octant-perf-round",
            "server": self.name,
            "platform": profile["platform"],
            "mc": profile["mc"],
            "line": profile["line"],
            "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "environment": {
                "host": platform.node(),
                "os": platform.platform(),
                "python": platform.python_version(),
                "java": self.java,
                "javaVersion": None,
                "cores": os.cpu_count(),
                "totalMemBytes": None,
            },
            "artifacts": {},
            "startup": {},
            "quick": {},
            "menu": {},
            "soak": {},
            "errors": [],
        }

    # ------------------------------------------------------------- prepare

    def prepare(self) -> None:
        if self.work.exists():
            shutil.rmtree(self.work)
        plugins = self.work / "plugins"
        octant_config = plugins / "Octant"
        octant_config.mkdir(parents=True)
        shutil.copy2(self.server_jar, self.work / "server.jar")
        shutil.copy2(self.core_jar, plugins / "Octant.jar")
        shutil.copy2(self.probe_jar, plugins / "probe-alpha.jar")
        if self.profile["spark"] and self.spark_jar.is_file():
            shutil.copy2(self.spark_jar, plugins / "spark.jar")
        template_root = RUNTIME / "ui-model-run" / self.profile["template"]
        seeded: list[str] = []
        for dirname in RUNTIME_CACHE_DIRS:
            source = template_root / dirname
            if source.is_dir():
                shutil.copytree(source, self.work / dirname, symlinks=False)
                seeded.append(dirname)
        template_libs = template_root / "plugins" / "Octant" / "libs"
        if template_libs.is_dir():
            shutil.copytree(template_libs, octant_config / "libs")
        (self.work / "eula.txt").write_text("eula=true\n", encoding="utf-8", newline="\n")
        props = [
            "online-mode=false",
            "server-ip=127.0.0.1",
            f"server-port={self.port}",
            "management-server-port=0",
            "level-name=world",
            r"level-type=minecraft\:flat",
            "generate-structures=false",
            "spawn-protection=0",
            "max-players=150",
            "white-list=false",
            "enforce-whitelist=false",
            "enforce-secure-profile=false",
            "view-distance=2",
            "simulation-distance=2",
            "enable-query=false",
            "enable-rcon=false",
            "allow-nether=false",
            "spawn-monsters=false",
            "spawn-animals=false",
            "spawn-npcs=false",
            "difficulty=normal",
            "motd=Octant perf round 13",
        ]
        (self.work / "server.properties").write_text("\n".join(props) + "\n", encoding="utf-8", newline="\n")
        (octant_config / "octant.yml").write_text(ALL_MODULES_YML, encoding="utf-8", newline="\n")
        self.result["artifacts"] = {
            "serverJar": str(self.server_jar),
            "serverJarSha256": sha256_file(self.server_jar),
            "coreJar": str(self.core_jar),
            "coreJarSha256": sha256_file(self.core_jar),
            "probeJar": str(self.probe_jar),
            "probeJarSha256": sha256_file(self.probe_jar),
            "sparkJar": str(self.spark_jar) if self.profile["spark"] and self.spark_jar.is_file() else None,
            "sparkJarSha256": sha256_file(self.spark_jar)
            if self.profile["spark"] and self.spark_jar.is_file() else None,
        }
        self.result.setdefault("metadata", {}).update({
            "workDir": str(self.work),
            "serverPort": self.port,
            "proxyPort": self.proxy_port,
            "botVersion": self.profile["bot_version"],
            "java": self.java,
            "javaVersion": self._java_version(),
            "runtimeCacheSeeded": seeded,
        })
        self.result["environment"]["javaVersion"] = self._java_version()
        self.result["environment"]["totalMemBytes"] = self._total_mem_bytes()

    def _java_version(self) -> str:
        try:
            output = subprocess.check_output(
                [self.java, "-XshowSettings:properties", "-version"],
                stdin=subprocess.DEVNULL, stderr=subprocess.STDOUT, text=True,
                encoding="utf-8", errors="replace", timeout=20,
            )
            match = re.search(r"java\.version\s*=\s*(\S+)", output)
            if match:
                return f"{match.group(1)} ({self.java})"
        except Exception:
            pass
        return self.java

    def _total_mem_bytes(self) -> int | None:
        try:
            import ctypes
            class MemoryStatusEx(ctypes.Structure):
                _fields_ = [
                    ("dwLength", ctypes.c_ulong),
                    ("dwMemoryLoad", ctypes.c_ulong),
                    ("ullTotalPhys", ctypes.c_ulonglong),
                    ("ullAvailPhys", ctypes.c_ulonglong),
                    ("ullTotalPageFile", ctypes.c_ulonglong),
                    ("ullAvailPageFile", ctypes.c_ulonglong),
                    ("ullTotalVirtual", ctypes.c_ulonglong),
                    ("ullAvailVirtual", ctypes.c_ulonglong),
                    ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
                ]
            status = MemoryStatusEx()
            status.dwLength = ctypes.sizeof(MemoryStatusEx)
            if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
                return int(status.ullTotalPhys)
        except Exception:
            pass
        return None

    # ------------------------------------------------------------- server

    def start_server(self, log_name: str, timeout: int = 240) -> dict[str, Any]:
        log_path = self.logs / f"{self.name}-{log_name}.log"
        command = [
            self.java, "-Xms1G", "-Xmx2G", "-Dfile.encoding=UTF-8",
            "-jar", str(self.work / "server.jar"), "--nogui",
        ]
        started = time.monotonic()
        process = subprocess.Popen(
            command, cwd=str(self.work), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1,
        )
        self.server_process = process
        self.server_reader = LineReader(process, log_path)
        done_wall: float | None = None
        reported: float | None = None
        deadline = started + timeout
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError(f"server exited before Done, code={process.returncode}, log={log_path}")
            try:
                line = self.server_reader.queue.get(timeout=0.5)
            except queue.Empty:
                continue
            if line is None:
                raise RuntimeError(f"server stdout ended before Done, code={process.poll()}, log={log_path}")
            cleaned = clean_line(line)
            match = re.search(r"Done \(([0-9.]+)s\)!", cleaned)
            if match and done_wall is None:
                done_wall = time.monotonic()
                reported = float(match.group(1))
                break
        if done_wall is None:
            raise RuntimeError(f"server not done within {timeout}s, log={log_path}")
        # 消费 Done 之后少量启动尾行，确保插件 onEnable 后的延迟任务进入
        time.sleep(self.args.post_done_delay)
        return {
            "log": str(log_path),
            "wallSec": round(done_wall - started, 3),
            "reportedSec": reported,
        }

    def send_console(self, command: str) -> None:
        if self.server_process is None or self.server_process.stdin is None:
            raise RuntimeError("server not running")
        print(f"[{self.name}] console> {command}", flush=True)
        self.server_process.stdin.write(command + "\n")
        self.server_process.stdin.flush()

    def wait_log_line(self, pattern: str, timeout: float, on_line=None) -> str:
        assert self.server_reader is not None
        regex = re.compile(pattern)
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                line = self.server_reader.queue.get(timeout=0.5)
            except queue.Empty:
                if self.server_process is not None and self.server_process.poll() is not None:
                    # 再排空一次队列，避免最后一行在进程退出后才到
                    try:
                        line = self.server_reader.queue.get_nowait()
                    except queue.Empty:
                        raise RuntimeError(f"server exited while waiting for /{pattern}/")
                else:
                    continue
            if line is None:
                raise RuntimeError(f"server stdout ended while waiting for /{pattern}/")
            cleaned = clean_line(line)
            if on_line is not None:
                on_line(cleaned)
            if regex.search(cleaned):
                return cleaned
        raise TimeoutError(f"timeout waiting for /{pattern}/ after {timeout}s")

    def stop_server(self, timeout: int = 90) -> dict[str, Any]:
        if self.server_process is None:
            return {}
        process = self.server_process
        sent = time.monotonic()
        exit_code = None
        killed = False
        if process.poll() is None and process.stdin is not None:
            try:
                process.stdin.write("stop\n")
                process.stdin.flush()
            except OSError:
                pass
            try:
                exit_code = process.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                killed = True
                process.kill()
                exit_code = process.wait(timeout=20)
        else:
            exit_code = process.poll()
        elapsed = round(time.monotonic() - sent, 3)
        self.server_process = None
        return {"exitCode": exit_code, "killed": killed, "stopWaitSec": elapsed}

    # ------------------------------------------------------------- bots/proxy

    def start_proxy(self, log_name: str) -> None:
        if not self.profile["proxy"]:
            return
        if self.viaproxy_jar is None or not self.viaproxy_jar.is_file():
            raise RuntimeError(f"ViaProxy jar missing: {self.viaproxy_jar}")
        template = RUNTIME / "viaproxy" / self.profile["proxy_template"]
        text = template.read_text(encoding="utf-8")
        text = re.sub(r"bind-address:\s*127\.0\.0\.1:\d+", f"bind-address: 127.0.0.1:{self.proxy_port}", text)
        text = re.sub(r"(?m)^\s*address:\s*127\.0\.0\.1:\d+\s*$", f"  address: 127.0.0.1:{self.port}", text)
        config_path = self.work.parent / f"{self.name}-viaproxy.yml"
        config_path.write_text(text, encoding="utf-8", newline="\n")
        # ViaProxy 会在工作目录写 viaversion.yml 等配置；四端并行采集时共享目录
        # 会互相覆盖导致 AccessDeniedException，因此每个服务端使用独立运行目录，
        # 仅复制已下载的 parts 与基础 yml。
        shared_dir = RUNTIME / "viaproxy"
        run_dir = shared_dir / f"run-{self.name}"
        run_dir.mkdir(parents=True, exist_ok=True)
        for sub in ("parts", "jars", "plugins", "viabedrock"):
            src = shared_dir / sub
            dst = run_dir / sub
            if src.is_dir() and not dst.exists():
                shutil.copytree(src, dst)
        for yml in shared_dir.glob("*.yml"):
            dst = run_dir / yml.name
            if not dst.exists():
                shutil.copy2(yml, dst)
        log_path = self.logs / f"{self.name}-{log_name}-viaproxy.log"
        process = subprocess.Popen(
            [self.proxy_java, "-Xms256M", "-Xmx1G", "-Dfile.encoding=UTF-8",
             "-jar", str(self.viaproxy_jar), "config", str(config_path)],
            cwd=str(run_dir), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1,
        )
        self.proxy_process = process
        self.proxy_reader = LineReader(process, log_path)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError(f"ViaProxy exited code={process.returncode}, log={log_path}")
            try:
                sock = socket.create_connection(("127.0.0.1", self.proxy_port), timeout=1.0)
                sock.close()
                time.sleep(1.0)
                return
            except OSError:
                time.sleep(0.5)
        raise TimeoutError(f"ViaProxy did not listen on {self.proxy_port}")

    def stop_proxy(self) -> None:
        if self.proxy_process is not None:
            process = self.proxy_process
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=10)
            self.proxy_process = None

    def start_bots(self, label: str, count: int, prefix: str, timeout: int = 180,
                   bot_timeout: int | None = None) -> None:
        connect_port = self.proxy_port if self.profile["proxy"] else self.port
        log_path = self.logs / f"{self.name}-{label}-bot.log"
        # timeout 是等待全部机器人 spawn 就绪的超时；bot_timeout 是进程存活上限。
        # 长稳必须显式传入大于 soak_seconds 的存活时间，不能沿用 120+600 秒默认值。
        lifetime_sec = (bot_timeout if bot_timeout is not None else timeout) + 600
        command = [
            self.node, str(self.bot_script),
            "--port", str(connect_port),
            "--version", self.bot_version,
            "--count", str(count),
            "--prefix", prefix,
            "--physics", "true" if self.args.bot_physics else "false",
            "--timeout", str(lifetime_sec),
        ]
        process = subprocess.Popen(
            command, cwd=str(REPO_ROOT), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1,
        )
        self.bot_process = process
        self.bot_reader = LineReader(process, log_path)
        deadline = time.monotonic() + timeout
        ready = 0
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError(f"perf-bot exited code={process.returncode}, log={log_path}")
            try:
                line = self.bot_reader.queue.get(timeout=0.5)
            except queue.Empty:
                continue
            if line is None:
                raise RuntimeError(f"perf-bot stdout ended, log={log_path}")
            cleaned = clean_line(line)
            if "BOT ALL_READY" in cleaned:
                ready = count
                break
            if "BOT KICKED" in cleaned and count == 1:
                print(f"[{self.name}] {cleaned}", flush=True)
        if ready != count:
            raise TimeoutError(f"bots not all ready ({ready}/{count}) within {timeout}s, log={log_path}")
        time.sleep(1.5)

    def stop_bots(self) -> None:
        if self.bot_process is not None:
            process = self.bot_process
            try:
                if process.stdin is not None and process.poll() is None:
                    process.stdin.write("quit\n")
                    process.stdin.flush()
            except OSError:
                pass
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)
            self.bot_process = None

    def stop_all(self) -> None:
        self.stop_bots()
        self.stop_proxy()
        self.stop_server()

    # ------------------------------------------------------------- actions

    def run_quick(self) -> None:
        self.start_bots("quick", 1, "PerfBot")
        self.send_console("op PerfBot")
        time.sleep(0.5)
        self.send_console("probe perf")
        quick_fields: dict[str, dict[str, str]] = {}
        lines: dict[str, str] = {}

        def collect(cleaned: str) -> None:
            for key, marker in (
                ("env", "Perf env:"), ("text", "Perf text:"), ("menu1", "Perf menu1:"),
                ("skill", "Perf skill:"), ("display", "Perf display:"), ("probe", "Perf probe:"),
            ):
                if marker in cleaned:
                    lines[key] = cleaned
                    quick_fields[key] = fields(cleaned)
                    print(f"[{self.name}] {cleaned}", flush=True)

        self.wait_log_line(r"Perf probe: passed=(true|false)", timeout=self.args.quick_timeout, on_line=collect)
        # on_line 已覆盖 final line；补采其他行（若在 final 之后不再有）
        for key in ("env", "text", "menu1", "skill", "display", "probe"):
            if key not in lines:
                quick_fields.setdefault(key, {})
        quick_fields["passed"] = parse_flag(quick_fields.get("probe", {}).get("passed"))
        quick_fields["lines"] = lines
        self.result["quick"] = quick_fields
        self.stop_bots()

    def run_menu(self) -> None:
        seconds = self.args.menu_seconds
        players = self.args.menu_players
        # 预热 spark：Paper 内置 spark 首次执行会有加载/初始化停顿，不能让它落在菜单保持采样窗口内。
        self.send_console("spark tps")
        time.sleep(2.0)
        if self.server_reader is not None:
            while True:
                try:
                    self.server_reader.queue.get_nowait()
                except queue.Empty:
                    break
        self.start_bots("menu", players, "PerfHold", timeout=self.args.menu_bot_timeout)
        spark_lines: list[str] = []
        open_line = ""

        def on_line(cleaned: str) -> None:
            nonlocal open_line
            if "Perf menu" in cleaned:
                print(f"[{self.name}] {cleaned}", flush=True)
                if "Perf menu open:" in cleaned:
                    open_line = cleaned
            if ("[?]" in cleaned or "[spark]" in cleaned or "[⚡]" in cleaned or "TPS" in cleaned
                    or "MSPT" in cleaned or "Tick durations" in cleaned):
                spark_lines.append(cleaned)

        self.send_console(f"probe perf-menu {seconds}")
        hold_started = time.monotonic()
        spark_sent = False
        spark_at = hold_started + max(1.0, seconds - 3.0)

        # 在 hold 结束前约 3 秒发一次 spark tps，把近 1 分钟窗口采样写进日志。
        final_line: str | None = None
        deadline = hold_started + seconds + 120
        assert self.server_reader is not None
        while time.monotonic() < deadline:
            try:
                line = self.server_reader.queue.get(timeout=0.2)
            except queue.Empty:
                if not spark_sent and time.monotonic() >= spark_at:
                    self.send_console("spark tps")
                    spark_sent = True
                if self.server_process is not None and self.server_process.poll() is not None:
                    raise RuntimeError("server exited during perf-menu")
                continue
            if line is None:
                code = self.server_process.poll() if self.server_process is not None else None
                raise RuntimeError(f"server stdout ended during perf-menu, exit_code={code}")
            cleaned = clean_line(line)
            on_line(cleaned)
            if not spark_sent and time.monotonic() >= spark_at:
                self.send_console("spark tps")
                spark_sent = True
            if "Perf menu: passed=" in cleaned:
                final_line = cleaned
                break
        if final_line is None:
            raise TimeoutError("timeout waiting for Perf menu final line")
        time.sleep(1.0)
        menu_fields = fields(final_line)
        menu_fields["passed"] = parse_flag(menu_fields.get("passed"))
        menu_fields["finalLine"] = final_line
        menu_fields["openLine"] = open_line
        menu_fields["spark"] = parse_spark_tps(spark_lines)
        self.result["menu"] = menu_fields
        self.stop_bots()

    def run_soak(self) -> None:
        seconds = self.args.soak_seconds
        # 连接就绪仍限 120 秒；机器人进程存活上限必须覆盖完整 soak 并留足余量。
        self.start_bots("soak", 1, "PerfBot", timeout=120, bot_timeout=seconds + 180)
        self.send_console("op PerfBot")
        time.sleep(0.5)
        soak_samples: list[dict[str, str]] = []
        spark_lines: list[str] = []
        final_line: str | None = None
        self.send_console(f"probe perf-soak {seconds}")
        started = time.monotonic()
        spark_sent = False
        spark_at = started + max(1.0, seconds - 5.0)
        deadline = started + seconds + 180
        assert self.server_reader is not None
        while time.monotonic() < deadline:
            try:
                line = self.server_reader.queue.get(timeout=0.2)
            except queue.Empty:
                if not spark_sent and time.monotonic() >= spark_at:
                    self.send_console("spark tps")
                    spark_sent = True
                if self.server_process is not None and self.server_process.poll() is not None:
                    raise RuntimeError("server exited during soak")
                if self.bot_process is not None and self.bot_process.poll() is not None:
                    raise RuntimeError("soak bot exited during soak")
                continue
            if line is None:
                raise RuntimeError("server stdout ended during soak")
            cleaned = clean_line(line)
            if "Perf soak sample:" in cleaned:
                sample = fields(cleaned)
                soak_samples.append(sample)
                print(f"[{self.name}] {cleaned}", flush=True)
            if "Perf soak:" in cleaned and "passed=" in cleaned:
                final_line = cleaned
                print(f"[{self.name}] {cleaned}", flush=True)
                break
            if not spark_sent and time.monotonic() >= spark_at:
                self.send_console("spark tps")
                spark_sent = True
            if self.bot_reader is not None:
                while True:
                    try:
                        bot_line = self.bot_reader.queue.get_nowait()
                    except queue.Empty:
                        break
                    if bot_line is None:
                        continue
                    if "BOT END" in bot_line or "BOT KICKED" in bot_line:
                        raise RuntimeError(f"soak bot disconnected: {clean_line(bot_line)}")
            if ("[?]" in cleaned or "[spark]" in cleaned or "[⚡]" in cleaned or "TPS" in cleaned
                    or "MSPT" in cleaned or "Tick durations" in cleaned):
                spark_lines.append(cleaned)
        if final_line is None:
            raise TimeoutError("timeout waiting for Perf soak final line")
        time.sleep(1.0)
        soak_fields = fields(final_line)
        soak_fields["passed"] = parse_flag(soak_fields.get("passed"))
        soak_fields["finalLine"] = final_line
        soak_fields["sampleCount"] = len(soak_samples)
        soak_fields["samples"] = soak_samples
        soak_fields["spark"] = parse_spark_tps(spark_lines)
        self.result["soak"] = soak_fields
        self.stop_bots()

    # ------------------------------------------------------------- modes

    def mode_probe(self) -> int:
        self.prepare()
        # 冷启：全新工作目录首次启动，测进程启动到 Done 的墙钟时间
        cold = self.start_server("cold")
        print(f"[{self.name}] cold startup wall={cold['wallSec']}s reported={cold['reportedSec']}s", flush=True)
        self.stop_server()
        # 热启：同一目录二次启动，世界/配置/插件数据已落盘
        warm = self.start_server("warm")
        print(f"[{self.name}] warm startup wall={warm['wallSec']}s reported={warm['reportedSec']}s", flush=True)
        self.result["startup"] = {
            "coldWallSec": cold["wallSec"], "coldReportedSec": cold["reportedSec"],
            "warmWallSec": warm["wallSec"], "warmReportedSec": warm["reportedSec"],
            "coldLog": cold["log"], "warmLog": warm["log"],
        }
        self.start_proxy("probe")
        try:
            self.run_quick()
            if self.args.menu_players > 0:
                self.run_menu()
        finally:
            self.stop_all()
        self.result["server"] = self.name
        self.result["done"] = True
        return 0

    def mode_soak(self) -> int:
        if not (self.work / "server.jar").is_file():
            raise RuntimeError(f"soak 模式需要先运行 --mode probe 准备工作目录：{self.work}")
        previous_path = self.out / f"{self.name}.json"
        if previous_path.is_file():
            try:
                previous = json.loads(previous_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                previous = {}
            for key in ("environment", "artifacts", "metadata", "startup", "quick", "menu"):
                if previous.get(key):
                    self.result[key] = previous[key]
            # errors 只记录本次 soak 运行的错误；前次尝试的失败记录已写入 docs/50 首次失败与重跑记录。
            self.result["errors"] = []
        warm = self.start_server("soak")
        self.result["soakStartup"] = {"warmWallSec": warm["wallSec"], "warmReportedSec": warm["reportedSec"],
                                      "warmLog": warm["log"]}
        # 预热 spark，避免首次调用初始化落在 30 分钟采样的尾段
        self.send_console("spark tps")
        time.sleep(2.0)
        if self.server_reader is not None:
            while True:
                try:
                    self.server_reader.queue.get_nowait()
                except queue.Empty:
                    break
        self.start_proxy("soak")
        try:
            self.run_soak()
        finally:
            self.stop_all()
        self.result["server"] = self.name
        self.result["done"] = True
        return 0

    def write_result(self) -> None:
        self.out.mkdir(parents=True, exist_ok=True)
        path = self.out / f"{self.name}.json"
        path.write_text(json.dumps(self.result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"[{self.name}] result -> {path}", flush=True)


def parse_spark_tps(lines: list[str]) -> dict[str, Any]:
    """解析 spark tps 控制台输出（Paper 内置与 Spigot 独立插件版式一致）。

    典型输出：
        [?] TPS from last 5s, 10s, 1m, 5m, 15m:
        [?]  *20.0, *20.0, *20.0, 20.0, 20.0
        [?] Tick durations (min/med/95%ile/max ms) from last 10s, 1m:
        [?]  0.1/0.9/2.8/248.3;  0.1/1.1/4.2/248.3
    取 1m 列：tps = 1m TPS，mspt = 1m 中位数，tickP95Ms = 1m 95%ile。
    """
    raw: list[str] = []
    tps_values: list[float] = []
    tick_windows: list[dict[str, float]] = []
    kind = ""
    for line in lines:
        # Paper:  [05:08:47 INFO]: [?] ...
        # Spigot: [05:08:47] [Craft Scheduler Thread - 0/INFO]: [⚡] ...
        body = line.rsplit("]:", 1)[-1] if "]:" in line else line
        body = body.replace("[?]", "").replace("[⚡]", "").strip()
        if "TPS from last" in body:
            kind = "tps"
            tps_values = []
            raw.append(body)
            continue
        if "Tick durations" in body:
            kind = "ticks"
            tick_windows = []
            raw.append(body)
            continue
        if "CPU usage" in body:
            kind = ""
            continue
        if kind == "tps" and "," in body:
            values = [float(token) for token in re.findall(r"\d+(?:\.\d+)?", body)]
            if values:
                tps_values = values
                raw.append(body)
            kind = ""
        elif kind == "ticks" and "/" in body and ";" in body:
            matches = re.findall(r"(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)", body)
            if matches:
                for parts in matches:
                    tick_windows.append({
                        "min": float(parts[0]), "med": float(parts[1]),
                        "p95": float(parts[2]), "max": float(parts[3]),
                    })
                raw.append(body)
            kind = ""
    out: dict[str, Any] = {
        "raw": raw, "tps": None, "mspt": None, "tickP95Ms": None,
        "tps5s": None, "tps10s": None, "tps1m": None, "tps5m": None, "tps15m": None,
        "tickMedian1m": None, "tickP95_1m": None, "tickMax1m": None,
    }
    if len(tps_values) >= 5:
        out["tps5s"], out["tps10s"], out["tps1m"], out["tps5m"], out["tps15m"] = tps_values[:5]
        out["tps"] = tps_values[2]
    elif tps_values:
        out["tps"] = tps_values[0]
    if len(tick_windows) >= 2:
        out["tickMedian1m"] = tick_windows[1]["med"]
        out["tickP95_1m"] = tick_windows[1]["p95"]
        out["tickMax1m"] = tick_windows[1]["max"]
        out["mspt"] = tick_windows[1]["med"]
        out["tickP95Ms"] = tick_windows[1]["p95"]
    elif tick_windows:
        out["tickMedian1m"] = tick_windows[0]["med"]
        out["tickP95_1m"] = tick_windows[0]["p95"]
        out["tickMax1m"] = tick_windows[0]["max"]
        out["mspt"] = tick_windows[0]["med"]
        out["tickP95Ms"] = tick_windows[0]["p95"]
    return out


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant 真实服务端性能与长稳采集")
    parser.add_argument("--server", required=True, choices=sorted(PROFILES))
    parser.add_argument("--mode", choices=("probe", "soak"), default="probe")
    parser.add_argument("--out", default=str(RUNTIME / "perf-round13"))
    parser.add_argument("--work-dir", default=None)
    parser.add_argument("--server-jar", default=None)
    parser.add_argument("--core-jar", default=None)
    parser.add_argument("--probe-jar", default=str(REPO_ROOT / "probe-alpha" / "build" / "libs" / f"probe-alpha-{VERSION}.jar"))
    parser.add_argument("--spark-jar", default=None)
    parser.add_argument("--java", default=None)
    parser.add_argument("--node", default=shutil.which("node") or "node")
    parser.add_argument("--bot-version", default=None)
    parser.add_argument("--port", type=int, default=0)
    parser.add_argument("--proxy-port", type=int, default=0)
    parser.add_argument("--post-done-delay", type=float, default=3.0)
    parser.add_argument("--quick-timeout", type=int, default=90)
    parser.add_argument("--menu-players", type=int, default=100)
    parser.add_argument("--menu-seconds", type=int, default=30)
    parser.add_argument("--menu-bot-timeout", type=int, default=240)
    parser.add_argument("--bot-physics", action=argparse.BooleanOptionalAction, default=True)
    parser.add_argument("--soak-seconds", type=int, default=1800)
    args = parser.parse_args(argv)

    runner = Runner(args, PROFILES[args.server])
    exit_code = 0
    try:
        if args.mode == "probe":
            exit_code = runner.mode_probe()
        else:
            exit_code = runner.mode_soak()
    except Exception as error:  # noqa: BLE001 - 采集脚本把失败写入结果并返回非零
        runner.result["errors"].append(f"{type(error).__name__}: {error}")
        runner.result["done"] = False
        print(f"[{args.server}] FAILED: {type(error).__name__}: {error}", file=sys.stderr, flush=True)
        runner.stop_all()
        exit_code = 1
    finally:
        runner.write_result()
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
