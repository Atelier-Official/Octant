import pathlib
import queue
import subprocess
import sys
import threading
import time

cwd, java, jar, log_path = sys.argv[1:5]
marker = sys.argv[5] if len(sys.argv) > 5 else "probe-downstream passed=true"
timeout_seconds = int(sys.argv[6]) if len(sys.argv) > 6 else 240

log_file = pathlib.Path(log_path)
log_file.parent.mkdir(parents=True, exist_ok=True)

command = [java, "-Xms1G", "-Xmx2G", "-Dfile.encoding=UTF-8", "-jar", jar, "nogui"]
process = subprocess.Popen(
    command,
    cwd=cwd,
    stdin=subprocess.PIPE,
    stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT,
    text=True,
    encoding="utf-8",
    errors="replace",
    bufsize=1,
)

lines = queue.Queue()


def reader():
    for line in process.stdout:
        lines.put(line)
    lines.put(None)


thread = threading.Thread(target=reader, daemon=True)
thread.start()

seen = False
stop_sent_at = None
deadline = time.time() + timeout_seconds
killed = False

with log_file.open("w", encoding="utf-8") as log:
    while True:
        try:
            line = lines.get(timeout=0.5)
        except queue.Empty:
            if process.poll() is not None:
                break
            if not seen and time.time() > deadline:
                process.kill()
                killed = True
                break
            continue

        if line is None:
            break
        log.write(line)
        log.flush()
        print(line.rstrip())

        if marker in line and not seen:
            seen = True
            time.sleep(1.0)
            process.stdin.write("stop\n")
            process.stdin.flush()
            stop_sent_at = time.time()

        if stop_sent_at and time.time() - stop_sent_at > 60:
            process.kill()
            killed = True
            break

try:
    process.wait(timeout=30)
except subprocess.TimeoutExpired:
    process.kill()
    killed = True
    process.wait()

print("EXIT_CODE=" + str(process.returncode))
print("MARKER_SEEN=" + str(seen))
print("KILLED=" + str(killed))
if not seen:
    sys.exit(2)
