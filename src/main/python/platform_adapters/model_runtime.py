"""One bounded, tool-free model request. No employee registration, lease or workspace."""
from __future__ import annotations

import tempfile
import time
from types import SimpleNamespace

from aiw_model.codex import run_turn
from aiw_model.images import input_message, validate


class ModelCall:
    """The parent process owns cancellation. Keep RPCs within its deadline."""
    def __init__(self, seconds, code):
        self.deadline = time.monotonic() + seconds
        self.code = code
        self.resource_uncertain = False
        self.evidence = self

    def remaining(self):
        return max(0.0, self.deadline - time.monotonic())

    def check(self):
        if not self.remaining():
            raise RuntimeError(self.code)

    def record(self, *_args, **_values):
        pass  # Do not persist model input, RPCs or account details.

    def add_cancel_callback(self, callback):
        pass

    def remove_cancel_callback(self, callback):
        pass


def _api_text(client, settings, instruction, images):
    effort = settings.get("effort")
    deepseek = settings["apiProvider"] == "deepseek"
    if deepseek and effort and effort not in {"default", "none", "low", "high", "max"}:
        raise ValueError("DEEPSEEK_REASONING_EFFORT_INVALID")
    params = {"model": settings["model"]}
    if settings["apiProtocol"] == "responses":
        if effort and effort != "default":
            params["reasoning"] = {"effort": effort}
        result = client.responses.create(**params, input=input_message(images, instruction), store=False)
        if result.status != "completed" or any(item.type not in {"reasoning", "message"} for item in result.output):
            raise RuntimeError("MANAGER_MODEL_RESPONSE_INVALID")
        return result.output_text
    if settings["apiProtocol"] != "chat-completions":
        raise ValueError("MANAGER_MODEL_CONNECTION_UNSUPPORTED")
    if effort and effort != "default":
        params["reasoning_effort"] = effort
        if deepseek:
            params["extra_body"] = {"thinking": {"type": "disabled" if effort == "none" else "enabled"}}
    content = instruction
    if images:
        content = [{"type": "text", "text": instruction},
                   *[{"type": "image_url", "image_url": {"url": image["url"]}} for image in validate(images)]]
    result = client.chat.completions.create(**params, messages=[{"role": "user", "content": content}])
    choice = result.choices[0]
    if choice.finish_reason != "stop" or choice.message.tool_calls or choice.message.function_call:
        raise RuntimeError("MANAGER_MODEL_RESPONSE_INVALID")
    return choice.message.content


def complete_text(settings, instruction, images=None):
    if len(instruction.encode("utf-8")) > 240000:
        raise RuntimeError("MODEL_INPUT_BUDGET_EXCEEDED")
    images = images or ()
    call = ModelCall(120, "MANAGER_MODEL_TIMEOUT")
    if settings["provider"] == "codex-app-server":
        with tempfile.TemporaryDirectory(prefix="aiw-model-") as workspace:
            request = SimpleNamespace(attempt=call, workspace=workspace, instruction=instruction,
                model=settings.get("model"), reasoning_effort=settings.get("effort", ""),
                model_images=images, executable=settings.get("executable") or None,
                credential_provider=None, approval_mode="never", model_only=True, service_tier=None)
            result = run_turn(request, lambda *_args: None)
    elif settings["provider"] == "openai-agents":
        from openai import OpenAI, DefaultHttpxClient
        with OpenAI(api_key=settings["key"], base_url=settings.get("endpoint"),
                    http_client=DefaultHttpxClient(follow_redirects=False), max_retries=0,
                    timeout=call.remaining()) as client:
            result = _api_text(client, settings, instruction, images)
    else:
        raise RuntimeError("AGENT_RUNTIME_UNSUPPORTED")
    call.check()
    if call.resource_uncertain:
        raise RuntimeError("PROCESS_TREE_UNCERTAIN")
    if not isinstance(result, str) or not result.strip() or len(result) > 32000:
        raise RuntimeError("AGENT_OUTPUT_INVALID")
    return result.strip()
