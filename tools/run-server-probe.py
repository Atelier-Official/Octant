import subprocess
import sys
import time

cwd, java, jar, log_path = sys.argv[1:5]
mode = sys.argv[5] if len(sys.argv) > 5 else "normal"
trigger = sys.argv[6] if len(sys.argv) > 6 else "seeded=true"
command = sys.argv[7] if len(sys.argv) > 7 else None

cmd = [java, "-Xms1G", "-Xmx2G", "-Dfile.encoding=UTF-8", "-jar", jar, "nogui"]
process = subprocess.Popen(
    cmd,
    cwd=cwd,
    stdin=subprocess.PIPE,
    stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT,
    text=True,
    encoding="utf-8",
    errors="replace",
    bufsize=1,
)

deadline = time.time() + 240
stop_sent = False
saw_resourcepack = False
saw_furniture_load = False
saw_status = False
killed = False
seed_sent = False
command_sent = False
command_sent_at = 0.0
done_at = 0.0

with open(log_path, "w", encoding="utf-8") as log:
    while True:
        line = process.stdout.readline()
        if line:
            log.write(line)
            log.flush()
            print(line.rstrip())
            if "Resource pack probe (runtime):" in line:
                saw_resourcepack = True
            if "Octant furniture datapack loaded" in line:
                saw_furniture_load = True
            if "Datapack probe (runtime status):" in line:
                saw_status = True
            if "Done (" in line and not done_at:
                done_at = time.time()

            if command and "Done (" in line and not command_sent:
                time.sleep(0.3)
                process.stdin.write(command + "\n")
                process.stdin.flush()
                command_sent = True
                command_sent_at = time.time()

            if mode == "plain":
                # 普通业务插件启动验证：Done 后等命令发送满 10 秒即可停服，
                # 不依赖 resourcepack / datapack 探针的输出。
                if done_at and not stop_sent:
                    sent_at = max(done_at, command_sent_at)
                    if time.time() - sent_at > 10:
                        process.stdin.write("stop\n")
                        process.stdin.flush()
                        stop_sent = True
            elif mode == "kill":
                if "Done (" in line and not seed_sent:
                    time.sleep(0.5)
                    process.stdin.write("probe craft-orphan\n")
                    process.stdin.flush()
                    seed_sent = True
                if trigger in line:
                    time.sleep(0.5)
                    process.kill()
                    killed = True
                    break
            elif saw_resourcepack and saw_status and not stop_sent:
                if command and (not command_sent or time.time() - command_sent_at < 8):
                    pass
                else:
                    time.sleep(2)
                    process.stdin.write("stop\n")
                    process.stdin.flush()
                    stop_sent = True
        elif process.poll() is not None:
            break
        else:
            time.sleep(0.1)

        if time.time() > deadline and not stop_sent and not killed:
            process.stdin.write("stop\n")
            process.stdin.flush()
            stop_sent = True

if not killed:
    try:
        process.wait(timeout=90)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()

print("EXIT_CODE=" + str(process.returncode))
print("RESOURCEPACK=" + str(saw_resourcepack))
print("FURNITURE_LOAD=" + str(saw_furniture_load))
print("STATUS=" + str(saw_status))
print("KILLED=" + str(killed))
