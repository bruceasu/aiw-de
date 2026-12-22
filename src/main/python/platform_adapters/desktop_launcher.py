"""Open the Plane desktop, starting a local Plane only when needed."""

from contextlib import contextmanager
import argparse
import hashlib
from http.client import HTTPConnection, HTTPSConnection, HTTPException
from importlib.resources import files
import ipaddress
import os
from pathlib import Path
import re
from queue import Empty, Queue
import shutil
import subprocess
import sys
from threading import Thread
from time import monotonic, sleep
from urllib.parse import urlsplit, urlunsplit
import webbrowser

from platform_adapters.desktop_browser import chromium_candidates, origin, run_chromium


def configuration(directory):
    values = {}
    for path in (Path.home() / ".config" / "aid-de" / ".env", directory / ".env"):
        if not path.is_file():
            continue
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            match = re.fullmatch(r"\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)", line)
            if match:
                key, value = match.groups()
                value = value.strip()
                if len(value) >= 2 and value[0] in "\"'" and value[0] == value[-1]:
                    value = value[1:-1]
                else:
                    value = re.split(r"\s+#", value, maxsplit=1)[0].rstrip()
                values[key] = value
    return {**values, **os.environ}


def boolean(value):
    normalized = value.strip().lower()
    if normalized in {"true", "1", "yes", "on"}:
        return True
    if normalized in {"false", "0", "no", "off", ""}:
        return False
    raise ValueError("Boolean desktop settings accept true or false.")


def desktop_url(value):
    parts = urlsplit(value.strip())
    if parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None or parts.query or parts.fragment:
        raise ValueError("AIW_DESKTOP_URL must be an HTTP or HTTPS address without credentials, query or fragment.")
    if parts.port == 0:
        raise ValueError("AIW_DESKTOP_URL must use a nonzero port.")
    path = parts.path.rstrip("/")
    if not path.endswith("/ui"):
        path += "/ui"
    return urlunsplit((parts.scheme, parts.netloc.lower(), path, "", ""))


def is_loopback(hostname):
    if hostname == "localhost":
        return True
    try:
        return ipaddress.ip_address(hostname).is_loopback
    except ValueError:
        return False


def service_status(url):
    parts = urlsplit(url)
    connect = HTTPSConnection if parts.scheme == "https" else HTTPConnection
    responses = []
    failed = []
    asset = parts.path + "/console.js"
    for path in (asset, parts.path + "/login", parts.path):
        connection = connect(parts.hostname, parts.port, timeout=5)
        try:
            connection.connect()
            connection.sock.settimeout(2)
            connection.request("GET", path, headers={"Connection": "close"})
            response = connection.getresponse()
            responses.append(f"{path}: HTTP {response.status}")
            if response.status == 200:
                if path == asset:
                    if response.read(64).startswith(b"/* AIW:DE Web Console */"):
                        return "ready", ""
                elif (title := re.search(rb"<title\b[^>]*>([^<]+)</title\s*>", response.read(8192), re.IGNORECASE)) \
                        and b"AIW:DE" in title[1].upper():
                    return "ready", ""
        except ConnectionRefusedError:
            if not responses and not failed:
                return "absent", ""
            failed.append(f"{path}: connection refused")
        except TimeoutError:
            failed.append(f"{path}: request timed out")
        except (OSError, HTTPException) as error:
            failed.append(f"{path}: {type(error).__name__}")
        finally:
            connection.close()
    return ("occupied" if responses and not failed else "unresponsive"), ", ".join(responses + failed)


