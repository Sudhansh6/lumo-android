#!/usr/bin/env python3
"""Local canned OpenAI-compatible endpoint for deterministic Lumo tests.

Set LUMO_MOCK_503_MODELS=gemini-4-hydrogen and LUMO_MOCK_503_COUNT=2 to
return two transient 503/high-demand responses before succeeding for that model.
Only model names, paths, and request sizes are logged; payloads and credentials
are never printed.
"""
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
import threading

FAIL_COUNTS = {}
FAIL_LOCK = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        print(f"GET {self.path}", flush=True)
        if self.path != "/v1/models":
            self.send_error(404)
            return
        response = json.dumps({"data": [{"id": "mock-chat"}, {"id": "mock-transcribe"}, {"id": "mock-embed"}]}).encode()
        self._send(200, response)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        payload = {}
        if self.path == "/v1/chat/completions":
            try:
                payload = json.loads(body.decode("utf-8"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                self._send(400, b'{"error":{"message":"invalid json"}}')
                return
        model = str(payload.get("model", ""))
        print(f"POST {self.path} model={model or 'n/a'} request_bytes={len(body)}", flush=True)
        if self.path == "/v1/systemone":
            response = json.dumps({"model": "jev-latest", "answers": {"q": {"noul": 0.9}}, "usage": {}}).encode()
            self._send(200, response)
            return
        if self.path == "/v1/audio/transcriptions":
            self._send(200, b'{"text":"Mock transcript"}')
            return
        if self.path != "/v1/chat/completions":
            self._send(404, b'{"error":{"message":"not found"}}')
            return

        failing_models = {item.strip() for item in os.getenv("LUMO_MOCK_503_MODELS", "").split(",") if item.strip()}
        fail_count = max(0, int(os.getenv("LUMO_MOCK_503_COUNT", "0")))
        if model in failing_models and fail_count:
            with FAIL_LOCK:
                seen = FAIL_COUNTS.get(model, 0)
                if seen < fail_count:
                    FAIL_COUNTS[model] = seen + 1
                    self._send(503, b'{"error":{"message":"high demand"}}')
                    return

        content = json.dumps({
            "view": {
                "version": 1,
                "blocks": [
                    {"type": "header", "title": "Mock brain works", "subtitle": "Local end-to-end check"},
                    {"type": "todo", "title": "Mock tasks", "items": [{"text": "Verify the mock view", "done": False}]},
                ],
            },
            "memory_ops": [],
            "html": "<section class=\"hero card\"><h1 class=\"title\">Mock brain works</h1></section>",
        })
        response = json.dumps({
            "id": "chatcmpl-local-mock",
            "object": "chat.completion",
            "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}],
            "usage": {"prompt_tokens": 32, "completion_tokens": 20, "total_tokens": 52},
        }).encode()
        self._send(200, response)

    def _send(self, status, body):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        print(fmt % args, flush=True)


if __name__ == "__main__":
    print("mock listening on 127.0.0.1:8765", flush=True)
    HTTPServer(("127.0.0.1", 8765), Handler).serve_forever()
