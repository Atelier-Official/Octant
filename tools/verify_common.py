"""verify-*.py 共享工具：路径解析、日志匹配、JDK 与 Gradle 缓存定位。

跨平台（Windows / Linux）纯标准库实现，供 tools/verify-*.py 与
tools/nightly-smoke.py 复用；不依赖 PowerShell。
"""

from __future__ import annotations

import os
import pathlib
import re
import shutil
import subprocess
import sys

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent


def ensure_utf8_stdio() -> None:
    """让 stdout/stderr 在 Windows 重定向（GBK 区域设置）下也不因字符集报错。"""
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass


def resolve_input(value: str | os.PathLike[str]) -> pathlib.Path:
    """解析命令行输入路径：绝对路径原样返回；相对路径先看当前目录，再看仓库根。"""
    path = pathlib.Path(value).expanduser()
    if path.is_absolute():
        return path
    if path.exists():
        return path.resolve()
    return REPO_ROOT / path


def split_values(values: list[str] | None) -> list[str]:
    """把 --logs 的值展开为列表；兼容空格分隔（a b）与逗号分隔（a,b）。"""
    out: list[str] = []
    for value in values or []:
        for part in str(value).split(","):
            part = part.strip()
            if part:
                out.append(part)
    return out


def read_text(path: pathlib.Path) -> str:
    return pathlib.Path(path).read_text(encoding="utf-8", errors="replace")


def literal_lines(text: str, needle: str) -> list[str]:
    """等价 PowerShell Select-String -SimpleMatch：返回包含字面子串的所有行。"""
    return [line for line in text.splitlines() if needle in line]


def literal_count(text: str, needle: str) -> int:
    return len(literal_lines(text, needle))


def first_regex_line(text: str, pattern: str) -> str | None:
    """等价 PowerShell Select-String 默认行为：不区分大小写，返回第一条命中行。"""
    regex = re.compile(pattern, re.IGNORECASE)
    for line in text.splitlines():
        if regex.search(line):
            return line
    return None


def regex_search(text: str, pattern: str) -> re.Match[str] | None:
    """等价 PowerShell -match：不区分大小写、跨行搜索。"""
    return re.search(pattern, text, re.IGNORECASE)


def report(name: str, failures: list[str], ok_message: str) -> int:
    if failures:
        for failure in failures:
            print(f"{name}: {failure}", file=sys.stderr)
        return 1
    print(ok_message)
    return 0


def tool_in_home(home: pathlib.Path | str, name: str) -> pathlib.Path | None:
    """在 JDK 根目录的 bin 下找可执行文件（Windows 优先 .exe，其他平台优先无后缀）。"""
    base = pathlib.Path(home) / "bin"
    candidates = [base / f"{name}.exe", base / name] if os.name == "nt" else [base / name, base / f"{name}.exe"]
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def find_jdk(java_home: str | None = None) -> tuple[pathlib.Path | None, pathlib.Path | None]:
    """按 JAVA_HOME_21 → OCTANT_JAVA_HOME_21 → 本机 JDK21 固定路径 → JAVA_HOME → PATH 找 JDK。"""
    candidates: list[str] = []
    if java_home:
        candidates.append(java_home)
    for env_name in ("JAVA_HOME_21", "OCTANT_JAVA_HOME_21"):
        value = os.environ.get(env_name)
        if value:
            candidates.append(value)
    candidates.append(r"F:\System\java\jdk-21.0.6")
    value = os.environ.get("JAVA_HOME")
    if value:
        candidates.append(value)
    for home in candidates:
        javac = tool_in_home(home, "javac")
        java = tool_in_home(home, "java")
        if javac and java:
            return javac, java
    which_javac = shutil.which("javac")
    which_java = shutil.which("java")
    if which_javac and which_java:
        return pathlib.Path(which_javac), pathlib.Path(which_java)
    return None, None


def gradle_user_home() -> pathlib.Path:
    env = os.environ.get("GRADLE_USER_HOME")
    if env:
        return pathlib.Path(env).expanduser()
    return pathlib.Path.home() / ".gradle"


def gradle_module_cache_dir(group: str, name: str) -> pathlib.Path:
    return gradle_user_home() / "caches" / "modules-2" / "files-2.1" / group / name


def find_cached_jar(group: str, name: str) -> pathlib.Path | None:
    """在 Gradle 依赖缓存里找指定构件的最新版本 jar（排除 sources / javadoc）。"""
    base = gradle_module_cache_dir(group, name)
    if not base.is_dir():
        return None
    jars = [
        path
        for path in base.rglob(f"{name}-*.jar")
        if path.is_file() and not path.name.endswith(("-sources.jar", "-javadoc.jar"))
    ]
    if not jars:
        return None

    def version_key(path: pathlib.Path) -> tuple[int, ...]:
        version = path.name[len(name) + 1 : -len(".jar")]
        parts = re.findall(r"\d+", version)
        return tuple(int(part) for part in parts) if parts else (0,)

    jars.sort(key=lambda path: (version_key(path), path.name))
    return jars[-1]


def run_process(command: list[str], cwd: pathlib.Path | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        command,
        cwd=str(cwd) if cwd else None,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
