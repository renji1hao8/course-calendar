import os
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path
from calendar_service import Calendar, Problem, LIMIT


def sample():
    return {"title": "合成测试作业", "due": "2030-05-01T10:00:00+08:00",
            "ring": False, "state": "open", "source": {"type": "fixture", "ref": "test-1"}}


class CalendarTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "calendar.json"
        self.c = Calendar(self.path)

    def tearDown(self):
        self.c.close()
        self.tmp.cleanup()

    def create(self, key="create"):
        return self.c.mutate("POST", None, sample(), key)

    def test_atomic_publish_retries_transient_windows_sharing(self):
        transient = PermissionError("synthetic sharing violation")
        transient.winerror = 32
        original_replace = os.replace
        calls = 0

        def replace(source, target):
            nonlocal calls
            calls += 1
            if calls == 1:
                raise transient
            return original_replace(source, target)

        with patch("calendar_service.os.replace", side_effect=replace):
            self.create()
        self.assertEqual(calls, 2)
        self.assertEqual(self.c.sync()["cursor"], 1)
        self.assertFalse(list(self.path.parent.glob("calendar.json.*.tmp")))

    def test_atomic_publish_keeps_prior_file_when_retries_exhausted(self):
        stale = PermissionError("synthetic access denied")
        stale.winerror = 5
        contents = self.path.read_bytes()
        with patch("calendar_service.os.replace", side_effect=stale) as replace:
            with self.assertRaises(PermissionError):
                self.create()
        self.assertEqual(replace.call_count, 5)
        self.assertEqual(self.path.read_bytes(), contents)
        self.assertEqual(self.c.sync()["cursor"], 0)
        self.assertFalse(list(self.path.parent.glob("calendar.json.*.tmp")))

    def test_idempotency_and_conflict(self):
        first = self.create()
        self.assertEqual(first, self.create())
        changed = sample()
        changed["title"] = "修改"
        with self.assertRaises(Problem) as e:
            self.c.mutate("POST", None, changed, "create")
        self.assertEqual(e.exception.status, 409)
        self.assertEqual(self.c.sync()["cursor"], 1)

    def test_revision_delete_and_delta(self):
        event = self.create()["event"]
        update = dict(sample(), revision=1, title="修改")
        revised = self.c.mutate("PUT", event["id"], update, "update")["event"]
        self.assertEqual(revised["revision"], 2)
        with self.assertRaises(Problem):
            self.c.mutate("PUT", event["id"], update, "stale")
        self.c.mutate("DELETE", event["id"], {"revision": 2}, "delete")
        changes = self.c.sync(1)["changes"]
        self.assertEqual([x["kind"] for x in changes], ["upsert", "delete"])
        self.assertEqual(changes[-1]["tombstone"]["revision"], 3)
        self.assertEqual(self.c.sync()["events"], [])

    def test_ack_and_stale(self):
        event = self.create()["event"]
        ack = {"device_id": "fixture-device", "event_id": event["id"], "revision": 1,
               "status": "persisted"}
        for status in ("persisted", "scheduled", "degraded"):
            self.assertEqual(self.c.ack(dict(ack, status=status))["status"], status)
        self.c.mutate("PUT", event["id"], dict(sample(), revision=1), "edit")
        with self.assertRaises(Problem):
            self.c.ack(ack)
        self.assertEqual(self.c.data["acks"], {})

    def test_compaction_snapshot(self):
        for n in range(LIMIT + 2):
            self.create(str(n))
        self.c.compact()
        self.assertEqual(len(self.c.data["history"]), LIMIT)
        self.assertEqual(self.c.sync(0)["mode"], "snapshot")
        self.assertEqual(self.c.sync(2)["mode"], "delta")
        self.assertEqual(self.c.sync(LIMIT + 2)["changes"], [])

    def test_restart_and_writer_lock(self):
        first = self.create()
        with self.assertRaises(OSError):
            Calendar(self.path)
        self.c.close()
        self.c = Calendar(self.path)
        self.assertEqual(self.create(), first)
        self.assertEqual(self.c.sync()["cursor"], 1)

    def test_invalid_input(self):
        for field, value in (("due", "2030-05-01"), ("ring", 1), ("source", {}), ("title", "")):
            with self.assertRaises(Problem):
                self.c.mutate("POST", None, dict(sample(), **{field: value}), field)
        self.assertEqual(self.c.sync()["cursor"], 0)

    def test_failed_replace_does_not_publish(self):
        with patch("calendar_service.os.replace", side_effect=OSError("fixture failure")):
            with self.assertRaises(OSError):
                self.create()
        self.assertEqual(self.c.sync()["cursor"], 0)
        self.assertEqual(self.create()["cursor"], 1)

    def test_instance_identity_survives_restart(self):
        instance = self.c.sync()["instance_id"]
        self.c.close()
        self.c = Calendar(self.path)
        self.assertEqual(self.c.sync()["instance_id"], instance)


if __name__ == "__main__":
    unittest.main()
