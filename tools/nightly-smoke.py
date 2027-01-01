#!/usr/bin/env python3
"""夜间冒烟：在干净目录首装 Octant + probe-beta，等待下游探针通过后优雅停服。

只加载 kernel/config/data/stat 四个模块，验证内容：
  - 指定服务端（Paper/Spigot、1.21.11/26.3）能启动并加载 Octant 与 probe-beta；
  - 日志恰好出现一次 probe-downstream passed=true，且平台指纹与期望一致；
  - 收到 stop 后进程以退出码 0 结束（未被强杀）。

用法：
  python tools/nightly-smoke.py --name paper-1.21.11 \
    --server-jar .runtime-test/servers/paper-1.21.11/server.jar \
    --core-jar dist/1.3.0/Octant-1.3.0-mc1.21.jar \
    --probe-jar dist/1.3.0/dev/probe-beta-1.3.0.jar \
    --platform "line=v121 server=1.21.11 java=21 compat=false"
"""

from __future__ import annotations

import argparse
import os
import pathlib
import queue
import shutil
import socket
import subprocess
import sys
import threading
import time

import verify_common as common

MARKER_DEFAULT = "probe-downstream passed=true"

MINIMAL_OCTANT_YML = """# 夜间冒烟：只加载 stat 链路，避免业务模块与第三方插件干扰。
schema-version: 1

modules:
  kernel: true
  config: true
  data: true
  text: false
  action: false
  ui: false
  item: false
  datapack: false
  resourcepack: false
  stat: true
  craft: false
  tx: false
  work: false
  economy: false
  display: false
  script: false
  animation: false

diagnostics:
  command: true
  log-module-states: true
"""


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def resolve_java(value: str | None) -> str:
    if value:
        return value
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = common.tool_in_home(java_home, "java")
        if candidate:
            return str(candidate)
    return shutil.which("java") or "java"


