import json
import base64
import time
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from fastapi.testclient import TestClient

from server.app import create_app
from server.store import BridgeError, Store

KEY = "test-operator-key-at-least-32-characters"
AUTH = {"Authorization": "Bearer " + KEY}


class BridgeTests(unittest.TestCase):
    def setUp(self):
        self.now = 1000.0
        self.store = Store(":memory:", clock=lambda: self.now)
        self.client_context = TestClient(create_app(self.store, KEY))
        self.client = self.client_context.__enter__()

    def tearDown(self):
        self.client_context.__exit__(None, None, None)
        self.store.db.close()

    def paired(self):
        code = self.client.post("/v1/operator/pairing", headers=AUTH).json()["code"]
        response = self.client.post("/v1/pair", json={"code": code, "name": "Android prueba"})
        self.assertEqual(response.status_code, 200)
        value = response.json()
        device = {"Authorization": "Bearer " + value["device_token"]}
        self.assertEqual(self.client.post("/v1/device/start", headers=device).status_code, 200)
        return value["session_id"], device

    def command(self, session_id, request_id="one", **changes):
        body = {"request_id": request_id, "expected_package": "com.dots.bridge",
                "action": {"type": "tap", "x": 0.4, "y": 0.5}}
        body.update(changes)
        return self.client.post(f"/v1/operator/sessions/{session_id}/commands", headers=AUTH, json=body)

    def test_auth_origin_and_validation(self):
        self.assertEqual(self.client.get("/v1/operator/sessions").status_code, 401)
        self.assertEqual(self.client.post("/mcp/", json={}).status_code, 401)
        self.assertEqual(self.client.get("/health", headers={"Origin": "https://attacker.test"}).status_code, 403)
        sid, device = self.paired()
        self.assertEqual(self.command(sid, action={"type": "tap", "x": 8, "y": 0}).status_code, 422)
        self.assertEqual(self.command(sid, expected_package="com.android.settings").status_code, 422)
        self.assertEqual(self.command(sid, action={"type": "shell", "command": "anything"}).status_code, 422)

    def test_pairing_single_use_and_timeout(self):
        code = self.store.pairing_code()["code"]
        self.store.pair(code, "phone")
        with self.assertRaises(BridgeError):
            self.store.pair(code, "second")
        code = self.store.pairing_code()["code"]
        self.now += 301
        with self.assertRaises(BridgeError):
            self.store.pair(code, "late")

    def test_round_trip_idempotency_and_at_most_once(self):
        sid, device = self.paired()
        created = self.command(sid).json()
        self.assertEqual(created["state"], "pending")
        duplicate = self.command(sid).json()
        self.assertEqual(duplicate["id"], created["id"])
        delivered = self.client.get("/v1/device/next", headers=device).json()
        self.assertEqual(delivered["server_time"], self.now)
        self.assertEqual(delivered["command"]["id"], created["id"])
        self.assertIsNone(self.client.get("/v1/device/next", headers=device).json()["command"])
        self.assertEqual(self.command(sid, request_id="second").status_code, 409)
        result = {"ok": True, "data": {"tap_count": 1}}
        route = "/v1/device/results/" + created["id"]
        self.assertEqual(self.client.post(route, headers=device, json=result).status_code, 200)
        self.assertEqual(self.client.post(route, headers=device, json=result).status_code, 200)
        done = self.client.get("/v1/operator/commands/" + created["id"], headers=AUTH).json()
        self.assertEqual(done["result"]["data"]["tap_count"], 1)
        self.assertEqual(self.command(sid).json()["state"], "done")
        self.assertEqual(self.command(sid, action={"type": "back"}).status_code, 409)

    def test_expiration_never_replays_and_rejects_late_result(self):
        sid, device = self.paired()
        created = self.command(sid).json()
        self.client.get("/v1/device/next", headers=device)
        self.now += 21
        result = self.client.post("/v1/device/results/" + created["id"], headers=device,
                                  json={"ok": True, "data": {}})
        self.assertEqual(result.status_code, 409)
        self.assertEqual(self.store.get_command(created["id"])["state"], "expired")
        self.assertIsNone(self.client.get("/v1/device/next", headers=device).json()["command"])

    def test_stop_cancels_pending_and_removes_saved_results(self):
        sid, device = self.paired()
        created = self.command(sid).json()
        self.client.get("/v1/device/next", headers=device)
        self.client.post("/v1/device/results/" + created["id"], headers=device,
                         json={"ok": True, "data": {"private": "screenshot"}})
        self.assertEqual(self.client.post("/v1/device/stop", headers=device).status_code, 200)
        self.assertIsNone(self.store.get_command(created["id"])["result"])
        self.assertEqual(self.command(sid, "two").status_code, 409)
        self.assertEqual(self.client.post("/v1/device/start", headers=device).status_code, 409)

    def test_device_cannot_complete_another_session_command(self):
        first, device1 = self.paired()
        second, device2 = self.paired()
        created = self.command(first).json()
        self.client.get("/v1/device/next", headers=device1)
        response = self.client.post("/v1/device/results/" + created["id"], headers=device2,
                                    json={"ok": True, "data": {}})
        self.assertEqual(response.status_code, 404)

    def test_concurrent_delivery_claims_only_once(self):
        sid, device = self.paired()
        created = self.command(sid).json()
        token = device["Authorization"][7:]
        with ThreadPoolExecutor(max_workers=4) as pool:
            replies = list(pool.map(lambda _: self.store.next_command(token), range(4)))
        claimed = [r["command"] for r in replies if r["command"] is not None]
        self.assertEqual([r["id"] for r in claimed], [created["id"]])

    def test_restart_requires_new_pairing(self):
        with tempfile.TemporaryDirectory() as directory:
            path = str(Path(directory) / "state.db")
            original = Store(path)
            pair = original.pair(original.pairing_code()["code"], "phone")
            original.activate(pair["device_token"])
            original.db.close()
            restarted = Store(path)
            with self.assertRaises(BridgeError):
                restarted.activate(pair["device_token"])
            self.assertEqual(restarted.sessions()[0]["state"], "stopped")
            restarted.db.close()

    def test_mcp_screenshot_round_trip(self):
        sid, device = self.paired()
        image = base64.b64encode((Path(__file__).parent / "fixtures/screen.jpg").read_bytes()).decode()
        failures = []

        def simulated_phone():
            try:
                for _ in range(100):
                    delivery = self.client.get("/v1/device/next", headers=device).json()
                    if delivery["command"]:
                        command = delivery["command"]
                        self.assertEqual(command["action"]["type"], "screenshot")
                        response = self.client.post("/v1/device/results/" + command["id"], headers=device,
                            json={"ok": True, "data": {"image_base64": image, "width": 2, "height": 2}})
                        self.assertEqual(response.status_code, 200)
                        return
                    time.sleep(0.02)
                failures.append("No se recibió la acción")
            except Exception as error:
                failures.append(str(error))

        phone = threading.Thread(target=simulated_phone)
        phone.start()
        response = self.client.post("/mcp/", headers={
            **AUTH, "Accept": "application/json, text/event-stream"
        }, json={"jsonrpc": "2.0", "id": 9, "method": "tools/call",
                 "params": {"name": "phone_screenshot", "arguments": {
                     "session_id": sid, "expected_package": "com.dots.bridge"}}})
        phone.join(timeout=5)
        self.assertFalse(failures, failures)
        self.assertEqual(response.status_code, 200)
        content = response.json()["result"]["content"]
        images = [item for item in content if item["type"] == "image"]
        self.assertEqual(len(images), 1, response.text)
        self.assertEqual(images[0]["data"], image)

    def test_mcp_initialize_and_tools(self):
        headers = {**AUTH, "Accept": "application/json, text/event-stream"}
        init = self.client.post("/mcp/", headers=headers, json={
            "jsonrpc": "2.0", "id": 1, "method": "initialize",
            "params": {"protocolVersion": "2025-06-18", "capabilities": {},
                       "clientInfo": {"name": "test", "version": "1"}},
        })
        self.assertEqual(init.status_code, 200, init.text)
        self.assertIn("serverInfo", init.json()["result"])
        tools = self.client.post("/mcp/", headers=headers, json={
            "jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
        names = [tool["name"] for tool in tools.json()["result"]["tools"]]
        self.assertIn("phone_screenshot", names)
        self.assertIn("phone_action", names)
        pairing = self.client.post("/mcp/", headers=headers, json={
            "jsonrpc": "2.0", "id": 3, "method": "tools/call",
            "params": {"name": "phone_pairing_code", "arguments": {}}})
        self.assertFalse(pairing.json()["result"].get("isError", False), pairing.text)


if __name__ == "__main__":
    unittest.main()
