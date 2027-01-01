#!/usr/bin/env python3
"""为夜间冒烟准备服务端 jar。

- paper：走 PaperMC 官方 Fill v3 API 拉取指定版本的最新构建，并校验 SHA-256。
- spigot：下载官方 BuildTools.jar 并现场构建（需要 git、网络与对应 JDK；
  首次构建约 5–15 分钟，产物可由 CI 缓存复用），不依赖第三方转载源。

用法：
  python tools/fetch-server.py --server paper --version 1.21.11 --out .runtime-test/servers/paper-1.21.11/server.jar
  python tools/fetch-server.py --server spigot --version 1.21.11 --out .runtime-test/servers/spigot-1.21.11/server.jar --reuse
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import urllib.request

import verify_common as common

FILL_PAPER_LATEST = "https://fill.papermc.io/v3/projects/paper/versions/{version}/builds/latest"
BUILDTOOLS_URL = (
    "https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar"
)
USER_AGENT = "octant-ci/1.0 (+https://github.com/octant)"


def download(url: str, dest: pathlib.Path, expected_sha256: str | None = None) -> str:
    """流式下载到 dest，返回实际 SHA-256（小写）；与期望不符时删除临时产物并报错。"""
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    digest = hashlib.sha256()
    with urllib.request.urlopen(request, timeout=120) as response, dest.open("wb") as stream:
        while True:
            chunk = response.read(1 << 20)
            if not chunk:
                break
            stream.write(chunk)
            digest.update(chunk)
    actual = digest.hexdigest().lower()
    if expected_sha256 and actual != expected_sha256.lower():
        dest.unlink(missing_ok=True)
        raise SystemExit(f"sha256 mismatch for {url}: expected {expected_sha256}, got {actual}")
    return actual


def fetch_paper(version: str, out: pathlib.Path) -> None:
    api = FILL_PAPER_LATEST.format(version=version)
    request = urllib.request.Request(api, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        meta = json.load(response)
    download_info = meta["downloads"]["server:default"]
    url = download_info["url"]
    expected = download_info["checksums"]["sha256"]
    print(f"paper {version}: latest build={meta['id']} channel={meta.get('channel')} file={download_info['name']}")
    out.parent.mkdir(parents=True, exist_ok=True)
    partial = out.with_name(out.name + ".part")
    actual = download(url, partial, expected)
    os.replace(partial, out)
    print(f"fetched paper {version} build={meta['id']} sha256={actual} -> {out}")


def fetch_spigot(version: str, out: pathlib.Path, java: str, cache_dir: pathlib.Path) -> None:
    cache_dir.mkdir(parents=True, exist_ok=True)
    buildtools = cache_dir / "BuildTools.jar"
    if not buildtools.is_file() or buildtools.stat().st_size < 100_000:
        print(f"downloading {BUILDTOOLS_URL} ...")
        partial = buildtools.with_name(buildtools.name + ".part")
        download(BUILDTOOLS_URL, partial)
        os.replace(partial, buildtools)

    work = cache_dir / f"build-{version}"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True)

    command = [java, "-jar", str(buildtools), "--rev", version]
    print("running " + " ".join(command) + f" (cwd={work})")
    result = subprocess.run(command, cwd=str(work))
    if result.returncode != 0:
        raise SystemExit(f"BuildTools failed for rev {version} with exit code {result.returncode}")

    produced = [
        path
        for path in work.glob("spigot-*.jar")
        if not path.name.endswith(("-sources.jar", "-javadoc.jar", "-deprecated.jar"))
    ]
    if not produced:
        raise SystemExit(f"BuildTools finished but no spigot-*.jar was found under {work}")
    exact = [path for path in produced if path.name == f"spigot-{version}.jar"]
    chosen = exact[0] if exact else max(produced, key=lambda path: path.stat().st_mtime)

    out.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(chosen, out)
    print(f"built spigot {version} ({chosen.name}) -> {out}")


def main(argv: list[str] | None = None) -> int:
    common.ensure_utf8_stdio()
    parser = argparse.ArgumentParser(description="夜间冒烟服务端 jar 获取")
    parser.add_argument("--server", choices=("paper", "spigot"), required=True)
    parser.add_argument("--version", required=True, help="Minecraft 版本，如 1.21.11 或 26.3")
    parser.add_argument("--out", required=True, help="输出 jar 路径")
    parser.add_argument("--reuse", action="store_true", help="输出已存在且非空时直接复用")
    parser.add_argument("--java", default=None, help="BuildTools 使用的 java（默认 JAVA_HOME 或 PATH）")
    parser.add_argument("--cache-dir", default=None, help="Spigot 构建缓存目录（默认 ~/.octant-buildtools）")
    args = parser.parse_args(argv)

    out = pathlib.Path(args.out).expanduser()
    if args.reuse and out.is_file() and out.stat().st_size > 0:
        print(f"reused {out} ({out.stat().st_size} bytes)")
        return 0

    if args.server == "paper":
        fetch_paper(args.version, out)
        return 0

    java = args.java
    if not java:
        java_home = os.environ.get("JAVA_HOME")
        if java_home:
            candidate = common.tool_in_home(java_home, "java")
            if candidate:
                java = str(candidate)
    if not java:
        java = shutil.which("java") or "java"
    cache_dir = pathlib.Path(args.cache_dir).expanduser() if args.cache_dir else pathlib.Path.home() / ".octant-buildtools"
    fetch_spigot(args.version, out, java, cache_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
