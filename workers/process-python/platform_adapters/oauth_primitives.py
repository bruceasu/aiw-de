"""Platform copy of the fixed-origin OAuth helpers used by the Control Plane."""
from __future__ import annotations

import json
import time
import urllib.error
import urllib.parse
import urllib.request

ISSUER = "https://auth.openai.com"
RESOURCE = "https://api.openai.com/v1"
SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_args, **_kwargs):
        return None


def request_json(url, form=None):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != "https" or parsed.hostname != "auth.openai.com" or parsed.port is not None or parsed.username or parsed.password:
        raise ValueError("OAuth 端点来源无效。")
    data = urllib.parse.urlencode(form).encode() if form is not None else None
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json"})
    try:
        with urllib.request.build_opener(NoRedirect()).open(request, timeout=12) as response:
            chunks, size, deadline = [], 0, time.monotonic() + 12
            while True:
                if time.monotonic() >= deadline:
                    raise ValueError("OAuth 响应超过期限。")
                chunk = response.read1(8192)
                if not chunk:
                    break
                size += len(chunk)
                if size > 131072:
                    raise ValueError("OAuth 响应超过上限。")
                chunks.append(chunk)
            raw = b"".join(chunks)
            if response.status != 200:
                raise ValueError("OAuth 响应不完整或超过上限。")
        result = json.loads(raw)
        if not isinstance(result, dict):
            raise ValueError()
        return result
    except urllib.error.HTTPError as error:
        status = error.code
        error.close()
        raise ValueError("登录服务拒绝请求（HTTP " + str(status) + "）。请检查组织许可、账户或重新登录。") from None
    except (OSError, ValueError):
        raise ValueError("OAuth 响应未确认，请重新登录；未自动重试。") from None


def verify(token, audience, keys):
    try:
        import jwt
    except ImportError:
        raise ValueError("ChatGPT 登录需要可选依赖 PyJWT[crypto]；尚未执行令牌交换。") from None
    try:
        if not isinstance(token, str) or not 1 <= len(token) <= 32768:
            raise ValueError()
        header = jwt.get_unverified_header(token)
        if header.get("alg") != "RS256" or not header.get("kid") or header.get("crit"):
            raise ValueError()
        key = next(k for k in keys if k.get("kid") == header["kid"] and k.get("kty") == "RSA"
                   and k.get("use") in {None, "sig"} and k.get("alg") in {None, "RS256"}
                   and ("key_ops" not in k or "verify" in k["key_ops"]))
        signing_key = jwt.PyJWK.from_dict(key).key
        if signing_key.key_size < 2048:
            raise ValueError()
        return jwt.decode(token, signing_key, algorithms=["RS256"], audience=audience, issuer=ISSUER,
                          options={"require": ["iss", "aud", "sub", "exp", "iat"]}, leeway=30)
    except Exception:
        raise ValueError("令牌签名、来源、账户或有效期校验失败。") from None
