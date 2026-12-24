"""Bounded Codex model/list probe. No thread, model turn, tools, Worker registration or task."""
from __future__ import annotations

import argparse
import json
import os
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from aiw_model.codex import StdioSession, preflight
from platform_adapters.model_runtime import ModelCall


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, new_url):
        return None


def api_catalog(token, endpoint):
    base = (endpoint or "https://api.openai.com/v1").rstrip("/")
    parsed = urllib.parse.urlsplit(base)
    if (not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment
            or not (parsed.scheme == "https" or parsed.scheme == "http" and parsed.hostname in {"127.0.0.1", "localhost", "::1"})):
        raise RuntimeError("MODEL_DIRECTORY_ENDPOINT_INVALID")
    request = urllib.request.Request(base + "/models", headers={"Authorization": "Bearer " + token, "Accept": "application/json"})
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=12) as response:
            raw = response.read(131073)
            if len(raw) > 131072:
                raise RuntimeError("MODEL_DIRECTORY_LIMIT")
            return json.loads(raw)
    except urllib.error.HTTPError as error:
        if error.code in {401, 403, 429}:
            raise RuntimeError(f"MODEL_AUTH_REMOTE_REJECTED_{error.code}") from None
        raise


def read_catalog(session):
    models, cursors = [], set()
    cursor = None
    for _page in range(10):
        params = {"limit": 100, "includeHidden": False}
        if cursor is not None:
            params["cursor"] = cursor
        result = session.rpc("model/list", params)
        if not isinstance(result.get("data"), list):
            raise RuntimeError("MODEL_DIRECTORY_FORMAT_UNSUPPORTED")
        for row in result["data"]:
            if not isinstance(row, dict) or row.get("hidden") is True:
                continue
            models.append({key: row[key] for key in ("model", "displayName", "supportedReasoningEfforts", "defaultReasoningEffort") if key in row})
            if len(models) >= 500:
                return {"data": models}
        cursor = result.get("nextCursor")
        if cursor is None:
            return {"data": models}
        if not isinstance(cursor, str) or cursor in cursors:
            raise RuntimeError("MODEL_DIRECTORY_CURSOR_INVALID")
        cursors.add(cursor)
    raise RuntimeError("MODEL_DIRECTORY_LIMIT")


def probe(executable, guard_home):
    attempt = ModelCall(20, "MODEL_DIRECTORY_TIMEOUT")
    environment = dict(os.environ)
    if guard_home:
        environment["CODEX_HOME"] = guard_home
    session = None
    # Never use the repository or a Plan workspace as the probe's current directory.
    directory = tempfile.mkdtemp(prefix="aiw-model-directory-")
    try:
        try:
            command = preflight(executable)
        except (ValueError, RuntimeError):
            raise RuntimeError("MODEL_DIRECTORY_CODEX_UNAVAILABLE") from None
        session = StdioSession(attempt, directory, argv=[command, "app-server", "--listen", "stdio://"], environment=environment)
        initialized = session.rpc("initialize", {"clientInfo": {"name": "aiw_model_directory", "version": "1"}, "capabilities": {"experimentalApi": True}})
        if not isinstance(initialized.get("userAgent"), str):
            raise RuntimeError("MODEL_DIRECTORY_FORMAT_UNSUPPORTED")
        session.send({"method": "initialized", "params": {}}, time.monotonic() + min(10, attempt.remaining()))
        account = session.rpc("account/read", {"refreshToken": False}).get("account")
        if not isinstance(account, dict) or account.get("type") not in {"chatgpt", "apiKey"}:
            raise RuntimeError("MODEL_DIRECTORY_LOGIN_REQUIRED")
        return read_catalog(session)
    finally:
        try:
            if session:
                session.close()
        finally:
            try:
                Path(directory).rmdir()  # Retain unexpected contents; never recursively delete a probe directory.
            except OSError:
                pass


def main():
    parser = argparse.ArgumentParser()
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--codex")
    source.add_argument("--api", action="store_true")
    parser.add_argument("--guard-home", default="")
    args = parser.parse_args()
    try:
        raw = sys.stdin.buffer.read(65537)
        if len(raw) > 65536:
            raise RuntimeError("MODEL_DIRECTORY_LIMIT")
        request = json.loads(raw)
        result = api_catalog(request["token"], request["endpoint"]) if args.api else probe(args.codex, args.guard_home)
        print(json.dumps(result, ensure_ascii=False))
        return 0
    except Exception as error:
        allowed = {"MODEL_DIRECTORY_LOGIN_REQUIRED", "MODEL_DIRECTORY_CODEX_UNAVAILABLE", "MODEL_DIRECTORY_TIMEOUT",
                   "MODEL_DIRECTORY_ENDPOINT_INVALID", "MODEL_AUTH_REMOTE_REJECTED_401",
                   "MODEL_AUTH_REMOTE_REJECTED_403", "MODEL_AUTH_REMOTE_REJECTED_429"}
        code = str(error) if str(error) in allowed else "MODEL_DIRECTORY_PROBE_FAILED"
        print(json.dumps({"code": code}))
        return 1


if __name__ == "__main__":
    sys.exit(main())
