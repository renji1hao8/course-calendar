import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from calendar_service import Calendar, Server
from qq_export import FORMAT, InboxFile, read_events


class QQExportTest(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.source = base / "synthetic.jsonl"
        self.data = base / "calendar.json"
        self.groups = ["90001", "90002", "90003", "90004", "90005"]
        self.calendar = Calendar(self.data)
        self.addCleanup(lambda: self.calendar.close())

    def event(self, **changes):
        return dict({
            "task_id": "exercise-1", "revision": 1, "source_type": "qq_group",
            "group_id": "90001", "source_ref": "synthetic-message-1", "course": "合成课程",
            "title": "合成作业", "due_at": 1800000000, "received_at": 101,
            "status": "active",
        }, **changes)

    def install(self, *events, header=None):
        body = [header if header is not None else {"format": FORMAT}, *events]
        text = "".join(json.dumps(row, ensure_ascii=False) + "\n" for row in body)
        self.source.write_text(text, encoding="utf-8")
        return text

    def apply(self):
        return self.calendar.import_qq_events(read_events(self.source, self.groups, 100))

    def test_running_service_applies_export_on_its_only_writer(self):
        inbox = InboxFile(self.source, self.data, self.groups, 100)
        with Server(0, self.calendar, "synthetic-token-not-for-prod", inbox) as server:
            tick = lambda: (setattr(server, "next_qq_check", 0), server.service_actions())
            self.install(self.event(), self.event(group_id="90006"))
            tick()
            self.assertEqual(self.calendar.sync()["cursor"], 1)
            task = self.calendar.sync()["events"][0]
            self.install(self.event(), self.event())
            tick()
            self.assertEqual(self.calendar.sync()["cursor"], 1)
            self.install(self.event(revision=2, title="cancel", status="cancelled"),
                         self.event(revision=2, task_id="incomplete", title=None))
            tick()
            self.assertEqual(self.calendar.sync()["events"], [task])
            self.install(self.event(revision=2, due_at=1800003600))
            tick()
            revised = self.calendar.sync(1)["changes"][0]["event"]
            self.assertEqual(revised["id"], task["id"])
            self.assertNotEqual(revised["due"], task["due"])
            self.install(self.event(revision=3, status="cancelled"))
            tick()
            self.install(self.event(revision=2, due_at=1800003600))
            tick()
            self.assertEqual(self.calendar.sync()["cursor"], 3)
            self.assertEqual(self.calendar.sync()["events"][0]["state"], "cancelled")

    def test_scope_cutoff_and_provenance(self):
        text = self.install(
            {"source_type": "qq_private", "group_id": "90001"},
            {"source_type": "qq_group", "group_id": "99999", "course": "合成课程"},
            self.event(received_at=100), self.event(),
            *(self.event(group_id=group) for group in self.groups[1:]),
        )
        self.assertEqual(self.apply(), 5)
        events = self.calendar.sync()["events"]
        self.assertEqual({e["source"]["ref"] for e in events},
                         {f"{group}:synthetic-message-1" for group in self.groups})
        self.assertTrue(all(e["source"]["type"] == "qq_group" and not e["ring"] for e in events))
        self.assertEqual(len({e["id"] for e in events}), 5)
        self.assertEqual(self.source.read_text(encoding="utf-8"), text)

    def test_duplicate_change_cancel_restart_and_no_delete_on_omission(self):
        self.install(self.event(), self.event())
        self.assertEqual(self.apply(), 1)
        original = self.calendar.sync()["events"][0]
        self.assertEqual(self.apply(), 0)
        self.install(self.event(revision=2, due_at=1800003600, source_ref="synthetic-change"))
        self.assertEqual(self.apply(), 1)
        revised = self.calendar.sync(1)["changes"][0]["event"]
        self.assertEqual(revised["id"], original["id"])
        self.assertEqual(revised["revision"], 2)
        self.assertNotEqual(revised["due"], original["due"])
        self.assertEqual(revised["source"]["ref"], "90001:synthetic-change")
        self.calendar.close()
        self.calendar = Calendar(self.data)
        self.install()
        self.assertEqual(self.apply(), 0)
        self.assertEqual(self.calendar.sync()["events"], [revised])
        self.install(self.event(revision=3, status="cancelled"), self.event(revision=1))
        self.assertEqual(self.apply(), 1)
        cancelled = self.calendar.sync(2)["changes"][0]["event"]
        self.assertEqual((cancelled["id"], cancelled["revision"], cancelled["state"]),
                         (original["id"], 3, "cancelled"))
        self.assertEqual(self.apply(), 0)

    def test_reject_unproven_summary_and_missing_provenance(self):
        self.install(self.event(), header={"format": "course-dot-snapshot-v1"})
        with self.assertRaises(ValueError):
            self.apply()
        no_source = self.event()
        del no_source["source_ref"]
        self.install(self.event(), no_source)
        with self.assertRaises(ValueError):
            self.apply()
        self.assertEqual(self.calendar.sync()["cursor"], 0)

    def test_atomic_conflict_and_allowlist_validation(self):
        self.install(self.event(), self.event(title="同版本冲突"))
        with self.assertRaises(ValueError):
            self.apply()
        self.assertEqual(self.calendar.sync()["cursor"], 0)
        self.install(self.event())
        for groups in (self.groups[:4], [self.groups[0]] * 5, ["课程"] + self.groups[:4]):
            with self.subTest(groups=groups), self.assertRaises(ValueError):
                list(read_events(self.source, groups, 100))
