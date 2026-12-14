import json
import sqlite3
import tempfile
import threading
import time
import unittest
from pathlib import Path

from fastapi.testclient import TestClient

from server.app import create_app
from server.protocol import Command
from server.store import Store

KEY = "v2-test-operator-key-at-least-32-characters"
AUTH = {"Authorization": "Bearer " + KEY}
CAPS = ["batch", "selectors", "wait_for", "metrics", "long_poll"]
COUNTER = {"resource_id": "com.dots.bridge:id/test_counter"}


def batch(steps=None):
    return {
        "request_id": "batch-1", "expected_package": "com.dots.bridge",
        "action": {"type": "batch", "screenshot_after": False,
                   "steps": steps or [{"action": {"type": "click", "selector": COUNTER}}]},
    }


class V2Tests(unittest.TestCase):
    def setUp(self):
        self.store = Store(":memory:")
        self.context = TestClient(create_app(self.store, KEY))
        self.client = self.context.__enter__()

    def tearDown(self):
        self.context.__exit__(None, None, None)
        self.store.db.close()

    def pair(self, modern=True):
        code = self.store.pairing_code()["code"]
        body = {"code": code, "name": "Android"}
        if modern:
            body.update(client_version="0.2.0", capabilities=CAPS)
        paired = self.client.post("/v1/pair", json=body).json()
        token = paired["device_token"]
        headers = {"Authorization": "Bearer " + token}
        self.client.post("/v1/device/start", headers=headers)
        return paired["session_id"], token, headers

    def test_legacy_client_rejects_batch_and_accepts_atomic(self):
        sid, _, _ = self.pair(False)
        route = f"/v1/operator/sessions/{sid}/commands"
        denied = self.client.post(route, headers=AUTH, json=batch())
        self.assertEqual(denied.status_code, 409)
        body = {"request_id": "legacy", "expected_package": "com.dots.bridge",
                "action": {"type": "tap", "x": 0.5, "y": 0.5}}
        self.assertEqual(self.client.post(route, headers=AUTH, json=body).status_code, 200)
        entry = self.store.sessions()[0]
        self.assertEqual(entry["client_version"], "0.1.0")
        self.assertEqual(entry["capabilities"], [])

    def test_caps_and_batch_delivery_keep_nested_plan(self):
        sid, token, _ = self.pair()
        plan = batch([{"action": {"type": "click", "selector": COUNTER},
                       "after": {"selector": COUNTER, "text_equals": "Toques de prueba: 1"}}])
        response = self.client.post(f"/v1/operator/sessions/{sid}/commands", headers=AUTH, json=plan)
        self.assertEqual(response.status_code, 200, response.text)
        created = response.json()
        self.assertGreater(created["expires_at"] - time.time(), 30)
        delivery = self.store.next_command(token)["command"]
        self.assertEqual(delivery["action"]["steps"][0]["action"]["selector"], COUNTER)
        self.assertEqual(len(self.store.sessions()[0]["capabilities"]), 5)
        self.assertIsNone(self.store.next_command(token)["command"])

    def test_validation_limits_guards_and_scope(self):
        invalid = [
            batch([{"action": {"type": "tap", "x": 0.5, "y": 0.5}}]),
            batch([{"action": {"type": "text", "text": "abc"}}]),
            batch([{"action": {"type": "screenshot"}}]),
            batch([{"action": {"type": "click", "selector": {"class_name": "Button"}}}]),
            batch([{"action": {"type": "click", "selector": {"resource_id": "other.app:id/button"}}}]),
            batch([{"action": {"type": "click", "selector": COUNTER},
                    "after": {"selector": COUNTER, "exists": False, "text_equals": "value"}}]),
        ]
        too_many = batch() 
        too_many["action"]["steps"] *= 21
        invalid.append(too_many)
        nested = batch()
        nested["action"]["steps"][0]["action"] = {"type": "batch", "steps": []}
        invalid.append(nested)
        for plan in invalid:
            with self.subTest(plan=plan):
                with self.assertRaises(ValueError):
                    Command.model_validate(plan)

    def test_waiting_device_is_woken_once_when_submitted(self):
        sid, token, _ = self.pair()
        answers = []
        ready = threading.Event()

        def poll():
            ready.set()
            answers.append(self.store.wait_next(token, 1500))

        worker = threading.Thread(target=poll)
        worker.start()
        ready.wait()
        created = self.client.post(f"/v1/operator/sessions/{sid}/commands",
                                   headers=AUTH, json=batch()).json()
        worker.join(2)
        self.assertFalse(worker.is_alive())
        self.assertEqual(answers[0]["command"]["id"], created["id"])
        self.assertIn("waited_ms", answers[0])
        self.assertIsNone(self.store.next_command(token)["command"])

    def test_one_operator_request_waits_for_device_result(self):
        sid, _, device = self.pair()
        failures = []
        plan = batch([{"action": {"type": "click", "selector": COUNTER}} for _ in range(8)])

        def phone():
            try:
                reply = self.client.get("/v1/device/next?wait_ms=2000", headers=device)
                self.assertEqual(reply.status_code, 200)
                command = reply.json()["command"]
                self.assertEqual(len(command["action"]["steps"]), 8)
                payload = {"ok": True, "data": {"completed_steps": 8, "execution_ms": 240}}
                posted = self.client.post("/v1/device/results/" + command["id"], headers=device, json=payload)
                self.assertEqual(posted.status_code, 200)
            except Exception as error:
                failures.append(str(error))

        worker = threading.Thread(target=phone)
        worker.start()
        response = self.client.post(f"/v1/operator/sessions/{sid}/commands?wait_ms=2500",
                                    headers=AUTH, json=plan)
        worker.join(3)
        self.assertFalse(failures, failures)
        self.assertEqual(response.status_code, 200, response.text)
        self.assertEqual(response.json()["state"], "done")
        self.assertEqual(response.json()["result"]["data"]["completed_steps"], 8)
        self.assertEqual(self.store.db.execute("SELECT COUNT(*) FROM commands").fetchone()[0], 1)
        again = self.client.post(f"/v1/operator/sessions/{sid}/commands?wait_ms=50", headers=AUTH, json=plan)
        self.assertEqual(again.json()["id"], response.json()["id"])

    def test_wait_result_returns_partial_failure_without_replay(self):
        sid, token, _ = self.pair()
        created = self.store.submit(sid, "partial", Command.model_validate(batch()).model_dump(
            exclude={"request_id"}, exclude_none=True))
        self.store.next_command(token)
        failed = {"ok": False, "data": {"failed_index": 0, "completed_steps": 0},
                  "error": "Condición no cumplida"}
        self.store.complete(token, created["id"], failed)
        self.assertEqual(self.store.wait_result(created["id"], 500)["result"], failed)
        self.assertIsNone(self.store.next_command(token)["command"])

    def test_stop_wakes_waiters(self):
        sid, token, _ = self.pair()
        created = self.store.submit(sid, "cancel", Command.model_validate(batch()).model_dump(
            exclude={"request_id"}, exclude_none=True))
        answers = []
        worker = threading.Thread(target=lambda: answers.append(self.store.wait_result(created["id"], 2000)))
        worker.start()
        self.store.stop(token)
        worker.join(1)
        self.assertFalse(worker.is_alive())
        self.assertEqual(answers[0]["state"], "cancelled")

    def test_migrates_existing_v1_database(self):
        with tempfile.TemporaryDirectory() as directory:
            path = str(Path(directory) / "legacy.db")
            db = sqlite3.connect(path)
            db.execute("CREATE TABLE sessions(id TEXT PRIMARY KEY,token_hash TEXT NOT NULL UNIQUE,"
                       "name TEXT NOT NULL,state TEXT NOT NULL,seen REAL NOT NULL,expires REAL NOT NULL)")
            db.execute("INSERT INTO sessions VALUES ('old','hash','Android','active',0,9999999999)")
            db.commit()
            db.close()
            migrated = Store(path)
            row = migrated.sessions()[0]
            self.assertEqual(row["state"], "stopped")
            self.assertEqual(row["capabilities"], [])
            self.assertEqual(row["client_version"], "0.1.0")
            migrated.db.close()

    def test_selector_text_protocol_and_wait_limits(self):
        Command.model_validate({
            "request_id": "text-1", "expected_package": "com.dots.bridge",
            "action": {"type": "text", "selector": {"editable": True, "focused": True}, "text": "prueba"},
        })
        sid, _, _ = self.pair()
        response = self.client.get("/v1/device/next?wait_ms=16000")
        self.assertEqual(response.status_code, 422)
        response = self.client.post(f"/v1/operator/sessions/{sid}/commands?wait_ms=26000",
                                    headers=AUTH, json=batch())
        self.assertEqual(response.status_code, 422)


if __name__ == "__main__":
    unittest.main()
