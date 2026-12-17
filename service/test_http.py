import base64
import json
import tempfile
import threading
import unittest
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from calendar_service import Calendar, Server


class HttpTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.calendar = Calendar(Path(self.tmp.name) / "calendar.json")
        self.token = "synthetic-test-token-123456789"
        self.server = Server(0, self.calendar, self.token)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"

    def tearDown(self):
        self.server.shutdown()
        self.thread.join()
        self.server.server_close()
        self.calendar.close()
        self.tmp.cleanup()

    def call(self, path, method="GET", body=None, token=None, key=None, instance=None):
        headers = {}
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        if key:
            headers["Idempotency-Key"] = key
        if instance is not None:
            headers["X-Calendar-Instance"] = instance
        raw = None
        if body is not None:
            raw = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        req = Request(self.base + path, data=raw, headers=headers, method=method)
        try:
            with urlopen(req, timeout=5) as r:
                if instance is not None:
                    self.assertEqual(r.headers.get("X-Calendar-Instance"), instance)
                return r.status, json.load(r)
        except HTTPError as e:
            return e.code, json.load(e)

    def test_device_has_only_sync_and_receipt_access(self):
        device = "synthetic-device-distinct-key-25"
        self.server.device_token = device
        body = {"title":"test", "due":"2030-05-01T10:00:00+08:00",
                "ring":False,"state":"open","source":{"type":"fixture","ref":"device"}}
        self.assertEqual(self.call("/v1/events","POST",body,device,"no")[0],403)
        self.assertEqual(self.call("/v1/acks",token=device)[0],403)
        self.assertEqual(self.call("/v1/sync",token=device)[0],200)
        self.assertEqual(self.call("/v1/events","POST",body,self.token,"yes")[0],200)
        event = self.call("/v1/sync",token=device)[1]["events"][0]
        for method in ("PUT","DELETE"):
            self.assertEqual(self.call("/v1/events/"+event["id"],method,{},device,"no")[0],403)
        receipt = {"device_id":"phone", "event_id":event["id"],"revision":1,
                   "status":"persisted", "detail":""}
        iid = self.call("/v1/sync",token=device)[1]["instance_id"]
        header = base64.urlsafe_b64encode(iid.encode()).decode().rstrip("=")
        self.assertEqual(self.call("/v1/acks","POST",receipt,device,instance=header)[0],200)

    def test_auth_and_roundtrip(self):
        self.assertEqual(self.call("/v1/sync")[0], 401)
        body = {"title": "合成作业", "due": "2030-05-01T10:00:00+08:00",
                "ring": False, "state": "open", "source": {"type": "fixture", "ref": "http"}}
        status, result = self.call("/v1/events", "POST", body, self.token, "create")
        self.assertEqual(status, 200)
        self.assertEqual(self.call("/v1/events", "POST", body, self.token, "create")[1], result)
        status, delta = self.call("/v1/sync?cursor=0", token=self.token)
        self.assertEqual(status, 200)
        self.assertEqual(delta["changes"][0]["event"], result["event"])
        event_id = result["event"]["id"]
        self.assertEqual(self.call("/v1/events/" + event_id, "DELETE", {"revision": 99},
                                   self.token, "stale")[0], 409)
        self.assertEqual(self.call("/v1/events/" + event_id, "DELETE", {"revision": 1},
                                   self.token, "delete")[0], 200)
        self.assertEqual(self.call("/v1/sync?cursor=1", token=self.token)[1]["changes"][0]["kind"], "delete")

    def test_acknowledgement_is_bound_to_service_instance(self):
        body = {"title": "合成作业", "due": "2030-05-01T10:00:00+08:00",
                "ring": False, "state": "open", "source": {"type": "fixture", "ref": "ack"}}
        _, result = self.call("/v1/events", "POST", body, self.token, "create")
        receipt = {"device_id": "synthetic", "event_id": result["event"]["id"], "revision": 1,
                   "status": "persisted", "detail": ""}
        self.assertEqual(self.call("/v1/acks", "POST", receipt, self.token, instance="old")[0], 409)
        self.assertEqual(self.call("/v1/acks", token=self.token)[1], {"acks": []})
        instance_id = self.call("/v1/sync", token=self.token)[1]["instance_id"]
        encoded = base64.urlsafe_b64encode(instance_id.encode()).decode().rstrip("=")
        self.assertEqual(self.call("/v1/acks", "POST", receipt, self.token, instance=encoded), (200, receipt))


if __name__ == "__main__":
    unittest.main()
