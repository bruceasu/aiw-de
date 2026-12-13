"""The secretary and the knowledge service use the same HTTPS routes."""
import json
import unittest
from unittest.mock import patch

from knowledge.client import KnowledgeClient, KnowledgeError


class SecretaryRoutesTest(unittest.TestCase):
    def setUp(self):
        self.client = KnowledgeClient("https://kb.example:8443/", "fixture-token")
        connection = patch("knowledge.client.http.client.HTTPSConnection")
        self.connection = connection.start().return_value
        self.addCleanup(connection.stop)
        self.reply = self.connection.getresponse.return_value
        self.reply.status = 200
        self.reply.read.return_value = json.dumps({"apiVersion": "1.0", "requestId": "fixture", "data": {}}).encode()

    def test_routes_and_query(self):
        for method, suffix in [("GET", "/capabilities"), ("POST", "/search"),
                               ("GET", "/documents/doc-1?revision=2&maxChars=12000"),
                               ("GET", "/note-creations/key-1")]:
            self.client.request(method, suffix)
            call = self.connection.request.call_args
            self.assertEqual(call.args, (method, "/api/secretary" + suffix))
            self.assertEqual(call.kwargs["headers"]["Authorization"], "Bearer fixture-token")

    def test_note_creation_keeps_key_and_never_replays_at_another_prefix(self):
        self.reply.status = 503
        with self.assertRaises(KnowledgeError):
            self.client.create_note("key-1", {"title": "Example"})
        self.connection.request.assert_called_once()
        call = self.connection.request.call_args
        self.assertEqual(call.args, ("POST", "/api/secretary/notes"))
        self.assertEqual(call.kwargs["headers"]["Idempotency-Key"], "key-1")

    def test_user_sets_only_an_https_origin(self):
        for url in ("http://kb.example", "https://kb.example/api/secretary", "https://user@kb.example"):
            with self.assertRaises(KnowledgeError):
                KnowledgeClient(url, "fixture-token")
