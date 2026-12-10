"""Web Console adapter for the asu-jobs every scripts. Run under the scheduler account."""
import csv
from datetime import datetime
import io
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys

WINDOWS = os.name == "nt"
PREFIX = "aiwde-tools-"
NAME = r"[a-z][a-z0-9-]{0,39}"
MARKER = "# every:" + PREFIX


def native(args, **kwargs):
    return subprocess.run(args, check=True, timeout=20, **kwargs)


def manage(operation, args):
    if not WINDOWS:
        from linux_every import read_crontab
        from linux_at import pending
        lines = read_crontab().splitlines(keepends=True) if shutil.which("crontab") else []
        once = {name: (job, row) for name, job, row in pending()} if shutil.which("atq") else {}
    if operation == "list":
        if WINDOWS:
            table = native(["schtasks.exe", "/query", "/fo", "csv", "/nh"], capture_output=True)
            rows = csv.reader(io.StringIO(table.stdout.decode("oem", errors="replace")))
            for row in rows:
                if row and row[0].startswith("\\" + PREFIX):
                    print(" · ".join([row[0][len(PREFIX)+1:], *row[1:]]))
        else:
            for index, line in enumerate(lines[:-1]):
                if line.startswith(MARKER):
                    print(line[len(MARKER):].strip(), lines[index + 1].strip(), sep=" · ")
            for name, (_, row) in once.items():
                print(name, row, sep=" · ")
        return
    name, *args = args
    if not re.fullmatch(NAME, name):
        raise ValueError("Invalid task name")
    if operation == "delete":
        if WINDOWS:
            native(["schtasks.exe", "/delete", "/tn", PREFIX + name, "/f"])
        elif name in once:
            native(["atrm", once[name][0]])
        else:
            index = next((i for i, line in enumerate(lines) if line.rstrip("\r\n") == MARKER + name), -1)
            if index < 0 or index + 1 >= len(lines) or not re.match(r"^[0-9*/]", lines[index+1]):
                raise ValueError("Managed crontab entry missing or modified")
            del lines[index:index+2]
            native(["crontab", "-"], input="".join(lines), text=True)
        return
    if operation != "create":
        raise ValueError("Unknown operation")
    frequency, time, script = args
    if frequency != "once" and (frequency not in ("day", "workday", "weekend") or not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", time)):
        raise ValueError("Invalid schedule")
    if any(c in script for c in "\n\r%"):
        raise ValueError("Unsupported character in script path")
    adapter = "windows_every.py" if WINDOWS else "linux_every.py"
    command = subprocess.list2cmdline([script]) if WINDOWS else shlex.quote(script)
    if not WINDOWS and (name in once or any(line.strip() == MARKER + name for line in lines)):
        raise ValueError("任务名称已存在")
    if frequency == "once":
        when = datetime.strptime(time, "%Y-%m-%dT%H:%M")
        if WINDOWS:
            native([sys.executable, str(Path(__file__).with_name("windows_at.py")), "-n",
                    PREFIX + name, when.strftime("%H:%M"), "on", when.date().isoformat(), command],
                   stdin=subprocess.DEVNULL)
        else:
            from linux_at import create
            create(name, when, script)
        return
    native([sys.executable, str(Path(__file__).with_name(adapter)), "-n", PREFIX + name,
            frequency, "at", time, command], stdin=subprocess.DEVNULL)


if __name__ == "__main__":
    try:
        if WINDOWS:
            manage(sys.argv[1], sys.argv[2:])
        else:
            import fcntl
            with (Path.home() / ".aiwde-tools-cron.lock").open("a") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                manage(sys.argv[1], sys.argv[2:])
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
