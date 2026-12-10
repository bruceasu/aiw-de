"""One-time jobs in the service account's at queue."""
import datetime
import os
import re
import shlex
import subprocess

QUEUE = "j"
MARKER = "# aiwde-tools-at:"


def pending():
    result = subprocess.run(["atq", "-q", QUEUE], capture_output=True, check=True, timeout=10)
    for row in result.stdout.decode(errors="replace").splitlines():
        fields = row.split()
        if not fields or not fields[0].isdigit():
            continue
        job = fields[0]
        body = subprocess.run(["at", "-c", job], capture_output=True, timeout=10)
        if body.returncode:
            continue  # The job may have fired since atq.
        for line in body.stdout.splitlines():
            match = re.fullmatch(rb"# aiwde-tools-at:([a-z][a-z0-9-]{0,39})", line)
            if match:
                yield match[1].decode(), job, row
                break


def create(name, when, script):
    if when <= datetime.datetime.now():
        raise ValueError("请选择服务器当地时间的未来时刻")
    # at saves its submitting environment. Pass only the variables the job needs.
    env = {k: os.environ[k] for k in ("HOME", "PATH", "LANG", "TZ", "USER", "LOGNAME") if k in os.environ}
    subprocess.run(["at", "-q", QUEUE, "-t", when.strftime("%Y%m%d%H%M")],
                   input=f"{MARKER}{name}\nexec {shlex.quote(script)}\n", text=True,
                   env=env, check=True, timeout=10)
