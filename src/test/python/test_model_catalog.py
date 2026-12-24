import unittest
from unittest.mock import Mock, patch
from html.parser import HTMLParser
from pathlib import Path

from platform_adapters.model_catalog import read_catalog, api_catalog, probe


class ModelCatalogTest(unittest.TestCase):
    def test_missing_codex_has_one_error_on_windows_and_linux(self):
        for error in (ValueError("CODEX_EXECUTABLE_UNAVAILABLE"), RuntimeError("CODEX_NATIVE_EXE_REQUIRED")):
            with patch("platform_adapters.model_catalog.preflight", side_effect=error):
                with self.assertRaisesRegex(RuntimeError, "MODEL_DIRECTORY_CODEX_UNAVAILABLE"):
                    probe("missing", "")

    def test_only_model_list_rpc_is_used_for_pagination(self):
        session = Mock()
        session.rpc.side_effect = [
            {"data": [{"model": "model-b", "displayName": "B", "private": "do-not-copy"}], "nextCursor": "next"},
            {"data": [{"model": "model-a", "hidden": True}, {"model": "model-c", "supportedReasoningEfforts": [{"reasoningEffort": "high"}]}], "nextCursor": None},
        ]
        result = read_catalog(session)
        self.assertEqual([row["model"] for row in result["data"]], ["model-b", "model-c"])
        self.assertNotIn("private", result["data"][0])
        self.assertTrue(all(call.args[0] == "model/list" for call in session.rpc.call_args_list))
        self.assertEqual(session.rpc.call_args_list[1].args[1]["cursor"], "next")

    def test_cursor_cycle_is_rejected_without_an_unbounded_probe(self):
        session = Mock()
        session.rpc.return_value = {"data": [], "nextCursor": "same"}
        with self.assertRaisesRegex(RuntimeError, "CURSOR_INVALID"):
            read_catalog(session)
        self.assertEqual(session.rpc.call_count, 2)

    def test_api_catalog_rejects_insecure_remote_provider(self):
        with self.assertRaisesRegex(RuntimeError, "MODEL_DIRECTORY_ENDPOINT_INVALID"):
            api_catalog("sample", "http://api.example.com")

    def test_manager_runtime_choices_are_available_before_catalog_initialization(self):
        class Options(HTMLParser):
            def __init__(self):
                super().__init__()
                self.active = False
                self.values = set()

            def handle_starttag(self, tag, attrs):
                attrs = dict(attrs)
                if tag == "select":
                    self.active = attrs.get("name") == "runtime"
                elif tag == "option" and self.active:
                    self.values.add(attrs.get("value"))

            def handle_endtag(self, tag):
                if tag == "select":
                    self.active = False

        parser = Options()
        template = Path(__file__).resolve().parents[3] / "src/main/resources/templates/ui/model-settings.html"
        parser.feed(template.read_text(encoding="utf-8"))
        self.assertTrue({"codex-app-server", "openai-agents"}.issubset(parser.values))


if __name__ == "__main__":
    unittest.main()
