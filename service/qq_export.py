"""Read authorized, provenance-bearing course task exports. Never connects to QQ."""
import argparse
import json
import os
import stat
from datetime import datetime, timezone
from pathlib import Path

from calendar_service import Calendar, Problem

FORMAT = "course-calendar-qq-events-v1"
STATES = {"active": "open", "done": "done", "cancelled": "cancelled"}


MAX_EXPORT_BYTES = 4 * 1024 * 1024


def validate_scope(allowed_groups, after):
    groups = set(allowed_groups)
    if (len(allowed_groups) != 5 or len(groups) != 5
            or any(not isinstance(g, str) or not g.isascii() or not g.isdecimal()
                   or len(g) > 32 for g in groups)):
        raise ValueError("Exactly five distinct QQ group IDs are required")
    if type(after) is not int or after < 0:
        raise ValueError("A nonnegative Unix-second cutoff is required")
    return groups


def read_events(path, allowed_groups, after):
    groups = validate_scope(allowed_groups, after)
    with Path(path).open("rb") as raw:
        info = os.fstat(raw.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size > MAX_EXPORT_BYTES:
            raise ValueError("QQ export is not a bounded regular file")
        data = raw.read(MAX_EXPORT_BYTES + 1)
    if len(data) > MAX_EXPORT_BYTES:
        raise ValueError("QQ export exceeded size limit")
    from io import StringIO
    with StringIO(data.decode("utf-8-sig")) as source:
        if json.loads(source.readline()) != {"format": FORMAT}:
            raise ValueError("Expected an authorized task export with group provenance")
        for number, line in enumerate(source, 2):
            if not line.strip():
                continue
            try:
                row = json.loads(line)
                if not isinstance(row, dict):
                    raise ValueError("Expected event object")
                group = row.get("group_id")
                if (row.get("source_type") != "qq_group" or not isinstance(group, str)
                        or group not in groups):
                    continue
                received = row.get("confirmed_at", row.get("received_at"))
                if type(received) is not int or received < 0:
                    raise ValueError("Invalid confirmation or receipt time")
                if received <= after:
                    continue
                task, revision, ref = row.get("task_id"), row.get("revision"), row.get("source_ref")
                if (not isinstance(task, str) or not task.strip() or len(task) > 200
                        or type(revision) is not int or not 0 < revision <= 2**63 - 1
                        or not isinstance(ref, str) or not ref.strip() or len(ref) > 250
                        or type(row.get("due_at")) is not int):
                    raise ValueError("Missing or invalid task identity, revision, source_ref or due_at")
                due = datetime.fromtimestamp(row["due_at"], timezone.utc).isoformat()
                yield (group, task, revision, Calendar.validate({
                    "title": row.get("title"), "due": due, "ring": False,
                    "state": STATES[row.get("status")],
                    "source": {"type": "qq_group", "ref": f"{group}:{ref}"},
                }))
            except (KeyError, TypeError, OverflowError, OSError, ValueError, Problem) as exc:
                raise ValueError(f"Invalid export record at line {number}") from exc


class InboxFile:
    """Read snapshots from one explicitly configured local file. The service owns writes."""

    def __init__(self, export, data, allowed_groups, after):
        validate_scope(allowed_groups, after)
        self.path = Path(export).absolute()
        self.data = Path(data).resolve()
        self.groups = tuple(allowed_groups)
        self.after = after
        self.last_applied = None

    def poll(self, calendar):
        try:
            info = self.path.stat(follow_symlinks=False)
        except FileNotFoundError:
            return 0
        if not stat.S_ISREG(info.st_mode) or info.st_size > MAX_EXPORT_BYTES:
            raise ValueError("Invalid QQ export file")
        targets = (self.data, self.data.with_name(self.data.name + ".lock"))
        if self.path.resolve() in targets or any(
                target.exists() and target.samefile(self.path) for target in targets):
            raise ValueError("QQ export and calendar storage must be separate")
        observed = (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns)
        if observed == self.last_applied:
            return 0
        rows = list(read_events(self.path, self.groups, self.after))
        current = self.path.stat(follow_symlinks=False)
        if not stat.S_ISREG(current.st_mode) or observed != (
                current.st_dev, current.st_ino, current.st_size, current.st_mtime_ns):
            return 0  # A concurrently atomically replaced export will be retried.
        affected = calendar.import_qq_events(rows)
        self.last_applied = observed
        return affected


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    parser.add_argument("--data", type=Path, required=True)
    parser.add_argument("--group", action="append", required=True)
    parser.add_argument("--after", type=int, required=True)
    args = parser.parse_args()
    try:
        data = args.data.resolve()
        export = args.export.resolve()
        writer_lock = data.with_name(data.name + ".lock").resolve()
        if export in (data, writer_lock) or any(
                target.exists() and target.samefile(export) for target in (data, writer_lock)):
            raise ValueError("Export and calendar storage must be separate files")
        events = list(read_events(export, args.group, args.after))
        if not events:
            print("Applied 0 event revisions")
            return
        calendar = Calendar(data)
        try:
            count = calendar.import_qq_events(events)
        finally:
            calendar.close()
        print(f"Applied {count} event revisions")
    except (OSError, ValueError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
