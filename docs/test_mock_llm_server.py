import json
import os
import sys
import threading
import unittest
import urllib.error
import urllib.request
from http.server import HTTPServer
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parent))
import mock_llm_server


class MockServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = HTTPServer(("127.0.0.1", 0), mock_llm_server.Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def post(self, model="mock-chat"):
        request = urllib.request.Request(
            self.base + "/v1/chat/completions",
            data=json.dumps({"model": model, "messages": []}).encode(),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=2) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as error:
            return error.code, json.loads(error.read())

    def test_high_demand_retries_are_deterministic_and_then_succeed(self):
        mock_llm_server.FAIL_COUNTS.clear()
        with patch.dict(os.environ, {"LUMO_MOCK_503_MODELS": "gemini-4-hydrogen", "LUMO_MOCK_503_COUNT": "2"}):
            self.assertEqual(503, self.post("gemini-4-hydrogen")[0])
            self.assertEqual(503, self.post("gemini-4-hydrogen")[0])
            status, response = self.post("gemini-4-hydrogen")
        self.assertEqual(200, status)
        self.assertEqual(32, response["usage"]["prompt_tokens"])
        self.assertEqual(20, response["usage"]["completion_tokens"])

    def test_other_models_succeed_without_hydrogen_failures(self):
        with patch.dict(os.environ, {"LUMO_MOCK_503_MODELS": "gemini-4-hydrogen", "LUMO_MOCK_503_COUNT": "2"}):
            self.assertEqual(200, self.post("gemini-3.8-flash")[0])


if __name__ == "__main__":
    unittest.main()
