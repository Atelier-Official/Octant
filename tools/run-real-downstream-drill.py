#!/usr/bin/env python3
"""真实下游双插件四端加载演练（Paper/Spigot × 1.21.11/26.3）。

输入必须是 `tools/verify-real-downstream.py --build` 产出的干净快照构建结果
（`result.json`），而不是开发者工作区里未提交的 jar：
  - `dist/1.3.0/Octant-1.3.0-mc1.21.jar` / `Octant-1.3.0-mc26.jar`；
  - Scoria 1.0.0 与 Veyra 0.8.0 的干净 HEAD 构建 jar（逐个核对 SHA-256）。

每个端独立复制服务端模板，保留模板的 Octant 配置，按 Veyra 部署契约把
`plugins/Octant/modules/tx.yml` 的 `ledger.recovery` 设置为 `business`，装入
`Octant.jar`、`Veyra.jar`、`Scoria.jar` 后启动。Scoria 快照为无签名本地开发
构建，仅在本演练中显式传入 `-Dscoria.allowUnsignedDevBuild=true`（不可对外分发）。
启动后断言：
  - `Octant ready: 17 module(s)` 与 `Enabling Octant v1.3.0`；
  - Veyra 0.8.0 启用、`module(s)=9/9`、`problems=0`、`io=tx`、自检 12/0/0；
  - Scoria 1.0.0 启用、内容包 54/6/31、API 1.0，并记录其自身支持矩阵判定
    （1.21.11 应为 SUPPORTED；26.3 其上标记为 UNTESTED，只证明可加载，不冒充
    Scoria 已宣布支持 26.x）；
  - 控制台 `octant doctor` 为 PASS=9 WARN=0 FAIL=0 verdict=PASS；
  - 控制台 `veyra status` 再输出一次 9/9 状态行且 `problems=0` / `io=tx`；
  - 正常 `stop` 且退出码 0。

典型用法：
  python tools/run-real-downstream-drill.py --out .runtime-test/real-downstream-drill
  python tools/verify-real-downstream.py --logs .runtime-test/real-downstream-drill/logs/*.log --expected 4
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
DEFAULT_BUILD_RESULT = RUNTIME / "real-downstream-build" / "result.json"
CORE_121 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc1.21.jar"
CORE_26 = REPO_ROOT / "dist" / "1.3.0" / "Octant-1.3.0-mc26.jar"
PAPER_121_TEMPLATE = RUNTIME / "perf-round13-final-paper121" / "work" / "paper-1.21.11"
PAPER_263_TEMPLATE = RUNTIME / "perf-round13-final-paper263" / "work" / "paper-26.3"
SPIGOT_121_TEMPLATE = RUNTIME / "perf-round13-final-spigot121" / "work" / "spigot-1.21.11"
SPIGOT_263_TEMPLATE = RUNTIME / "perf-round13-final-spigot263" / "work" / "spigot-26.3"
ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
COLOR_RE = re.compile(r"§.")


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


def repo_version() -> str:
    text = (REPO_ROOT / "gradle.properties").read_text(encoding="utf-8", errors="replace")
    match = re.search(r"(?m)^octantVersion\s*=\s*([^\s#]+)", text)
    return match.group(1) if match else ""


def resolve_recorded_path(value: str) -> pathlib.Path:
    path = pathlib.Path(value)
    return path if path.is_absolute() else (REPO_ROOT / path)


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
        command = [str(self.java), "-Xms1G", "-Xmx2G",
                   "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                   "-Dscoria.allowUnsignedDevBuild=true",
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
        time.sleep(1.0)
        return {"wallSec": round(time.monotonic() - started, 3),
                "reportedSec": float(reported.group(1)) if reported else None}

    def mark(self) -> int:
        with self.cond:
            return len(self.lines)

    def cleaned_lines(self) -> list[str]:
        with self.cond:
            return [clean_line(line) for line in self.lines]

    def tail(self, count: int = 25) -> str:
        return "\n".join(self.cleaned_lines()[-count:])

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
        "view-distance": "2", "simulation-distance": "2", "motd": "Octant real downstream drill",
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


def prepare_work(template: pathlib.Path, work: pathlib.Path, port: int, core: pathlib.Path,
                 scoria: pathlib.Path, veyra: pathlib.Path) -> None:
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
    tx_path = config / "modules" / "tx.yml"
    require(tx_path.is_file(), f"missing Octant tx config in template: {tx_path}")
    tx_text = tx_path.read_text(encoding="utf-8", errors="replace")
    tx_new, replaced = re.subn(r"(?m)^(\s*recovery:\s*)[^\r\n#]+", r"\1business", tx_text)
    require(replaced == 1, f"tx.yml: expected exactly one ledger recovery line, replaced={replaced}")
    tx_path.write_text(tx_new, encoding="utf-8", newline="\n")
    plugins.mkdir(parents=True, exist_ok=True)
    shutil.copy2(core, plugins / "Octant.jar")
    shutil.copy2(scoria, plugins / "Scoria.jar")
    shutil.copy2(veyra, plugins / "Veyra.jar")
    tune_properties(work, port)


def run_platform(key: str, template: pathlib.Path, work: pathlib.Path, logs: pathlib.Path,
                 java: pathlib.Path, core: pathlib.Path, scoria: pathlib.Path, veyra: pathlib.Path,
                 port: int, octant_version: str, scoria_version: str, veyra_version: str) -> dict:
    prepare_work(template, work, port, core, scoria, veyra)
    server = Server(key, work, logs, java)
    started = time.monotonic()
    info = server.start(key)
    try:
        lines = server.cleaned_lines()
        count = lambda needle: sum(1 for line in lines if needle in line)
        require(count(f"Enabling Octant v{octant_version}") == 1, f"{key}: missing Octant enable line")
        require(count("Octant ready: 17 module(s)") == 1,
                f"{key}: expected Octant ready 17 module(s); tail:\n{server.tail()}")
        require(count(f"Enabling Veyra v{veyra_version}") == 1, f"{key}: missing Veyra enable line")
        require(count("Veyra 已拒绝启用") == 0, f"{key}: Veyra refused to enable; tail:\n{server.tail()}")
        veyra_lines = [line for line in lines if f"Veyra {veyra_version} | module(s)=9/9" in line]
        require(bool(veyra_lines), f"{key}: Veyra did not report module(s)=9/9; tail:\n{server.tail()}")
        require(any("problems=0" in line and "io=tx" in line for line in veyra_lines),
                f"{key}: Veyra status missing problems=0/io=tx: {veyra_lines[0]}")
        require(count("Veyra 自检: 通过 12 · 警告 0 · 失败 0") == 1,
                f"{key}: Veyra self-check 12/0/0 missing; tail:\n{server.tail()}")

        require(count(f"Enabling Scoria v{scoria_version}") == 1, f"{key}: missing Scoria enable line")
        require(count("Scoria 未签名开发构建") == 1,
                f"{key}: Scoria unsigned-dev license audit line missing")
        require(count("内容包加载完成：模板 54 个，骨架 6 个，焰纹 31 条") == 1,
                f"{key}: Scoria content pack summary 54/6/31 missing; tail:\n{server.tail()}")
        scoria_ready = [line for line in lines if "Scoria 已启用（" in line]
        require(len(scoria_ready) == 1, f"{key}: Scoria enabled line count={len(scoria_ready)}")
        require("API 1.0" in scoria_ready[0], f"{key}: Scoria enabled line missing API 1.0: {scoria_ready[0]}")
        require(count("拒绝启用") == 0 and count("插件已禁用") == 0,
                f"{key}: plugin refusal/disabled line present; tail:\n{server.tail()}")
        platform_lines = [line for line in lines if "运行平台：" in line]
        scoria_platform_line = platform_lines[0] if platform_lines else ""
        matrix_verdict = ("SUPPORTED" if "支持矩阵内" in scoria_platform_line
                          else "UNTESTED" if ("未验证" in scoria_platform_line or "未纳入" in scoria_platform_line)
                          else "UNKNOWN")

        start_idx = server.mark()
        server.send("octant doctor")
        _, doctor_line = server.wait_line(
            r"Octant doctor\s+\|\s+PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)",
            start=start_idx, timeout=60.0)
        match = re.search(r"PASS=(\d+) WARN=(\d+) FAIL=(\d+)\s+\|\s+verdict=(\w+)", doctor_line)
        assert match is not None
        pass_count, warn_count, fail_count, verdict = (
            int(match.group(1)), int(match.group(2)), int(match.group(3)), match.group(4))
        require(verdict == "PASS" and fail_count == 0 and warn_count == 0 and pass_count == 9,
                f"{key}: doctor not PASS=9 WARN=0 FAIL=0: {doctor_line}")

        veyra_start = server.mark()
        server.send("veyra status")
        _, veyra_status_line = server.wait_line(
            rf"Veyra {re.escape(veyra_version)} \| module\(s\)=9/9", start=veyra_start, timeout=30.0)
        require("problems=0" in veyra_status_line and "io=tx" in veyra_status_line,
                f"{key}: veyra status line missing problems=0/io=tx: {veyra_status_line}")
    finally:
        stop_info = server.stop()
    require(stop_info.get("exitCode") == 0 and not stop_info.get("killed"),
            f"{key}: unclean stop {stop_info}")
    return {
        "platform": key,
        "port": port,
        "core": core.name,
        "coreSha256": sha256_file(core),
        "scoriaJarSha256": sha256_file(scoria),
        "veyraJarSha256": sha256_file(veyra),
        "startup": info,
        "elapsedSec": round(time.monotonic() - started, 3),
        "octant": {"readyModules": 17},
        "veyra": {"enabled": True, "modules": "9/9", "problems": 0, "io": "tx",
                  "selfCheck": "12/0/0", "statusResponded": True},
        "scoria": {"enabled": True, "content": "54/6/31", "api": "1.0",
                   "platformLine": scoria_platform_line, "matrixVerdict": matrix_verdict},
        "doctor": {"line": doctor_line, "pass": pass_count, "warn": warn_count,
                   "fail": fail_count, "verdict": verdict},
        "stop": stop_info,
        "log": f"logs/{key}.log",
    }


def main() -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant real downstream four-platform load drill")
    parser.add_argument("--out", default=str(RUNTIME / "real-downstream-drill"))
    parser.add_argument("--build-result", default=str(DEFAULT_BUILD_RESULT))
    parser.add_argument("--java21-home", default=r"F:\System\java\jdk-21.0.6")
    parser.add_argument("--java26-home", default=r"F:\System\java\jdk-25.0.2")
    parser.add_argument("--paper121-template", default=str(PAPER_121_TEMPLATE))
    parser.add_argument("--paper263-template", default=str(PAPER_263_TEMPLATE))
    parser.add_argument("--spigot121-template", default=str(SPIGOT_121_TEMPLATE))
    parser.add_argument("--spigot263-template", default=str(SPIGOT_263_TEMPLATE))
    args = parser.parse_args()

    octant_version = repo_version()
    out = common.resolve_input(args.out)
    build_result_path = common.resolve_input(args.build_result)
    if not build_result_path.is_file():
        print(f"real-downstream-drill: FAILED (missing build result: {build_result_path})", file=sys.stderr)
        return 2
    build = json.loads(build_result_path.read_text(encoding="utf-8"))
    if not build.get("passed"):
        print("real-downstream-drill: FAILED (build result is not passed)", file=sys.stderr)
        return 2
    if build.get("octantVersion") != octant_version:
        print(f"real-downstream-drill: FAILED (build result octantVersion={build.get('octantVersion')} "
              f"!= repo {octant_version})", file=sys.stderr)
        return 2
    downstreams = build.get("downstreams", {})
    if "Scoria" not in downstreams or "Veyra" not in downstreams:
        print("real-downstream-drill: FAILED (build result missing Scoria/Veyra)", file=sys.stderr)
        return 2
    scoria_info = downstreams["Scoria"]
    veyra_info = downstreams["Veyra"]
    scoria_jar = resolve_recorded_path(scoria_info["jar"]["path"])
    veyra_jar = resolve_recorded_path(veyra_info["jar"]["path"])
    for label, jar, entry in (("scoriaJar", scoria_jar, scoria_info), ("veyraJar", veyra_jar, veyra_info)):
        if not jar.is_file():
            print(f"real-downstream-drill: FAILED (missing {label}: {jar})", file=sys.stderr)
            return 2
        if sha256_file(jar) != entry["jar"]["sha256"]:
            print(f"real-downstream-drill: FAILED ({label} sha256 differs from build result)", file=sys.stderr)
            return 2
    java21 = java_from_home(common.resolve_input(args.java21_home))
    java26 = java_from_home(common.resolve_input(args.java26_home))
    templates = {
        "paper-1.21.11": common.resolve_input(args.paper121_template),
        "paper-26.3": common.resolve_input(args.paper263_template),
        "spigot-1.21.11": common.resolve_input(args.spigot121_template),
        "spigot-26.3": common.resolve_input(args.spigot263_template),
    }
    for label, path in (("core121", CORE_121), ("core26", CORE_26)):
        if not path.is_file():
            print(f"real-downstream-drill: FAILED (missing {label}: {path})", file=sys.stderr)
            return 2
    for name in ("work", "logs"):
        remove_path(out / name)
    logs = out / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    scoria_version = str(scoria_info["version"])
    veyra_version = str(veyra_info["version"])
    result: dict[str, object] = {
        "schemaVersion": 1,
        "tool": "octant-real-downstream-drill",
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "passed": False,
        "environment": {
            "host": socket.gethostname(), "python": sys.version.split()[0], "platform": sys.platform,
            "java21": str(java21), "java26": str(java26),
        },
        "artifacts": {
            "core121": {"path": "dist/1.3.0/Octant-1.3.0-mc1.21.jar", "sha256": sha256_file(CORE_121)},
            "core26": {"path": "dist/1.3.0/Octant-1.3.0-mc26.jar", "sha256": sha256_file(CORE_26)},
            "Scoria": {
                "commit": scoria_info["commit"], "version": scoria_version,
                "sha256": sha256_file(scoria_jar), "path": str(scoria_jar),
                "edition": "unsigned-dev-local-flag",
            },
            "Veyra": {
                "commit": veyra_info["commit"], "version": veyra_version,
                "sha256": sha256_file(veyra_jar), "path": str(veyra_jar),
            },
            "buildResult": {
                "path": str(build_result_path), "sha256": sha256_file(build_result_path),
            },
        },
        "deployment": {
            "templateConfig": "plugins/Octant kept from four-end templates",
            "txRecovery": "business",
            "jvmFlags": ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                         "-Dstderr.encoding=UTF-8", "-Dscoria.allowUnsignedDevBuild=true"],
            "note": "Scoria snapshot is an unsigned local dev build; flag only for local drill, not distributable.",
        },
        "platforms": {},
        "errors": [],
    }
    started = time.monotonic()
    code = 0
    try:
        specs = [
            ("paper-1.21.11", CORE_121, java21, 56741),
            ("paper-26.3", CORE_26, java26, 56742),
            ("spigot-1.21.11", CORE_121, java21, 56743),
            ("spigot-26.3", CORE_26, java26, 56744),
        ]
        for key, core, java, port in specs:
            print(f"[phase] {key}: starting", flush=True)
            info = run_platform(key, templates[key], out / "work" / key, logs, java, core,
                                scoria_jar, veyra_jar, port, octant_version, scoria_version, veyra_version)
            result["platforms"][key] = info
            print(f"[phase] {key}: OK elapsed={info['elapsedSec']}s doctor={info['doctor']['line']} "
                  f"scoria={info['scoria']['matrixVerdict']}", flush=True)
        result["passed"] = True
    except DrillError as error:
        result["errors"].append(str(error))
        print(f"real-downstream-drill: FAILED: {error}", file=sys.stderr)
        code = 1
    except Exception as error:  # noqa: BLE001
        result["errors"].append(f"{type(error).__name__}: {error}")
        print(f"real-downstream-drill: FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        code = 1
    result["elapsedSec"] = round(time.monotonic() - started, 3)
    (out / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                                     encoding="utf-8", newline="\n")
    if code == 0:
        print(f"real-downstream-drill: OK platforms={len(result['platforms'])} "
              f"elapsed={result['elapsedSec']}s", flush=True)
    return code


if __name__ == "__main__":
    sys.exit(main())
