from pathlib import Path
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "personal-secretary"))

from secretary.work.conversations import Conversations
from secretary.platform.client import PlatformError
from secretary.storage.sqlite import SQLiteStore
from secretary.platform.wish_watch import WishWatch


class SecretaryProjectTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.store = SQLiteStore(Path(directory.name), "owner", "agent")
        self.addCleanup(self.store.close)
        self.conversations = Conversations(SimpleNamespace(store=self.store,
            daily=SimpleNamespace(lock=threading.Lock(), busy=set())))

    def work(self, identity):
        return self.store.put("work", identity, {"title": identity, "state": "OPEN"}, 0)

    def test_project_memory_is_pinned_and_restore_keeps_groups_separate(self):
        source, peer, outside = (self.work(name) for name in ("source", "peer", "outside"))
        source = self.conversations.set_project(source["id"], source["revision"], "Project X")
        peer = self.conversations.set_project(peer["id"], peer["revision"], "Project X")
        memory = self.store.put("memory", "coding", {"text": "payment voucher", "sourceWorkId": source["id"]}, 0)
        restricted = self.conversations.change_memory(memory["id"], memory["revision"], "scope-project",
            project_key=source["memoryProjectKey"])
        self.assertTrue(self.conversations.context(peer, "voucher")["relevantMemories"])
        self.assertFalse(self.conversations.context(outside, "voucher")["relevantMemories"])
        moved = self.conversations.set_project(source["id"], source["revision"], "Project Y")
        with self.assertRaises(ValueError):
            self.conversations.change_memory(restricted["id"], restricted["revision"], "scope-project",
                project_key=source["memoryProjectKey"])
        self.assertFalse(self.conversations.context(moved, "voucher")["relevantMemories"])
        self.store.restore_backup(self.store.backup())
        restored = next(row for row in self.store.list("work") if row.get("originalId") == "peer")
        self.assertNotEqual(peer["memoryProjectKey"], restored["memoryProjectKey"])
        self.assertEqual([row["id"] for row in self.conversations.context(peer, "voucher")["relevantMemories"]], ["coding"])
        self.assertTrue(self.conversations.context(restored, "voucher")["relevantMemories"])

    def test_watch_deduplicates_and_never_invents_delivery_when_offline(self):
        self.work("origin")
        self.store.put("decision", "goal:wish", {"kind": "SELECTED_GOAL", "state": "RECORDED",
            "requestId": "wish", "workId": "origin"}, 0)
        state = {"assignment": {}, "progress": {}}
        def follow(_request, action):
            if not state:
                raise PlatformError("offline")
            return state[action]
        watch = WishWatch(SimpleNamespace(enabled=lambda: True, follow=follow), self.store, threading.Event())
        def poll():
            watch.checked.clear()
            watch.poll()
            return self.store.get("decision", "wish-notice:wish")
        self.assertFalse(poll()["unread"])
        state["assignment"] = {"execution": {"executionId": "task", "state": "RUNNING",
            "commandApprovalPending": True, "commandApprovalId": "approval-1"}}
        first = poll()
        self.assertTrue(first["unread"])
        state["assignment"]["execution"]["commandApprovalId"] = "approval-2"
        self.assertEqual(poll()["target"], "approval-2")
        state["assignment"] = {"execution": {"executionId": "task", "state": "COMPLETED"}}
        delivered = poll()
        self.assertEqual(delivered["event"], "DELIVERED")
        self.assertTrue(delivered["unread"])
        self.assertEqual(delivered, poll())
        with self.assertRaises(ValueError):
            watch.mark_read("wish", 1)
        self.assertFalse(watch.mark_read("wish", delivered["revision"])["unread"])
        state.clear()
        self.assertEqual(poll()["event"], "DELIVERED")
