"""Host the Plane desktop on Windows using the WebView2 runtime."""

import ipaddress
import sys
from urllib.parse import urlsplit

import webview


def main(url, profile, fullscreen="true"):
    def origin(value):
        parts = urlsplit(value)
        host = parts.hostname
        if host and ":" in host:
            host = ipaddress.IPv6Address(host).compressed
        return parts.scheme, host, parts.port or (443 if parts.scheme == "https" else 80)

    target = origin(url)
    ready = False

    class Desktop:
        def close_desktop(self):
            if origin(window.get_current_url() or "") != target:
                return False
            window.destroy()
            return True

        def toggle_fullscreen(self):
            if origin(window.get_current_url() or "") != target:
                return False
            window.toggle_fullscreen()
            return True

    def allow_renderer(renderer):
        return renderer == "edgechromium"

    def loaded():
        nonlocal ready
        if not ready and origin(window.get_current_url() or "") == target:
            ready = True
            print("AIW_WEBVIEW2_READY", flush=True)

    webview.settings["ALLOW_FILE_URLS"] = False
    webview.settings["ALLOW_DOWNLOADS"] = True
    window = webview.create_window("AIW Control Plane", url, fullscreen=fullscreen == "true", text_select=True, js_api=Desktop())
    window.events.initialized += allow_renderer
    window.events.loaded += loaded
    webview.start(gui="edgechromium", private_mode=False, storage_path=profile)
    return 0 if ready else 1


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
