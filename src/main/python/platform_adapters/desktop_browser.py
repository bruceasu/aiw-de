"""Own a Chromium app window through an inherited, local DevTools pipe."""

from collections import deque
import ipaddress
import json
import os
from pathlib import Path
from queue import Empty, Queue
import subprocess
import sys
from threading import Thread
from time import monotonic, sleep
from urllib.parse import urlsplit


def origin(url):
    parts = urlsplit(url)
    host = parts.hostname
    if host:
        try:
            host = ipaddress.ip_address(host).compressed
        except ValueError:
            host = host.encode("idna").decode("ascii")
    return parts.scheme, host, parts.port or (443 if parts.scheme == "https" else 80)


def windows_app_paths(name):
    import winreg

    key = rf"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\{name}"
    for hive in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
        for view in (winreg.KEY_WOW64_64KEY, winreg.KEY_WOW64_32KEY):
            try:
                with winreg.OpenKey(hive, key, 0, winreg.KEY_QUERY_VALUE | view) as entry:
                    value, kind = winreg.QueryValueEx(entry, None)
                if kind == winreg.REG_EXPAND_SZ:
                    value = winreg.ExpandEnvironmentStrings(value)
                if isinstance(value, str) and (path := Path(value.strip('" '))).is_absolute():
                    yield path
            except OSError:
                continue


def chromium_candidates(env):
    if os.name == "nt":
        # os.environ normalizes Windows names to uppercase. A dict copy loses its case-insensitive lookup.
        env = {name.upper(): value for name, value in env.items()}
        names = ("chrome.exe", "msedge.exe", "chromium.exe")
        installs = ("Google/Chrome/Application/chrome.exe", "Microsoft/Edge/Application/msedge.exe",
                    "Chromium/Application/chrome.exe")
        roots = tuple(Path(env[name]) for name in ("LOCALAPPDATA", "PROGRAMFILES", "PROGRAMW6432", "PROGRAMFILES(X86)")
                      if env.get(name))
        for name, install in zip(names, installs):
            yield from windows_app_paths(name)
            yield from (root / install for root in roots)
    elif sys.platform == "darwin":
        for name in ("Google Chrome", "Microsoft Edge", "Chromium"):
            for root in (Path("/Applications"), Path.home() / "Applications"):
                yield root / f"{name}.app" / "Contents" / "MacOS" / name
        return
    else:
        names = ("google-chrome", "google-chrome-stable", "microsoft-edge", "chromium", "chromium-browser")
    path = [Path(part.strip('" ')) for part in env.get("PATH", "").split(os.pathsep) if part.strip('" ')]
    yield from (directory / name for name in names for directory in path if directory.is_absolute())


