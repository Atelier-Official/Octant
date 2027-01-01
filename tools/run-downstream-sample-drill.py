#!/usr/bin/env python3
"""下游 starter 样例真实四端加载演练（Paper/Spigot × 1.21.11/26.3）。

把 `examples/downstream-sample/build/libs/OctantDownstreamSample-<ver>.jar` 与当前
`dist/1.3.0` 内核装进四个真实服务端模板的 `plugins/`，保留模板的 Octant 配置，启动后校验：
  - `Octant ready: 17 module(s)`；
  - `[OctantDownstreamSample] Enabling OctantDownstreamSample v1.3.0`；
  - 恰一次 `Downstream sample: passed=true, versionGate=ok, api=1.3.0, itemReady=true,
    itemModelCap=true, menuIcons=3, legacyItemModel=false, modeledItemModel=scoria:vessel_rank_02,
    customModelData=1001, modelMeta=true`，零次 `passed=false`；
  - 控制台执行 `octant doctor`，要求 `FAIL=0` 且 `verdict=PASS`。

停服后逐端归档完整日志与 `result.json`；每次启动使用独立端口，不修改四端模板本身。

典型用法：
  python tools/run-downstream-sample-drill.py --out .runtime-test/downstream-sample-drill
  python tools/verify-downstream-sample.py --logs .runtime-test/downstream-sample-drill/logs/*.log --expected 4
"""

from __future__ import annotations

import argparse
import hashlib
import json
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import threading
import time

import verify_common as common

REPO_ROOT = common.REPO_ROOT
RUNTIME = REPO_ROOT / ".runtime-test"
SAMPLE_JAR = REPO_ROOT / "examples" / "downstream-sample" / "build" / "libs" / "OctantDownstreamSample-1.3.0.jar"
CORE_121 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc1.21.jar"
CORE_26 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc26.jar"
PAPER_121_TEMPLATE = RUNTIME / "perf-round13-final-paper121" / "work" / "paper-1.21.11"
PAPER_263_TEMPLATE = RUNTIME / "perf-round13-final-paper263" / "work" / "paper-26.3"
SPIGOT_121_TEMPLATE = RUNTIME / "perf-round13-final-spigot121" / "work" / "spigot-1.21.11"
SPIGOT_263_TEMPLATE = RUNTIME / "perf-round13-final-spigot263" / "work" / "spigot-26.3"
ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
COLOR_RE = re.compile(r"§.")
MARKER = ("Downstream sample: passed=true, versionGate=ok, api=1.3.0, itemReady=true, "
          "itemModelCap=true, menuIcons=3, legacyItemModel=false, "
          "modeledItemModel=scoria:vessel_rank_02, customModelData=1001, modelMeta=true")


