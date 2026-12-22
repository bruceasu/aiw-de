"""Entry points for the private control-plane zip application."""
import runpy
import sys

module = sys.argv.pop(1)
if module not in {"manager_model", "model_catalog", "model_auth_protocol", "desktop_launcher"}:
    raise SystemExit("Unknown model operation")
runpy.run_module("platform_adapters." + module, run_name="__main__")
