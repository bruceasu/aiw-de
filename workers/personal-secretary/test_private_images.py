"""Offline regression for the private command's stdin and image ownership."""
import base64
import hashlib
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock

from runtime import Runtime
from store import SQLiteStore


class PrivateImageTest(unittest.TestCase):
    def test_image_only_chat_reaches_command_and_stays_in_private_store(self):
        raw = b"\xff\xd8\xff\x00"
        image = {"id":"ref", "mime":"image/jpeg", "sha256":hashlib.sha256(raw).hexdigest(),
                 "base64":base64.b64encode(raw).decode()}
        command = [sys.executable, "-I", "-c",
                   "import base64,hashlib,json,sys; data=json.load(sys.stdin.buffer); "
                   "assert data['format']=='aiw.private-model.images.v1'; "
                   "print(hashlib.sha256(base64.b64decode(data['images'][0]['base64'])).hexdigest())"]
        with tempfile.TemporaryDirectory() as temp:
            store = SQLiteStore(Path(temp), "private-owner", "private-secretary")
            try:
                platform = Mock()
                runtime = Runtime(store, platform, command)
                work = runtime.create_work("Private review", "")
                message = runtime.chat(work["id"], "", [image])
                self.assertEqual(message["reply"], image["sha256"])
                self.assertEqual(store.private_images("message", message["id"]), [image])
                self.assertNotIn("base64", str(store.list("message")))
                self.assertEqual(platform.mock_calls, [])
                with self.assertRaises(ValueError):
                    runtime.chat(work["id"], "Check", [{**image, "mime":"image/png"}])
            finally:
                store.close()