def launch_with_pipe(browser, profile, url):
    options = [str(browser), f"--user-data-dir={profile}", "--no-first-run", "--no-default-browser-check", "--disable-background-mode",
               "--remote-debugging-pipe", f"--app={url}"]
    to_browser, send = os.pipe()
    receive, from_browser = os.pipe()
    try:
        if os.name == "nt":
            import msvcrt
            handles = [msvcrt.get_osfhandle(fd) for fd in (to_browser, from_browser)]
            for fd in (to_browser, from_browser):
                os.set_inheritable(fd, True)
            startup = subprocess.STARTUPINFO(lpAttributeList={"handle_list": handles})
            options.append(f"--remote-debugging-io-pipes={handles[0]},{handles[1]}")
            process = subprocess.Popen(options, startupinfo=startup, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        else:
            # Chromium expects descriptors 3 and 4 on Unix. Remap in a fresh interpreter before exec.
            remap = ("import os,sys\na,b=map(int,sys.argv[1:3])\nx,y=os.dup(a),os.dup(b)\n"
                     "os.dup2(x,3);os.dup2(y,4)\n"
                     "for fd in (a,b):\n if fd not in (3,4): os.close(fd)\n"
                     "os.execv(sys.argv[3],sys.argv[3:])")
            process = subprocess.Popen([sys.executable, "-I", "-c", remap, str(to_browser), str(from_browser), *options],
                                       pass_fds=(to_browser, from_browser), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except BaseException:
        os.close(send)
        os.close(receive)
        raise
    finally:
        os.close(to_browser)
        os.close(from_browser)
    return process, os.fdopen(send, "wb"), os.fdopen(receive, "rb")


class BrowserPipe:
    def __init__(self, stream, response):
        self.stream = stream
        self.messages = Queue()
        self.events = deque()
        self.seq = 0

        def read_messages():
            pending = b""
            try:
                with response:
                    while chunk := response.read1(65536):
                        *messages, pending = (pending + chunk).split(b"\0")
                        for message in messages:
                            if message:
                                self.messages.put(json.loads(message))
            finally:
                self.messages.put(None)

        Thread(target=read_messages, daemon=True).start()

    def send(self, method, params=None, session=None):
        self.seq += 1
        message = {"id": self.seq, "method": method, "params": params or {}}
        if session:
            message["sessionId"] = session
        self.stream.write(json.dumps(message).encode() + b"\0")
        self.stream.flush()
        return self.seq

    def call(self, method, params=None, session=None):
        request = self.send(method, params, session)
        deadline = monotonic() + 5
        while monotonic() < deadline:
            try:
                reply = self.messages.get(timeout=max(0, deadline - monotonic()))
            except Empty:
                break
            if reply is None:
                raise EOFError("Browser exited")
            if reply.get("id") == request:
                if "error" in reply:
                    raise RuntimeError(reply["error"].get("message", "Browser command failed"))
                return reply.get("result", {})
            if "method" in reply:
                self.events.append(reply)
        raise TimeoutError(method)

    def next_event(self):
        return self.events.popleft() if self.events else self.messages.get()


def run_chromium(browser, profile, url, fullscreen):
    profile.mkdir(parents=True, exist_ok=True)
    # Install the window controls before the first Plane document can receive input.
    splash = profile / "aiw-desktop-start.html"
    splash.write_text('<!doctype html><title>AIW Control Plane</title><style>html{background:#080e17}</style>',
                      encoding="utf-8")
    initial_page = splash.resolve().as_uri()
    process, stream, response = launch_with_pipe(browser, profile, initial_page)
    attached = False
    try:
        pipe = BrowserPipe(stream, response)
        deadline = monotonic() + 8
        target = None
        while not target and monotonic() < deadline:
            targets = pipe.call("Target.getTargets")["targetInfos"]
            target = next((item for item in targets if item["type"] == "page" and item["url"] == initial_page), None)
            if not target:
                sleep(0.2)
        if not target:
            return False
        target_id = target["targetId"]
        session = pipe.call("Target.attachToTarget", {"targetId": target_id, "flatten": True})["sessionId"]
        window = pipe.call("Browser.getWindowForTarget", {"targetId": target_id})["windowId"]
        pipe.call("Page.enable", session=session)
        frame = pipe.call("Page.getFrameTree", session=session)["frameTree"]["frame"]["id"]
        pipe.call("Runtime.enable", session=session)
        pipe.call("Runtime.addBinding", {"name": "__aiwDesktopControl"}, session)
        preload = f"""if (top === self && location.origin === new URL({json.dumps(url)}).origin) {{
          Object.defineProperty(window, 'aiwDesktopHost', {{ value: Object.freeze({{
            close: () => {{ __aiwDesktopControl('close'); return true; }},
            toggleFullscreen: () => {{ __aiwDesktopControl('fullscreen'); return true; }}
          }}) }});
        }}"""
        pipe.call("Page.addScriptToEvaluateOnNewDocument", {"source": preload}, session)
        state = "fullscreen" if fullscreen else "normal"
        pipe.call("Browser.setWindowBounds", {"windowId": window, "bounds": {"windowState": state}})
        pipe.send("Page.navigate", {"url": url}, session)
        attached = True
        allowed_contexts = set()
        while event := pipe.next_event():
            if event.get("sessionId") != session:
                continue
            method, data = event.get("method"), event.get("params", {})
            if method == "Runtime.executionContextCreated":
                context = data["context"]
                auxiliary = context.get("auxData", {})
                if auxiliary.get("isDefault") and auxiliary.get("frameId") == frame and origin(context["origin"]) == origin(url):
                    allowed_contexts.add(context["id"])
            elif method == "Runtime.executionContextsCleared":
                allowed_contexts.clear()
            elif method == "Runtime.executionContextDestroyed":
                allowed_contexts.discard(data.get("executionContextId"))
            elif method == "Page.frameNavigated" and not data["frame"].get("parentId"):
                next_frame = data["frame"]["id"]
                if next_frame != frame:
                    allowed_contexts.clear()
                    frame = next_frame
            elif method == "Runtime.bindingCalled" and data.get("name") == "__aiwDesktopControl" \
                    and data.get("executionContextId") in allowed_contexts:
                if data.get("payload") == "close":
                    pipe.send("Browser.close")
                    break
                if data.get("payload") == "fullscreen":
                    bounds = pipe.call("Browser.getWindowBounds", {"windowId": window})["bounds"]
                    state = "normal" if bounds.get("windowState") == "fullscreen" else "fullscreen"
                    if bounds.get("windowState") not in ("normal", "fullscreen"):
                        pipe.call("Browser.setWindowBounds", {"windowId": window, "bounds": {"windowState": "normal"}})
                    pipe.call("Browser.setWindowBounds", {"windowId": window, "bounds": {"windowState": state}})
        return True
    except (EOFError, OSError, TimeoutError, RuntimeError):
        return attached
    finally:
        stream.close()
        try:
            process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            process.terminate()
