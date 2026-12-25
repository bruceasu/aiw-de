"""Wire-level regressions. Standard library only; no SDK, server, files or network."""
import unittest
import io
import json
import os
from pathlib import Path
import runpy
import sys
from types import SimpleNamespace
from unittest.mock import Mock, patch
from platform_adapters.model_runtime import _api_text, complete_text


class ManagerModelTest(unittest.TestCase):
    def test_task_acceptance_requires_delivery_evidence(self):
        from platform_adapters.manager_model import advice_prompt

        prompt = advice_prompt("task_acceptance", "Chinese", {
            "instruction": "Build and verify the Worker.",
            "workerReport": "Result: Unable to implement",
            "verifiedChecks": "[]",
        })
        self.assertIn("Result: Unable to implement", prompt)
        self.assertIn("CHANGES_REQUIRED", prompt)
        self.assertIn("INSUFFICIENT_EVIDENCE", prompt)
        self.assertIn("handoff reference alone do not prove acceptance", prompt)
        self.assertIn("smallest missing proof", prompt)
        self.assertIn("linked correction", prompt)

    def test_api_protocols_return_text_and_do_not_offer_tools(self):
        client = Mock()
        settings = {"apiProvider": "openai", "apiProtocol": "responses", "model": "test", "effort": "low"}
        client.responses.create.return_value = SimpleNamespace(status="completed", output_text="ok",
                                                               output=[SimpleNamespace(type="message")])
        self.assertEqual(_api_text(client, settings, "hello", []), "ok")
        args = client.responses.create.call_args.kwargs
        self.assertFalse(args["store"])
        self.assertEqual(args["reasoning"], {"effort": "low"})
        self.assertNotIn("tools", args)
        settings.update(apiProvider="deepseek", apiProtocol="chat-completions", effort="none")
        message = SimpleNamespace(content="chat", tool_calls=None, function_call=None)
        client.chat.completions.create.return_value = SimpleNamespace(
            choices=[SimpleNamespace(finish_reason="stop", message=message)])
        self.assertEqual(_api_text(client, settings, "hello", []), "chat")
        args = client.chat.completions.create.call_args.kwargs
        self.assertEqual(args["extra_body"]["thinking"]["type"], "disabled")
        self.assertNotIn("tools", args)
        message.tool_calls = [{"name": "unexpected"}]
        with self.assertRaisesRegex(RuntimeError, "MANAGER_MODEL_RESPONSE_INVALID"):
            _api_text(client, settings, "hello", [])

    def test_codex_does_not_need_a_worker_or_a_task(self):
        with patch("platform_adapters.model_runtime.run_turn", return_value=" answer ") as turn:
            result = complete_text({"provider": "codex-app-server", "model": "example"}, "Question")
        self.assertEqual(result, "answer")
        request = turn.call_args.args[0]
        self.assertTrue(request.model_only)
        self.assertEqual(request.approval_mode, "never")
        self.assertIsNone(request.credential_provider)
        self.assertFalse(Path(request.workspace).exists())

    def test_manager_preserves_the_configured_deepseek_protocol_for_skill_review(self):
        script = Path(__file__).resolve().parents[3] / "src/main/python/platform_adapters" / "manager_model.py"
        for protocol in ("responses", "chat-completions"):
            request = {"requestId": "local-test", "mode": "skill", "language": "Chinese",
                       "draft": {"body": "Document review"},
                       "settings": {"provider": "openai-agents", "apiProvider": "deepseek",
                                    "apiProtocol": protocol}}
            stdout = io.BytesIO()

            def complete(settings, instruction, images=None):
                self.assertEqual(settings["apiProtocol"], protocol)
                self.assertEqual(settings["endpoint"], "https://api.deepseek.com")
                self.assertEqual(settings["key"], "fixture-only")
                self.assertIn("Document review", instruction)
                return json.dumps({"kind": "TASK", "advice": "Document the next action", "content": None})

            with (self.subTest(protocol=protocol), patch.dict(os.environ, {"DEEPSEEK_API_KEY": "fixture-only"}, clear=True),
                  patch.dict(sys.modules, {"platform_adapters.model_runtime": SimpleNamespace(complete_text=complete)}),
                  patch.object(sys, "stdin", SimpleNamespace(buffer=io.BytesIO(json.dumps(request).encode()))),
                  patch.object(sys, "stdout", SimpleNamespace(buffer=stdout))):
                runpy.run_path(str(script), run_name="__main__")
                self.assertEqual(json.loads(stdout.getvalue())["kind"], "TASK")
