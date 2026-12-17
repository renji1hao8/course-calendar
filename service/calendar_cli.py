
"""Machine-readable client for the Course Calendar JSON API."""
import argparse
from datetime import datetime
import json
import os
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import UUID


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def origin(value):
    parts = urlsplit(value)
    _ = parts.port
    if (parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None
            or parts.password is not None or parts.path not in ("", "/") or parts.query
            or parts.fragment or (parts.scheme == "http" and parts.hostname not in
                                 ("127.0.0.1", "::1", "localhost"))):
        raise ValueError("use an HTTPS origin, or HTTP loopback only")
    return value.rstrip("/")


def offset_time(value):
    try:
        data = datetime.fromisoformat(value)
        if data.utcoffset() is not None:
            return data.isoformat(timespec="seconds")
    except ValueError:
        pass
    raise argparse.ArgumentTypeError("time requires an explicit UTC offset, e.g. 2030-02-06T17:00:00+08:00")


def event_id(value):
    try:
        return str(UUID(value))
    except ValueError:
        raise argparse.ArgumentTypeError("please supply an event UUID") from None


class Client:
    def __init__(self, url, token):
        self.base = origin(url)
        self.token = token
        self.opener = build_opener(ProxyHandler({}), NoRedirect())

    def call(self, path, method="GET", body=None, key=None):
        headers = {"Authorization":"Bearer "+self.token, "Accept":"application/json"}
        data = None
        if body is not None:
            headers.update({"Content-Type":"application/json", "Idempotency-Key":key})
            data = json.dumps(body).encode()
        with self.opener.open(Request(self.base+path, headers=headers, method=method, data=data), timeout=10) as response:
            raw = response.read(4*1024*1024+1)
            if len(raw) > 4*1024*1024:
                raise ValueError("response too large")
            return json.loads(raw)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default=os.environ.get("COURSE_CALENDAR_URL","http://127.0.0.1:8765"))
    sub = parser.add_subparsers(dest="action", required=True)
    ls = sub.add_parser("list", help="retrieve a snapshot or incremental changes")
    ls.add_argument("--cursor", type=int)
    ls.add_argument("--id", type=event_id)
    add = sub.add_parser("add")
    add.add_argument("title")
    add.add_argument("--at", required=True, type=offset_time)
    add.add_argument("--key", required=True)
    add.add_argument("--ring", action="store_true", help="explicit audible alarm, not the default")
    for label in ("reschedule","done","cancel"):
        op = sub.add_parser(label)
        op.add_argument("id", type=event_id)
        op.add_argument("--revision", type=int, required=True)
        op.add_argument("--key", required=True)
        if label == "reschedule":
            op.add_argument("--at", required=True, type=offset_time)
    receipts = sub.add_parser("receipts")
    receipts.add_argument("id", type=event_id)
    args = parser.parse_args(argv)
    token = os.environ.get("COURSE_CALENDAR_TOKEN","")
    if not token:
        parser.error("set COURSE_CALENDAR_TOKEN in the environment")
    try:
        c = Client(args.url,token)
        action = args.action
        if action == "list":
            if args.cursor is not None and (args.cursor < 0 or args.id is not None):
                raise ValueError("use a nonnegative cursor without --id")
            out = c.call("/v1/sync" + ("" if args.cursor is None else f"?cursor={args.cursor}"))
            if args.id is not None:
                out["events"] = [e for e in out["events"] if e["id"] == args.id]
        elif action == "receipts":
            out = {"acks":[ack for ack in c.call("/v1/acks")["acks"] if ack["event_id"] == args.id]}
        elif action == "add":
            body = {"title":args.title,"due":args.at,"ring":args.ring,"state":"open",
                    "source":{"type":"manual","ref":"cli"}}
            out = c.call("/v1/events","POST",body,args.key)
        else:
            if args.revision <= 0:
                raise ValueError("revision must be positive")
            events = c.call("/v1/sync")["events"]
            item = next((e for e in events if e["id"] == args.id), None)
            if not item:
                raise ValueError("event not found")
            body = {k:item[k] for k in ("title","due","ring","state","source")}
            body["revision"] = args.revision
            if action == "reschedule":
                body["due"] = args.at
            else:
                body["state"] = "done" if action == "done" else "cancelled"
            out = c.call("/v1/events/" + quote(args.id,safe=""), "PUT", body, args.key)
        print(json.dumps(out,ensure_ascii=True,separators=(",",":")))
        return 0
    except HTTPError as exc:
        message = "revision or idempotency conflict; reread before retrying" if exc.code == 409 else "request rejected"
        print(json.dumps({"error":message,"status":exc.code}),file=sys.stderr)
    except (ValueError, URLError, OSError) as exc:
        msg = str(exc) if isinstance(exc,ValueError) else "service unreachable or TLS verification failed"
        print(json.dumps({"error":msg}),file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
