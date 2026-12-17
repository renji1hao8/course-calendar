"""Single-writer loopback calendar service. Python 3.11+."""
import argparse
import base64
import copy
import hashlib
import hmac
import json
import os
from pathlib import Path
import tempfile
import threading
import time
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from uuid import uuid4

LIMIT = 256
INTERVAL = 60


class Problem(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


class WriterLock:
    """Hold an OS lock for the lifetime of the writer."""
    def __init__(self, path):
        self.file = open(path, "a+b")
        try:
            self.file.seek(0)
            if os.name == "nt":
                import msvcrt
                if not self.file.read(1):
                    self.file.write(b"0")
                    self.file.flush()
                self.file.seek(0)
                msvcrt.locking(self.file.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(self.file.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BaseException:
            self.file.close()
            raise

    def close(self):
        self.file.close()


class Calendar:
    def __init__(self, path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        self.writer = WriterLock(str(self.path) + ".lock")
        try:
            self.data = json.loads(self.path.read_text(encoding="utf-8")) if self.path.exists() else {
                "format": 1, "cursor": 0, "floor": 0, "events": {}, "history": [],
                "keys": {}, "acks": {}
            }
            if self.data.get("format") != 1:
                raise ValueError("Unsupported data format")
            if "instance_id" not in self.data:
                d = copy.deepcopy(self.data)
                d["instance_id"] = str(uuid4())
                self.commit(d)
        except BaseException:
            self.writer.close()
            raise

    def close(self):
        self.writer.close()

    def commit(self, data):
        fd, name = tempfile.mkstemp(prefix=self.path.name + ".", suffix=".tmp", dir=self.path.parent)
        try:
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as f:
                json.dump(data, f, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
                f.flush()
                os.fsync(f.fileno())
            # Temporary Windows sharing/access errors can occur even with one writer.
            # Retry only the atomic promotion and leave the previous data committed on failure.
            for delay in (0.02, 0.05, 0.10, 0.20, None):
                try:
                    os.replace(name, self.path)
                    break
                except PermissionError as exc:
                    if delay is None or getattr(exc, "winerror", None) not in (5, 32, 33):
                        raise
                    time.sleep(delay)
            self.data = data
        finally:
            if os.path.exists(name):
                os.unlink(name)

    def compact(self):
        with self.lock:
            if len(self.data["history"]) <= LIMIT:
                return
            d = copy.deepcopy(self.data)
            removed = d["history"][:-LIMIT]
            d["floor"] = removed[-1]["cursor"]
            d["history"] = d["history"][-LIMIT:]
            self.commit(d)

    def sync(self, cursor=None):
        with self.lock:
            d = self.data
            if cursor is None or cursor < d["floor"] or cursor > d["cursor"]:
                return copy.deepcopy({"mode": "snapshot", "instance_id": d["instance_id"], "cursor": d["cursor"],
                                      "events": list(d["events"].values())})
            return copy.deepcopy({"mode": "delta", "instance_id": d["instance_id"], "cursor": d["cursor"],
                                  "changes": [x for x in d["history"] if x["cursor"] > cursor]})

    @staticmethod
    def validate(body):
        if not isinstance(body, dict):
            raise Problem(400, "Expected object")
        title, due = body.get("title"), body.get("due")
        if not isinstance(title, str) or not title.strip() or len(title) > 200:
            raise Problem(400, "Invalid title")
        try:
            dt = datetime.fromisoformat(due.replace("Z", "+00:00"))
            if dt.utcoffset() is None:
                raise ValueError()
        except (AttributeError, TypeError, ValueError):
            raise Problem(400, "due must be ISO 8601 with timezone") from None
        if type(body.get("ring")) is not bool or body.get("state") not in ("open", "done", "cancelled"):
            raise Problem(400, "Invalid ring or state")
        source = body.get("source")
        if (not isinstance(source, dict) or set(source) != {"type", "ref"}
                or not all(isinstance(source.get(k), str) and 0 < len(source[k]) <= 300
                           for k in ("type", "ref"))):
            raise Problem(400, "source requires type and ref")
        return {"title": title.strip(), "due": dt.astimezone(timezone.utc).isoformat(),
                "ring": body["ring"], "state": body["state"], "source": dict(source)}

    def mutate(self, method, event_id, body, key):
        if not isinstance(key, str) or not 1 <= len(key) <= 200:
            raise Problem(400, "Idempotency-Key required (max 200)")
        fingerprint = hashlib.sha256(json.dumps([method, event_id, body], sort_keys=True,
                                                  ensure_ascii=False).encode()).hexdigest()
        with self.lock:
            old = self.data["keys"].get(key)
            if old:
                if old["fingerprint"] != fingerprint:
                    raise Problem(409, "Idempotency key reused with different request")
                return copy.deepcopy(old["response"])
            d = copy.deepcopy(self.data)
            if method == "POST":
                fields = self.validate(body)
                event_id = str(uuid4())
                event = dict(fields, id=event_id, revision=1)
                d["events"][event_id] = event
                change = {"kind": "upsert", "event": event}
            else:
                event = d["events"].get(event_id)
                if not event:
                    raise Problem(404, "Event not found")
                if not isinstance(body, dict) or type(body.get("revision")) is not int:
                    raise Problem(400, "revision required")
                if body["revision"] != event["revision"]:
                    raise Problem(409, "Revision conflict")
                revision = event["revision"] + 1
                if method == "DELETE":
                    del d["events"][event_id]
                    event = {"id": event_id, "revision": revision}
                    change = {"kind": "delete", "tombstone": event}
                else:
                    event = dict(self.validate(body), id=event_id, revision=revision)
                    d["events"][event_id] = event
                    change = {"kind": "upsert", "event": event}
                d["acks"] = {k: v for k, v in d["acks"].items() if v["event_id"] != event_id}
            self.record_change(d, change)
            response = {"event": event, "cursor": d["cursor"]}
            d["keys"][key] = {"fingerprint": fingerprint, "response": response}
            self.commit(d)
            return copy.deepcopy(response)

    @staticmethod
    def record_change(data, change):
        data["cursor"] += 1
        change["cursor"] = data["cursor"]
        data["history"].append(change)
        if len(data["history"]) > 2 * LIMIT:
            data["floor"] = data["history"][-LIMIT - 1]["cursor"]
            data["history"] = data["history"][-LIMIT:]

    def import_qq_events(self, records):
        """Apply validated source revisions in one commit, independent of service revisions."""
        with self.lock:
            data = copy.deepcopy(self.data)
            imports = data.setdefault("qq_imports", {})
            changed = 0
            for group, task, revision, fields in records:
                key = json.dumps([group, task], ensure_ascii=False)
                previous = imports.get(key)
                if previous and revision <= previous["revision"]:
                    if revision == previous["revision"] and fields != previous["fields"]:
                        raise ValueError("QQ task content changed without a source revision")
                    continue
                event_id = previous["event_id"] if previous else str(uuid4())
                current = data["events"].get(event_id)
                # A service-side deletion is final for that ID. A later source
                # revision can reintroduce the task under a new service ID.
                if previous and current is None:
                    event_id = str(uuid4())
                event = dict(fields, id=event_id, revision=current["revision"] + 1 if current else 1)
                data["events"][event_id] = event
                imports[key] = {"event_id": event_id, "revision": revision, "fields": fields}
                data["acks"] = {k: v for k, v in data["acks"].items() if v["event_id"] != event_id}
                self.record_change(data, {"kind": "upsert", "event": event})
                changed += 1
            if changed:
                self.commit(data)
            return changed

    def ack(self, body, instance_header=None):
        if not isinstance(body, dict):
            raise Problem(400, "Expected object")
        device, event_id = body.get("device_id"), body.get("event_id")
        status, rev = body.get("status"), body.get("revision")
        if (not isinstance(device, str) or not 0 < len(device) <= 200
                or not isinstance(event_id, str) or type(rev) is not int
                or status not in ("persisted", "scheduled", "degraded")):
            raise Problem(400, "Invalid acknowledgement")
        detail = body.get("detail", "")
        if not isinstance(detail, str) or len(detail) > 500:
            raise Problem(400, "Invalid detail")
        with self.lock:
            if instance_header is not None:
                expected = base64.urlsafe_b64encode(self.data["instance_id"].encode()).decode().rstrip("=")
                if not instance_header.isascii() or not hmac.compare_digest(instance_header, expected):
                    raise Problem(409, "Service instance changed")
            event = self.data["events"].get(event_id)
            if not event or event["revision"] != rev:
                raise Problem(409, "Unknown or stale revision")
            d = copy.deepcopy(self.data)
            # JSON tuple encoding avoids delimiter collisions in device IDs.
            k = json.dumps([device, event_id], ensure_ascii=False)
            ack = {"device_id": device, "event_id": event_id, "revision": rev,
                   "status": status, "detail": detail}
            d["acks"][k] = ack
            self.commit(d)
            return ack


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, port, calendar, token, qq_inbox=None, device_token=None):
        if device_token is not None and (len(device_token) < 24 or device_token == token):
            raise ValueError("Device credential must be distinct, at least 24 characters")
        self.device_token = device_token
        self.qq_inbox = qq_inbox
        self.next_qq_check = 0
        self.qq_healthy = True
        self.calendar = calendar
        self.token = token
        self.last_compact = time.monotonic()
        super().__init__(("127.0.0.1", port), Handler)

    def service_actions(self):
        now = time.monotonic()
        if self.qq_inbox is not None and now >= self.next_qq_check:
            self.next_qq_check = now + 5
            try:
                changed = self.qq_inbox.poll(self.calendar)
                if changed:
                    print(f"Imported {changed} QQ task revisions", flush=True)
                self.qq_healthy = True
            except (ValueError, OSError, UnicodeError):
                if self.qq_healthy:
                    print("QQ task export unreadable or invalid; keeping calendar unchanged", flush=True)
                self.qq_healthy = False
        if now - self.last_compact >= INTERVAL:
            self.last_compact = time.monotonic()
            try:
                self.calendar.compact()
            except OSError as exc:
                print(f"Compaction failed: {exc}", flush=True)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def reply(self, status, body, instance_header=None):
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        if instance_header is not None:
            self.send_header("X-Calendar-Instance", instance_header)
        self.end_headers()
        self.wfile.write(raw)

    def dispatch(self):
        auth = self.headers.get("Authorization", "").encode()
        admin = hmac.compare_digest(auth, ("Bearer " + self.server.token).encode())
        device = self.server.device_token is not None and hmac.compare_digest(
            auth, ("Bearer " + self.server.device_token).encode())
        if self.headers.get("Origin") or not (admin or device):
            raise Problem(401, "Unauthorized")
        url = urlsplit(self.path)
        parts = url.path.strip("/").split("/")
        if not admin and (self.command, tuple(parts)) not in {
                ("GET", ("v1", "sync")), ("POST", ("v1", "acks"))}:
            raise Problem(403, "Device credential cannot use this endpoint")
        c = self.server.calendar
        if self.command == "GET" and parts == ["v1", "sync"]:
            q = parse_qs(url.query)
            try:
                cursor = int(q["cursor"][0]) if "cursor" in q else None
                if cursor is not None and cursor < 0:
                    raise ValueError()
            except (ValueError, IndexError):
                raise Problem(400, "Invalid cursor") from None
            return c.sync(cursor)
        if self.command == "GET" and parts == ["v1", "acks"]:
            with c.lock:
                return {"acks": copy.deepcopy(list(c.data["acks"].values()))}
        if self.command not in ("POST", "PUT", "DELETE"):
            raise Problem(404, "Not found")
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if size <= 0 or size > 16384:
                raise ValueError()
            body = json.loads(self.rfile.read(size))
        except (ValueError, UnicodeError):
            raise Problem(400, "Invalid JSON or body size") from None
        if self.command == "POST" and parts == ["v1", "acks"]:
            instance_header = self.headers.get("X-Calendar-Instance")
            ack = c.ack(body, instance_header)
            self.accepted_instance = instance_header
            return ack
        if self.command == "POST" and parts == ["v1", "events"]:
            return c.mutate("POST", None, body, self.headers.get("Idempotency-Key"))
        if len(parts) == 3 and parts[:2] == ["v1", "events"] and self.command in ("PUT", "DELETE"):
            return c.mutate(self.command, parts[2], body, self.headers.get("Idempotency-Key"))
        raise Problem(404, "Not found")

    def handle_request(self):
        try:
            self.accepted_instance = None
            body = self.dispatch()
            self.reply(200, body, self.accepted_instance)
        except Problem as e:
            self.reply(e.status, {"error": str(e)})
        except (OSError, ValueError):
            self.reply(500, {"error": "Storage or request failure"})

    do_GET = do_POST = do_PUT = do_DELETE = handle_request


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", default="service-data/calendar.json")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--qq-export", type=Path)
    parser.add_argument("--qq-group", action="append")
    parser.add_argument("--qq-after", type=int)
    args = parser.parse_args()
    inbox = None
    if any(value is not None for value in (args.qq_export, args.qq_group, args.qq_after)):
        try:
            if args.qq_export is None:
                raise ValueError("Supply --qq-export, five --qq-group flags and --qq-after together")
            from qq_export import InboxFile
            inbox = InboxFile(args.qq_export, args.data, args.qq_group or [], args.qq_after)
        except (OSError, ValueError) as exc:
            parser.error(str(exc))
    token = os.environ.get("COURSE_CALENDAR_TOKEN", "")
    if len(token) < 24:
        parser.error("Set COURSE_CALENDAR_TOKEN to at least 24 characters")
    device_token = os.environ.get("COURSE_CALENDAR_DEVICE_TOKEN") or None
    if device_token is not None and (len(device_token) < 24 or device_token == token):
        parser.error("Set a distinct device credential with at least 24 characters")
    c = Calendar(args.data)
    try:
        with Server(args.port, c, token, inbox, device_token) as server:
            print(f"Listening on 127.0.0.1:{server.server_port}", flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        c.close()


if __name__ == "__main__":
    main()
