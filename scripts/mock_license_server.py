#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""P1-5 授权激活验证用 mock 设备端：只实现授权链路相关接口。"""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STATE = {
    "ok": True,
    "data": {
        "state": {
            "running": False,
            "status": "stopped",
            "selected_model_id": "mock_model",
            "last_error": "",
            "license": {
                "valid": False,
                "activated": False,
                "message": "设备未激活，请输入激活码后继续使用。",
                "plan": "",
                "issued_at": "",
            },
            "detection": {"model_name": "mock", "inference_fps": 0, "inference_ms": 0},
            "latency": {"preprocess_to_track_ms": 0},
            "hailo_temperature": {"available": False},
        }
    },
}

GOOD_KEY = "GOOD-KEY-1234"


import os
FRONTEND = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "..", "recon")
ALIAS = {
    "/static/style.css": "console.css",
    "/static/yu-console.css": "console.css",
}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def _serve_static(self, path):
        name = path.split("?")[0]
        rel = ALIAS.get(name, name)
        rel = rel[1:] if rel.startswith("/") else rel
        rel = rel[len("static/"):] if rel.startswith("static/") else rel
        fp = os.path.join(FRONTEND, rel)
        body = b""
        ctype = "application/javascript; charset=utf-8"
        if rel.endswith(".css"):
            ctype = "text/css; charset=utf-8"
        elif rel.endswith(".html"):
            ctype = "text/html; charset=utf-8"
        if os.path.isfile(fp):
            with open(fp, "rb") as f:
                body = f.read()
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send(self, code, payload):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if not self.path.startswith("/api/"):
            self._serve_static(self.path if self.path != "/" else "/index.html")
            return
        if self.path.startswith("/api/models/device-code"):
            self._send(200, {"ok": True, "data": {"code": "YU-TEST-7F3A2B"}})
        elif self.path.startswith("/api/license"):
            self._send(200, {"ok": True, "data": {"license": STATE["data"]["state"]["license"]}})
        elif self.path.startswith("/api/state"):
            self._send(200, STATE)
        elif self.path.startswith("/api/models"):
            self._send(200, {"ok": True, "data": {"models": [], "selected_model_id": ""}})
        elif self.path.startswith("/api/config"):
            self._send(200, {"ok": True, "data": {"config": {}}})
        elif self.path.startswith("/api/presets"):
            self._send(200, {"ok": True, "data": {"presets": {}}})
        else:
            self._send(404, {"ok": False, "error": "not found: " + self.path})

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        try:
            body = json.loads(raw.decode("utf-8") or "{}")
        except Exception:
            body = {}
        if self.path.startswith("/api/license/activate"):
            key = (body.get("license_key") or "").strip()
            if key == GOOD_KEY:
                lic = {"valid": True, "activated": True, "plan": "permanent",
                       "issued_at": "2026-12-13T23:00:00", "message": "已激活"}
                STATE["data"]["state"]["license"] = lic
                self._send(200, {"ok": True, "data": {"license": lic, "version": "mock"}})
            else:
                self._send(400, {"ok": False, "error": "激活码无效，请检查后重试"})
        else:
            self._send(404, {"ok": False, "error": "not found: " + self.path})

    def log_message(self, fmt, *args):
        print("[mock] " + (fmt % args), flush=True)


if __name__ == "__main__":
    print("[mock] listening on 0.0.0.0:8080", flush=True)
    ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
