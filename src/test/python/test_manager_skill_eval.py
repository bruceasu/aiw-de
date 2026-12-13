"""Manager comparison wire contract. No model process, SDK, provider key or network."""
import io
import json
import sys
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from platform_adapters import manager_model


class ManagerSkillEvaluationTest(unittest.TestCase):
    def setUp(self):
        self.request = {
            "requestId": "test-only", "mode": "skill_eval", "language": "Chinese",
            "settings": {"provider": "codex-app-server", "model": "test"},
            "draft": {"skill": "Check receipts", "candidate": "other version",
                      "cases": [{"id": "c1", "requirements": "Cite evidence", "report": "First",
                                 "expected": "private verdict", "rationale": "private comment"},
                                {"id": "c2", "requirements": "Check amount", "report": "Second"}]},
        }
        self.a = {"id": "c1", "verdict": "PASS", "reason": "Receipt listed"}
        self.b = {"id": "c2", "verdict": "REPAIR_REQUIRED", "reason": "No amount"}

    def run_with(self, response):
        stdin = io.BytesIO(json.dumps(self.request).encode())
        stdout = io.BytesIO()
        with (patch.object(sys, "stdin", SimpleNamespace(buffer=stdin)),
              patch.object(sys, "stdout", SimpleNamespace(buffer=stdout)),
              patch.object(manager_model, "complete_text", return_value=response) as model):
            manager_model.main()
            model.assert_called_once()
            self.assertIsNone(model.call_args.kwargs["images"])
            return model.call_args.args[1], json.loads(stdout.getvalue())

    def test_only_blind_material_is_in_the_instruction(self):
        result = {"ratings": [self.b, self.a]}
        instruction, response = self.run_with("\x60\x60\x60json\n" + json.dumps(result) + "\n\x60\x60\x60")
        self.assertEqual(response, {"requestId": "test-only", **result})
        self.assertIn("Chinese", instruction)
        self.assertIn("Do not perform the tasks", instruction)
        self.assertIn("Check receipts", instruction)
        self.assertIn("Check amount", instruction)
        for hidden in ("private verdict", "private comment", "other version", "test-only"):
            self.assertNotIn(hidden, instruction)

    def test_incomplete_or_wrong_answers_fail_closed(self):
        for ratings in (None, [], [self.a], [self.a, self.a], [self.a, {**self.b, "id": "extra"}],
                        [self.a, {**self.b, "verdict": "FAILED"}], [self.a, {**self.b, "reason": "  "}],
                        [self.a, {**self.b, "reason": "x" * 513}], [self.a, {**self.b, "reason": "x\0"}],
                        [self.a, {**self.b, "tool": "unused"}], [self.a, None]):
            with self.subTest(ratings=ratings), self.assertRaisesRegex(ValueError, "MANAGER_MODEL_RESULT_INVALID"):
                self.run_with(json.dumps({"ratings": ratings}))

    def test_result_cannot_override_request_id(self):
        with self.assertRaisesRegex(ValueError, "MANAGER_MODEL_RESULT_INVALID"):
            self.run_with(json.dumps({"requestId": "different", "ratings": [self.a, self.b]}))