def prepare_work_dir(work: pathlib.Path, core_jar: pathlib.Path, probe_jar: pathlib.Path, port: int) -> None:
    if work.exists():
        shutil.rmtree(work)
    plugins = work / "plugins"
    config = plugins / "Octant"
    config.mkdir(parents=True)

    shutil.copy2(core_jar, plugins / core_jar.name)
    shutil.copy2(probe_jar, plugins / probe_jar.name)

    (work / "eula.txt").write_text("eula=true\n", encoding="utf-8", newline="\n")
    properties = [
        "online-mode=false",
        f"server-port={port}",
        "level-name=world",
        "level-type=minecraft:flat",
        "generate-structures=false",
        "spawn-protection=0",
        "max-players=5",
        "view-distance=2",
        "simulation-distance=2",
        "enable-query=false",
        "enable-rcon=false",
        "motd=Octant nightly smoke",
    ]
    (work / "server.properties").write_text("\n".join(properties) + "\n", encoding="utf-8", newline="\n")
    (config / "octant.yml").write_text(MINIMAL_OCTANT_YML, encoding="utf-8", newline="\n")


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="Octant 夜间冒烟")
    parser.add_argument("--name", default="smoke", help="用例名（用于默认日志名与输出）")
    parser.add_argument("--server-jar", required=True, help="服务端 jar（Paper/Spigot）")
    parser.add_argument("--core-jar", required=True, help="Octant 核心 jar")
    parser.add_argument("--probe-jar", required=True, help="probe-beta jar")
    parser.add_argument("--work-dir", default=None, help="干净运行目录（默认 .runtime-test/nightly/<name>）")
    parser.add_argument("--log", default=None, help="日志输出路径（默认 .runtime-test/nightly/<name>.log）")
    parser.add_argument("--java", default=None, help="java 可执行文件（默认 JAVA_HOME 或 PATH）")
    parser.add_argument("--platform", default=None, help="探针行必须包含的平台指纹子串")
    parser.add_argument("--marker", default=MARKER_DEFAULT, help="等待的探针通过标记")
    parser.add_argument("--port", type=int, default=0, help="服务端端口（0 表示自动挑选空闲端口）")
    parser.add_argument("--timeout", type=int, default=240, help="等待标记出现的秒数上限")
    parser.add_argument("--stop-timeout", type=int, default=60, help="发送 stop 后等待退出的秒数上限")
    args = parser.parse_args(argv)

    name = args.name
    server_jar = common.resolve_input(args.server_jar)
    core_jar = common.resolve_input(args.core_jar)
    probe_jar = common.resolve_input(args.probe_jar)
    for label, path in (("server jar", server_jar), ("core jar", core_jar), ("probe jar", probe_jar)):
        if not path.is_file():
            print(f"nightly-smoke: {label} not found: {path}", file=sys.stderr)
            return 1

    work = common.resolve_input(args.work_dir) if args.work_dir else common.REPO_ROOT / ".runtime-test" / "nightly" / name
    log_path = common.resolve_input(args.log) if args.log else common.REPO_ROOT / ".runtime-test" / "nightly" / f"{name}.log"
    log_path.parent.mkdir(parents=True, exist_ok=True)

    port = args.port or free_port()
    prepare_work_dir(work, core_jar, probe_jar, port)

    java = resolve_java(args.java)
    command = [
        java,
        "-Xms512M",
        "-Xmx2G",
        "-Dfile.encoding=UTF-8",
        "-jar",
        str(server_jar.resolve()),
        "nogui",
    ]
    print(f"nightly-smoke: starting {' '.join(command)} (cwd={work}, port={port})", flush=True)
    process = subprocess.Popen(
        command,
        cwd=str(work),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        bufsize=1,
    )

    lines: queue.Queue[str | None] = queue.Queue()

    def reader() -> None:
        try:
            assert process.stdout is not None
            for line in process.stdout:
                lines.put(line)
        finally:
            lines.put(None)

    threading.Thread(target=reader, daemon=True).start()

    marker_line: str | None = None
    stop_sent_at: float | None = None
    killed = False
    deadline = time.time() + args.timeout

    with log_path.open("w", encoding="utf-8", newline="\n") as log_stream:
        while True:
            try:
                line = lines.get(timeout=0.5)
            except queue.Empty:
                now = time.time()
                if marker_line is None and now > deadline:
                    killed = True
                    process.kill()
                    break
                if stop_sent_at is not None and now - stop_sent_at > args.stop_timeout:
                    killed = True
                    process.kill()
                    break
                if process.poll() is not None and lines.empty():
                    break
                continue

            if line is None:
                break
            log_stream.write(line)
            log_stream.flush()
            print(line.rstrip(), flush=True)

            if args.marker in line and marker_line is None:
                marker_line = line.rstrip("\r\n")
                time.sleep(1.0)
                if process.stdin is not None:
                    try:
                        process.stdin.write("stop\n")
                        process.stdin.flush()
                    except OSError:
                        pass
                stop_sent_at = time.time()

    try:
        process.wait(timeout=30)
    except subprocess.TimeoutExpired:
        killed = True
        process.kill()
        process.wait()

    log_text = common.read_text(log_path)
    marker_count = common.literal_count(log_text, args.marker)

    problems: list[str] = []
    if marker_count != 1:
        problems.append(f"marker count={marker_count} (expected 1): {args.marker}")
    if marker_line is None:
        problems.append("marker was never printed before timeout")
    elif args.platform and args.platform.lower() not in marker_line.lower():
        problems.append(f"platform fingerprint mismatch: '{args.platform}' not found in marker line")
    if killed:
        problems.append("server process was killed after timeout")
    if process.returncode != 0:
        problems.append(f"server exit code={process.returncode}")

    print(f"SUMMARY name={name} exit={process.returncode} marker_count={marker_count} killed={killed} log={log_path}")
    if problems:
        for problem in problems:
            print(f"nightly-smoke: {problem}", file=sys.stderr)
        return 1
    print(f"nightly-smoke: OK ({name}, exit=0, marker=1)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