@contextmanager
def desktop_lock(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a+b") as handle:
        handle.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            yield False
        else:
            yield True


def start_plane(directory, env, port):
    installed = (directory / "app.jar").is_file()
    if installed:
        command = [sys.executable, str(directory / "aiwde.py"), "start", "plane", "--no-browser"]
    else:
        maven = shutil.which("mvn", path=env.get("PATH"))
        if not (directory / "pom.xml").is_file() or not maven:
            raise OSError("Cannot start the local Plane. Set JAVA_HOME and add Maven to PATH.")
        command = [maven, "spring-boot:run"]
    log_dir = directory / "logs"
    log_dir.mkdir(exist_ok=True)
    log = log_dir / "desktop-start.log"
    child_env = {**env, "AIW_PORT": str(port), "AIWDE_DESKTOP_OPEN_BROWSER": "false"}
    background = {"creationflags": subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt" else {"start_new_session": True}
    with log.open("ab") as output:
        process = subprocess.Popen(command, cwd=directory, env=child_env, stdin=subprocess.DEVNULL,
                                   stdout=output, stderr=subprocess.STDOUT, **background)
    return process, log


def ensure_local_plane(directory, env, url):
    status, detail = service_status(url)
    if status == "unresponsive":
        sleep(0.5)
        status, detail = service_status(url)
    if status == "ready":
        return
    if status == "occupied":
        raise OSError(f"Could not identify a Plane console at {url} ({detail}).")
    if status == "unresponsive":
        raise OSError(f"Could not confirm the service at {url} ({detail}).")
    process, log = start_plane(directory, env, origin(url)[2])
    deadline = monotonic() + 90
    while monotonic() < deadline:
        status, detail = service_status(url)
        if status == "ready":
            return
        if process.poll() is not None:
            raise OSError(f"The Plane exited during startup. See {log}")
        sleep(0.5)
    message = f"The Plane is still starting or unavailable at {url}."
    if detail:
        message += f" Last check: {detail}."
    raise TimeoutError(f"{message} See {log}")


def open_browser(env, url, profiles, fullscreen):
    for browser in dict.fromkeys(chromium_candidates(env)):
        if browser.is_file() and os.access(browser, os.X_OK):
            try:
                if run_chromium(browser, profiles / browser.name.lower(), url, fullscreen):
                    return True
            except OSError:
                continue
    if os.name == "nt" and run_webview2(url, profiles / "webview2", fullscreen):
        return True
    print("No managed desktop window could be opened. Using the system browser.", file=sys.stderr)
    return webbrowser.open(url, new=1)


def run_webview2(url, profile, fullscreen):
    try:
        script = files("platform_adapters").joinpath("desktop_webview.py").read_text(encoding="utf-8")
        mode = "true" if fullscreen else "false"
        host = subprocess.Popen([sys.executable, "-I", "-B", "-c", script, url, str(profile), mode],
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    except OSError:
        return False
    ready = Queue(maxsize=1)

    def read_ready():
        with host.stdout:
            ready.put(any(line.strip() == b"AIW_WEBVIEW2_READY" for line in host.stdout))

    Thread(target=read_ready, daemon=True).start()
    try:
        if ready.get(timeout=12):
            host.wait()
            return True
    except Empty:
        pass
    if host.poll() is None:
        host.terminate()
    return False


def main(argv=None, directory=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--open-only", metavar="URL", help="Connect to a running console without starting a service")
    parser.add_argument("--windowed", action="store_true", help="Open in a normal window")
    args = parser.parse_args(argv)
    directory = (directory or Path.cwd()).resolve()
    try:
        env = dict(os.environ) if args.open_only else configuration(directory)
        default = f"http://127.0.0.1:{env.get('AIW_PORT', '8080')}/ui"
        url = desktop_url(args.open_only or env.get("AIW_DESKTOP_URL", default))
        fullscreen = not args.windowed and boolean(env.get("AIW_DESKTOP_FULLSCREEN", "true"))
        remote = boolean(env.get("AIW_DESKTOP_REMOTE", "false")) or not is_loopback(urlsplit(url).hostname)
        profiles = Path.home() / ".aiw" / "desktop-browser"
        address_key = hashlib.sha256(url.encode()).hexdigest()[:20]
        profiles = profiles / address_key
        with desktop_lock(profiles / "window.lock") as acquired:
            if not acquired:
                print("The Plane desktop is already open.")
                return 0
            if not args.open_only and not remote:
                ensure_local_plane(directory, env, url)
            if open_browser(env, url, profiles, fullscreen):
                return 0
            print(f"Open the Plane console at {url}", file=sys.stderr)
    except (OSError, ValueError) as error:
        print(f"Plane desktop: {error}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