class DrillError(RuntimeError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise DrillError(message)


def clean_line(line: str) -> str:
    return COLOR_RE.sub("", ANSI_RE.sub("", line)).rstrip("\r\n")


def remove_path(path: pathlib.Path) -> None:
    if path.is_symlink() or path.is_file():
        path.unlink()
    elif path.is_dir():
        shutil.rmtree(path)


def reset_dir(path: pathlib.Path) -> None:
    remove_path(path)
    path.mkdir(parents=True, exist_ok=True)


def sha256_file(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def java_from_home(home: pathlib.Path) -> pathlib.Path:
    exe = home / "bin" / ("java.exe" if sys.platform.startswith("win") else "java")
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

    def start(self, log_name: str, timeout: float = 180.0) -> dict[str, object]:
        self.logs.mkdir(parents=True, exist_ok=True)
        self.log_path = self.logs / f"{log_name}.log"
        self.lines = []
        command = [str(self.java), "-Xms1G", "-Xmx2G", "-Dfile.encoding=UTF-8",
                   "-jar", "server.jar", "--nogui"]
        started = time.monotonic()
        self.proc = subprocess.Popen(
            command, cwd=str(self.work), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1)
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
        time.sleep(1.5)
        return {"wallSec": round(time.monotonic() - started, 3),
                "reportedSec": float(reported.group(1)) if reported else None}

    def mark(self) -> int:
        with self.cond:
            return len(self.lines)

    def tail(self, count: int = 25) -> str:
        with self.cond:
            return "\n".join(clean_line(line) for line in self.lines[-count:])

    def send(self, command: str) -> None:
        if self.proc is None or self.proc.poll() is not None or self.proc.stdin is None:
            raise DrillError(f"{self.name}: server not running, cannot send {command!r}")
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def wait_line(self, pattern: str, start: int = 0, timeout: float = 90.0) -> tuple[int, str]:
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
                        f"{self.name}: server exited code={self.proc.returncode} while waiting /{pattern}/; "
                        f"log={self.log_path}\n{self.tail()}")
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise DrillError(f"{self.name}: timeout {timeout}s waiting /{pattern}/; "
                                     f"log={self.log_path}\n{self.tail()}")
                self.cond.wait(min(0.5, remaining))

    def stop(self, timeout: float = 90.0) -> dict[str, object]:
        if self.proc is None:
            return {"exitCode": None, "killed": False}
        if self.proc.poll() is not None:
            code = self.proc.returncode
            self._join_reader()
            return {"exitCode": code, "killed": False}
        start = self.mark()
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
        self.proc = None
        return {"exitCode": code, "killed": killed, "stopping": any("stopping" in l.lower() for l in tail)}

    def _join_reader(self) -> None:
        if self.reader is not None:
            self.reader.join(timeout=5.0)
            self.reader = None


def tune_properties(work: pathlib.Path, port: int) -> None:
    path = work / "server.properties"
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    overrides = {
        "online-mode": "false", "server-ip": "127.0.0.1", "server-port": str(port),
        "management-server-port": "0", "level-name": "world", "enable-rcon": "false",
        "enable-query": "false", "spawn-protection": "0", "max-players": "5",
        "white-list": "false", "enforce-whitelist": "false", "allow-nether": "false",
        "spawn-monsters": "false", "spawn-animals": "false", "spawn-npcs": "false",
        "view-distance": "2", "simulation-distance": "2", "motd": "Octant downstream sample drill",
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


def prepare_work(template: pathlib.Path, work: pathlib.Path, port: int,
                 core: pathlib.Path, sample: pathlib.Path) -> None:
    require(template.is_dir(), f"missing server template: {template}")
    require((template / "plugins" / "Octant").is_dir(),
            f"missing Octant config in template: {template / 'plugins' / 'Octant'}")
    reset_dir(work)
    shutil.copytree(template, work, dirs_exist_ok=True)
    for rel in ("logs", "crash-reports", "backups"):
        remove_path(work / rel)
    plugins = work / "plugins"
    for child in list(plugins.iterdir()):
        if child.name in {".paper-remapped", "Octant"}:
            continue
        remove_path(child)
    config = plugins / "Octant"
    for rel in ("data", "dumps", "work"):
        remove_path(config / rel)
    plugins.mkdir(parents=True, exist_ok=True)
    shutil.copy2(core, plugins / "Octant.jar")
    shutil.copy2(sample, plugins / "OctantDownstreamSample.jar")
    tune_properties(work, port)


def run_platform(key: str, template: pathlib.Path, work: pathlib.Path, logs: pathlib.Path,
                 java: pathlib.Path, core: pathlib.Path, sample: pathlib.Path, port: int) -> dict:
    prepare_work(template, work, port, core, sample)
    server = Server(key, work, logs, java)
    started = time.monotonic()
    info = server.start(key)
    try:
        log_text = server.log_path.read_text(encoding="utf-8", errors="replace")
        cleaned = [clean_line(line) for line in log_text.splitlines()]
        marker_lines = [line for line in cleaned if MARKER in line]
        require(len(marker_lines) == 1,
                f"{key}: expected exactly 1 sample marker line, got {len(marker_lines)}; tail:\n{server.tail()}")
        require(not any("Downstream sample: passed=false" in line for line in cleaned),
                f"{key}: found Downstream sample: passed=false")
        require(any("Octant ready: 17 module(s)" in line for line in cleaned),
                f"{key}: missing Octant ready: 17 module(s); tail:\n{server.tail()}")
        require(any(re.search(r"Enabling OctantDownstreamSample v1\.3\.0", line) for line in cleaned),
                f"{key}: missing plugin enable line; tail:\n{server.tail()}")

        start_idx = server.mark()
        server.send("octant doctor")
        _, doctor_line = server.wait_line(
            r"Octant doctor\s+\|\s+PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)",
            start=start_idx, timeout=60.0)
        match = re.search(r"PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)", doctor_line)
        assert match is not None
        pass_count, warn_count, fail_count, verdict = (
            int(match.group(1)), int(match.group(2)), int(match.group(3)), match.group(4))
        require(verdict == "PASS" and fail_count == 0 and pass_count >= 8,
                f"{key}: doctor not healthy: {doctor_line}")
    finally:
        stop_info = server.stop()
    require(stop_info.get("exitCode") == 0 and not stop_info.get("killed"),
            f"{key}: unclean stop {stop_info}")
    return {
        "platform": key,
        "template": str(template.relative_to(REPO_ROOT)) if template.is_relative_to(REPO_ROOT) else str(template),
        "port": port,
        "core": core.name,
        "coreSha256": sha256_file(core),
        "sampleJar": sample.name,
        "sampleJarSha256": sha256_file(sample),
        "startup": info,
        "elapsedSec": round(time.monotonic() - started, 3),
        "marker": MARKER,
        "doctor": {"line": doctor_line, "pass": pass_count, "warn": warn_count,
                   "fail": fail_count, "verdict": verdict},
        "stop": stop_info,
        "log": f"logs/{key}.log",
    }


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant downstream sample four-platform drill")
    parser.add_argument("--out", default=str(RUNTIME / "downstream-sample-drill"))
    parser.add_argument("--sample-jar", default=str(SAMPLE_JAR))
    parser.add_argument("--java21-home", default=r"F:\System\java\jdk-21.0.6")
    parser.add_argument("--java26-home", default=r"F:\System\java\jdk-25.0.2")
    parser.add_argument("--paper121-template", default=str(PAPER_121_TEMPLATE))
    parser.add_argument("--paper263-template", default=str(PAPER_263_TEMPLATE))
    parser.add_argument("--spigot121-template", default=str(SPIGOT_121_TEMPLATE))
    parser.add_argument("--spigot263-template", default=str(SPIGOT_263_TEMPLATE))
    args = parser.parse_args()
    out = common.resolve_input(args.out)
    sample = common.resolve_input(args.sample_jar)
    out.mkdir(parents=True, exist_ok=True)
    java21 = java_from_home(common.resolve_input(args.java21_home))
    java26 = java_from_home(common.resolve_input(args.java26_home))
    templates = {
        "paper-1.21.11": common.resolve_input(args.paper121_template),
        "paper-26.3": common.resolve_input(args.paper263_template),
        "spigot-1.21.11": common.resolve_input(args.spigot121_template),
        "spigot-26.3": common.resolve_input(args.spigot263_template),
    }
    for label, path in (("sampleJar", sample), ("core121", CORE_121), ("core26", CORE_26)):
        if not path.exists():
            print(f"downstream-sample-drill: FAILED (missing {label}: {path})", file=sys.stderr)
            return 2
    for name in ("work", "logs"):
        remove_path(out / name)
    logs = out / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    result: dict[str, object] = {
        "schemaVersion": 1,
        "tool": "octant-downstream-sample-drill",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": False,
        "environment": {
            "host": socket.gethostname(), "python": sys.version.split()[0], "platform": sys.platform,
            "java21": str(java21), "java26": str(java26),
        },
        "artifacts": {
            "core121": {"path": "dist/1.3.0/Octant-1.3.0-mc1.21.jar", "sha256": sha256_file(CORE_121)},
            "core26": {"path": "dist/1.3.0/Octant-1.3.0-mc26.jar", "sha256": sha256_file(CORE_26)},
            "sampleJar": {
                "path": "examples/downstream-sample/build/libs/OctantDownstreamSample-1.3.0.jar",
                "sha256": sha256_file(sample),
            },
        },
        "platforms": {},
        "errors": [],
    }
    started = time.monotonic()
    code = 0
    try:
        specs = [
            ("paper-1.21.11", CORE_121, java21, 56731),
            ("paper-26.3", CORE_26, java26, 56732),
            ("spigot-1.21.11", CORE_121, java21, 56733),
            ("spigot-26.3", CORE_26, java26, 56734),
        ]
        for key, core, java, port in specs:
            print(f"[phase] {key}: starting", flush=True)
            info = run_platform(key, templates[key], out / "work" / key, logs, java, core, sample, port)
            result["platforms"][key] = info
            print(f"[phase] {key}: OK elapsed={info['elapsedSec']}s doctor={info['doctor']['line']}", flush=True)
        result["passed"] = True
    except DrillError as error:
        result["errors"].append(str(error))
        print(f"downstream-sample-drill: FAILED: {error}", file=sys.stderr)
        code = 1
    except Exception as error:  # noqa: BLE001
        result["errors"].append(f"{type(error).__name__}: {error}")
        print(f"downstream-sample-drill: FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        code = 1
    result["elapsedSec"] = round(time.monotonic() - started, 3)
    (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if code == 0:
        print(f"downstream-sample-drill: OK platforms={len(result['platforms'])} elapsed={result['elapsedSec']}s",
              flush=True)
    return code


if __name__ == "__main__":
    sys.exit(main())
