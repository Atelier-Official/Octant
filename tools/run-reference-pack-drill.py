#!/usr/bin/env python3
"""参考内容包真实四端加载演练（Paper/Spigot × 1.21.11/26.3）。

把 `examples/reference-pack/` 拷入四个真实服务端模板的 `plugins/Octant/`（保留模板的依赖库与
其余模块默认配置），启动当前版本（从 gradle.properties 读取）Octant + probe-alpha，然后通过控制台执行：
  - `/octant doctor`：要求 verdict=PASS、FAIL=0；
  - `/octant action list`：要求 7 个技能 id 全部可见。
并校验启动日志：
  - `Config loaded: 17/17 module(s)`；
  - `Action skills loaded: 7 ok, 0 failed` / `7 skill(s), 24 stage(s)`；
  - `Animation module enabled: animations=3, failed=0, presets=11`；
  - `Craft module enabled: recipes=5, ... config-recipes=5, problems=0`；
  - `Octant ready: 17 module(s)` 与 ProbeAlpha 启用。
停服后逐端归档完整日志与结果 JSON。每次启动使用独立端口；不修改四端模板本身。

典型用法：
  python tools/run-reference-pack-drill.py --out .runtime-test/reference-pack-drill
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
PACK_ROOT = REPO_ROOT / "examples" / "reference-pack"
SOURCE_CONFIG = RUNTIME / "perf-round13-final-paper121" / "work" / "paper-1.21.11" / "plugins" / "Octant"
PAPER_121_TEMPLATE = RUNTIME / "perf-round13-final-paper121" / "work" / "paper-1.21.11"
PAPER_263_TEMPLATE = RUNTIME / "perf-round13-final-paper263" / "work" / "paper-26.3"
SPIGOT_121_TEMPLATE = RUNTIME / "perf-round13-final-spigot121" / "work" / "spigot-1.21.11"
SPIGOT_263_TEMPLATE = RUNTIME / "perf-round13-final-spigot263" / "work" / "spigot-26.3"
def repo_version() -> str:
    match = re.search(r"^octantVersion=(.+)$", common.read_text(REPO_ROOT / "gradle.properties"), re.MULTILINE)
    if match is None:
        raise DrillError("octantVersion not found in gradle.properties")
    return match.group(1).strip()


VERSION = repo_version()
CORE_121 = REPO_ROOT / "dist" / VERSION / f"Octant-{VERSION}-mc1.21.jar"
CORE_26 = REPO_ROOT / "dist" / VERSION / f"Octant-{VERSION}-mc26.jar"
PROBE_ALPHA = REPO_ROOT / "dist" / VERSION / "dev" / f"probe-alpha-{VERSION}.jar"
ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
COLOR_RE = re.compile(r"§.")
EXPECTED_SKILLS = ["warden/cleave", "warden/oathwall", "astral/starfire", "astral/meteor",
                   "astral/resonance", "ranger/pierce", "ranger/thornvolley"]


def startup_markers(version: str) -> list[tuple[str, str]]:
    escaped = re.escape(version)
    return [
        ("config17", r"Config loaded: 17/17 module\(s\) enabled in octant\.yml"),
        ("skillsLoaded", r"Action skills loaded: 7 ok, 0 failed"),
        ("actionEnabled", r"Action module enabled: 7 skill\(s\), 24 stage\(s\)"),
        ("animationEnabled", r"Animation module enabled: animations=5, failed=0, presets=12"),
        ("craftEnabled", r"Craft module enabled: recipes=5, .*config-recipes=5, problems=0"),
        ("octantReady", r"Octant ready: 17 module\(s\)"),
        ("probeEnabled", rf"\[ProbeAlpha\] Enabling ProbeAlpha v{escaped}"),
        ("animationProbe", r"\[ProbeAlpha\] Animation probe: passed=true"),
    ]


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

    def start(self, log_name: str, timeout: float = 240.0) -> dict[str, object]:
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

    def tail(self, count: int = 20) -> str:
        with self.cond:
            return "\n".join(clean_line(line) for line in self.lines[-count:])

    def send(self, command: str) -> None:
        if self.proc is None or self.proc.poll() is not None or self.proc.stdin is None:
            raise DrillError(f"{self.name}: server not running, cannot send {command!r}")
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
                        f"{self.name}: server exited code={self.proc.returncode} while waiting /{pattern}/; "
                        f"log={self.log_path}\n{self.tail()}")
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise DrillError(f"{self.name}: timeout {timeout}s waiting /{pattern}/; log={self.log_path}\n{self.tail()}")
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
        "view-distance": "2", "simulation-distance": "2", "motd": "Octant reference pack drill",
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
                 core: pathlib.Path, probe: pathlib.Path) -> None:
    require(template.is_dir(), f"missing server template: {template}")
    require(SOURCE_CONFIG.is_dir(), f"missing source config dir: {SOURCE_CONFIG}")
    reset_dir(work)
    shutil.copytree(template, work, dirs_exist_ok=True)
    for rel in ("logs", "crash-reports", "backups"):
        remove_path(work / rel)
    plugins = work / "plugins"
    if plugins.is_dir():
        for child in list(plugins.iterdir()):
            if child.name == ".paper-remapped":
                continue
            remove_path(child)
    plugins.mkdir(parents=True, exist_ok=True)
    config = plugins / "Octant"
    config.mkdir(parents=True, exist_ok=True)
    # 仅保留模板的依赖与其余模块默认配置；技能/动画/配方/根配置由参考包覆盖。
    shutil.copy2(SOURCE_CONFIG / "libraries.yml", config / "libraries.yml")
    if (SOURCE_CONFIG / "libs").is_dir():
        shutil.copytree(SOURCE_CONFIG / "libs", config / "libs")
    shutil.copytree(SOURCE_CONFIG / "modules", config / "modules")
    for rel in ("action", "animations", "recipes", "data", "craft", "dumps", "work", "resourcepacks"):
        remove_path(config / rel)
    # 原样拷入整份参考包到 plugins/Octant/reference-pack（留档），再把运行期文件覆盖到 plugins/Octant。
    shutil.copytree(PACK_ROOT, config / "reference-pack", dirs_exist_ok=True)
    for rel in ("octant.yml", "modules/action.yml", "modules/script.yml", "modules/animation.yml"):
        shutil.copy2(PACK_ROOT / rel, config / rel)
    shutil.copytree(PACK_ROOT / "action" / "skills", config / "action" / "skills")
    shutil.copytree(PACK_ROOT / "animations", config / "animations")
    shutil.copytree(PACK_ROOT / "recipes", config / "recipes")
    # probe-alpha 的 Animation 探针固定读取 demo_cast/demo_pulse 与 octant:frost-ring；
    # 演练时保留模板探针夹具，仅用于让探针全通过，参考包本身（examples/reference-pack）保持纯净。
    demo = SOURCE_CONFIG / "animations" / "demo.yml"
    if demo.is_file():
        shutil.copy2(demo, config / "animations" / "demo.yml")
    template_anim = (SOURCE_CONFIG / "modules" / "animation.yml").read_text(encoding="utf-8")
    idx = template_anim.find("  frost-ring:")
    if idx >= 0:
        frozen = template_anim[idx:].rstrip("\n") + "\n"
        with (config / "modules" / "animation.yml").open("a", encoding="utf-8", newline="\n") as stream:
            stream.write(frozen)
    shutil.copy2(core, plugins / "Octant.jar")
    shutil.copy2(probe, plugins / "probe-alpha.jar")
    tune_properties(work, port)


def run_platform(key: str, template: pathlib.Path, work: pathlib.Path, logs: pathlib.Path,
                 java: pathlib.Path, core: pathlib.Path, probe: pathlib.Path, port: int) -> dict:
    prepare_work(template, work, port, core, probe)
    server = Server(key, work, logs, java)
    started = time.monotonic()
    info = server.start(key)
    try:
        for name, pattern in startup_markers(VERSION):
            server.wait_line(pattern, start=0, timeout=60.0)
        markers_log = server.log_path.read_text(encoding="utf-8", errors="replace")
        marker_results = {}
        for name, pattern in startup_markers(VERSION):
            marker_results[name] = re.search(pattern, markers_log) is not None
        missing = [name for name, ok in marker_results.items() if not ok]
        require(not missing, f"{key}: startup markers missing {missing}; tail:\n{server.tail()}")

        start = server.mark()
        server.send("octant doctor")
        _, doctor_line = server.wait_line(
            r"Octant doctor\s+\|\s+PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)",
            start=start, timeout=60.0)
        match = re.search(r"PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)", doctor_line)
        assert match is not None
        pass_count, warn_count, fail_count, verdict = (
            int(match.group(1)), int(match.group(2)), int(match.group(3)), match.group(4))
        require(verdict == "PASS" and fail_count == 0 and pass_count >= 8,
                f"{key}: doctor not healthy: {doctor_line}")

        start = server.mark()
        server.send("octant action list")
        header_idx, header = server.wait_line(r"Octant actions\s+1/(\d+)", start=start, timeout=30.0)
        header_match = re.search(r"Octant actions\s+1/(\d+)", header)
        assert header_match is not None
        pages = int(header_match.group(1))
        action_lines: list[str] = []
        for page in range(1, pages + 1):
            if page == 1:
                page_start = start
                page_header_idx = header_idx
            else:
                page_start = server.mark()
                server.send(f"octant action list {page}")
                page_header_idx, _ = server.wait_line(
                    rf"Octant actions\s+{page}/{pages}", start=page_start, timeout=30.0)
            # 控制台中文页脚在 Windows 下可能按本地代码页输出；只匹配稳定的页码数字。
            end, _ = server.wait_line(rf"(?<!/){page}/{pages}(?!/)", start=page_header_idx + 1, timeout=30.0)
            with server.cond:
                action_lines.extend(clean_line(line) for line in server.lines[page_start:end + 1])
        action_text = "\n".join(action_lines)
        listed = [skill for skill in EXPECTED_SKILLS if skill in action_text]
        require(listed == EXPECTED_SKILLS, f"{key}: action list missing skills {set(EXPECTED_SKILLS) - set(listed)}")
        require("（技能表为空）" not in action_text, f"{key}: action list reported empty")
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
        "startup": info,
        "elapsedSec": round(time.monotonic() - started, 3),
        "markers": marker_results,
        "doctor": {"line": doctor_line, "pass": pass_count, "warn": warn_count,
                   "fail": fail_count, "verdict": verdict},
        "actionList": listed,
        "stop": stop_info,
        "log": f"logs/{key}.log",
    }


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant reference-pack four-platform load drill")
    parser.add_argument("--out", default=str(RUNTIME / "reference-pack-drill"))
    parser.add_argument("--java21-home", default=r"F:\System\java\jdk-21.0.6")
    parser.add_argument("--java26-home", default=r"F:\System\java\jdk-25.0.2")
    parser.add_argument("--paper121-template", default=str(PAPER_121_TEMPLATE))
    parser.add_argument("--paper263-template", default=str(PAPER_263_TEMPLATE))
    parser.add_argument("--spigot121-template", default=str(SPIGOT_121_TEMPLATE))
    parser.add_argument("--spigot263-template", default=str(SPIGOT_263_TEMPLATE))
    args = parser.parse_args()
    out = common.resolve_input(args.out)
    out.mkdir(parents=True, exist_ok=True)
    java21 = java_from_home(common.resolve_input(args.java21_home))
    java26 = java_from_home(common.resolve_input(args.java26_home))
    templates = {
        "paper-1.21.11": common.resolve_input(args.paper121_template),
        "paper-26.3": common.resolve_input(args.paper263_template),
        "spigot-1.21.11": common.resolve_input(args.spigot121_template),
        "spigot-26.3": common.resolve_input(args.spigot263_template),
    }
    for label, path in (("pack", PACK_ROOT), ("source-config", SOURCE_CONFIG), ("core121", CORE_121),
                        ("core26", CORE_26), ("probeAlpha", PROBE_ALPHA)):
        if not path.exists():
            print(f"reference-pack-drill: FAILED (missing {label}: {path})", file=sys.stderr)
            return 2
    for name in ("work", "logs"):
        remove_path(out / name)
    logs = out / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    result: dict[str, object] = {
        "schemaVersion": 1,
        "tool": "octant-reference-pack-drill",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": False,
        "environment": {
            "host": socket.gethostname(), "python": sys.version.split()[0], "platform": sys.platform,
            "java21": str(java21), "java26": str(java26),
        },
        "artifacts": {
            "core121": {"path": f"dist/{VERSION}/Octant-{VERSION}-mc1.21.jar", "sha256": sha256_file(CORE_121)},
            "core26": {"path": f"dist/{VERSION}/Octant-{VERSION}-mc26.jar", "sha256": sha256_file(CORE_26)},
            "probeAlpha": {"path": f"dist/{VERSION}/dev/probe-alpha-{VERSION}.jar", "sha256": sha256_file(PROBE_ALPHA)},
        },
        "platforms": {},
        "errors": [],
    }
    started = time.monotonic()
    code = 0
    try:
        specs = [
            ("paper-1.21.11", CORE_121, java21, 56721),
            ("paper-26.3", CORE_26, java26, 56722),
            ("spigot-1.21.11", CORE_121, java21, 56723),
            ("spigot-26.3", CORE_26, java26, 56724),
        ]
        for key, core, java, port in specs:
            print(f"[phase] {key}: starting", flush=True)
            info = run_platform(key, templates[key], out / "work" / key, logs, java, core, PROBE_ALPHA, port)
            result["platforms"][key] = info
            print(f"[phase] {key}: OK doctor={info['doctor']['line']} elapsed={info['elapsedSec']}s", flush=True)
        result["passed"] = True
    except DrillError as error:
        result["errors"].append(str(error))
        print(f"reference-pack-drill: FAILED: {error}", file=sys.stderr)
        code = 1
    except Exception as error:  # noqa: BLE001
        result["errors"].append(f"{type(error).__name__}: {error}")
        print(f"reference-pack-drill: FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        code = 1
    result["elapsedSec"] = round(time.monotonic() - started, 3)
    (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if code == 0:
        print(f"reference-pack-drill: OK platforms={len(result['platforms'])} elapsed={result['elapsedSec']}s", flush=True)
    return code


if __name__ == "__main__":
    sys.exit(main())
