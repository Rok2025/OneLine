import os
import time
import unittest
from unittest.mock import AsyncMock, patch

import httpx
from fastapi.testclient import TestClient

from app import app, ENDPOINT, MODEL


class ServiceTest(unittest.TestCase):
    def setUp(self):
        self.device = "a" * 32
        self.key = "sk-" + "b" * 32
        self.headers = {"Authorization": "Bearer " + self.device}
        self.path = "/oneline/v1/secret"
        self.enterContext(patch.dict(os.environ, OPENAI_API_KEY=self.key, ONELINE_DEVICE_TOKEN=self.device))
        self.client = self.enterContext(TestClient(app))
        self.post = self.enterContext(patch.object(app.state.client, "post", new_callable=AsyncMock))

    def mock(self, value, code=200):
        self.post.return_value = httpx.Response(code, json=value, request=httpx.Request("POST", ENDPOINT))

    def test_authorization_required(self):
        self.assertEqual(self.client.post(self.path).status_code, 401)
        self.assertEqual(self.client.post(self.path, headers={"Authorization": "Bearer wrong"}).status_code, 401)
        self.post.assert_not_awaited()

    def test_issue_and_limit(self):
        expires = int(time.time()) + 600
        self.mock({"value": "ek_sample", "expires_at": expires, "other": "private"})
        result = self.client.post(self.path, headers=self.headers, json={"model": "override"})
        self.assertEqual(result.status_code, 200)
        self.assertEqual(result.headers["Cache-Control"], "no-store")
        self.assertEqual(result.json(), {"code": 0, "data": {
            "model": MODEL, "expires_at": expires, "secret_key": "ek_sample"}})
        self.post.assert_awaited_once_with(ENDPOINT, json={
            "expires_after": {"anchor": "created_at", "seconds": 600},
            "session": {"type": "realtime", "model": MODEL}})
        for _ in range(9):
            self.assertEqual(self.client.post(self.path, headers=self.headers).status_code, 200)
        self.assertEqual(self.client.post(self.path, headers=self.headers).status_code, 429)
        self.assertEqual(self.post.await_count, 10)

    def test_never_forward_key_or_upstream_error(self):
        for code in [200, 401, 500]:
            self.mock({"value": self.key, "expires_at": int(time.time()) + 600}, code)
            result = self.client.post(self.path, headers=self.headers)
            self.assertEqual(result.status_code, 502)
            self.assertNotIn(self.key, result.text)
        self.post.side_effect = httpx.ReadTimeout("timeout")
        self.assertEqual(self.client.post(self.path, headers=self.headers).status_code, 504)

    def test_expired_credentials(self):
        self.mock({"value": "ek_expired", "expires_at": 100})
        self.assertEqual(self.client.post(self.path, headers=self.headers).status_code, 502)


if __name__ == "__main__":
    unittest.main()
