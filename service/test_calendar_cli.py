
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest

from calendar_service import Calendar, Server


class CliTest(unittest.TestCase):
    def test_cli_read_create_move_complete_cancel_and_conflict(self):
        with tempfile.TemporaryDirectory() as tmp:
            calendar = Calendar(Path(tmp)/"events.json")
            token = "synthetic-cli-token-long-enough"
            try:
                with Server(0,calendar,token) as server:
                    thread=threading.Thread(target=server.serve_forever,daemon=True)
                    thread.start()
                    env=dict(os.environ,COURSE_CALENDAR_TOKEN=token,
                             COURSE_CALENDAR_URL=f"http://127.0.0.1:{server.server_port}")
                    def run(*args,expected=0):
                        result=subprocess.run([sys.executable,"-B",
                                  str(Path(__file__).with_name("calendar_cli.py")),*args],
                                  env=env,check=False,capture_output=True,text=True,timeout=8)
                        self.assertEqual(result.returncode,expected,result.stderr)
                        return json.loads(result.stdout if expected==0 else result.stderr)
                    try:
                        args=("add","Example","--at","2030-02-06T17:00:00+08:00","--key","synthetic-create")
                        first=run(*args)
                        self.assertEqual(run(*args),first)
                        key=first["event"]["id"]
                        self.assertEqual(run("list","--id",key)["events"],[first["event"]])
                        move=("reschedule",key,"--revision","1","--at","2030-02-06T18:00:00+08:00","--key","synthetic-move")
                        second=run(*move)
                        self.assertEqual(second["event"]["revision"],2)
                        self.assertEqual(run(*move),second)
                        self.assertEqual(run("done",key,"--revision","1","--key","stale",expected=1)["status"],409)
                        self.assertEqual(run("done",key,"--revision","2","--key","good")["event"]["state"],"done")
                        self.assertEqual(run("cancel",key,"--revision","3","--key","cancel")["event"]["state"],"cancelled")
                        self.assertEqual(run("receipts",key)["acks"],[])
                    finally:
                        server.shutdown()
                        thread.join()
            finally:
                calendar.close()
