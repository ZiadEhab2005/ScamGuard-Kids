"""Shows a real parent phone on the presenter page. The parent app is the server; this PC joins it as a second viewer."""
import http.client
import json
import os
import re
from urllib.parse import urlparse


class Mirror:
    def __init__(self) -> None:
        self.url, self.token, self._path = "", "", None

    def enable_persistence(self, path: str) -> None:
        self._path = path
        try:
            with open(path, encoding="utf-8") as f:
                saved = json.load(f)
            self.url, self.token = saved["url"], saved["token"]
        except (OSError, ValueError, KeyError):
            pass

    def _save(self) -> None:
        if not self._path:
            return
        tmp = self._path + ".tmp"
        with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as f:
            json.dump({"url": self.url, "token": self.token}, f)
        os.replace(tmp, self._path)

    @property
    def on(self) -> bool:
        return bool(self.token)

    def _open(self, url: str, method: str, path: str, body: bytes | None = None, headers: dict | None = None):
        where = urlparse(url)
        connection = http.client.HTTPConnection(where.hostname, where.port or 80, timeout=6)
        connection.request(method, path, body=body, headers=headers or {})
        return connection, connection.getresponse()

    def connect(self, address, code) -> str:
        """Empty string when connected, otherwise what went wrong."""
        address = address.strip().rstrip("/") if isinstance(address, str) else ""
        address = address if address.startswith("http") else "http://" + address
        code = re.sub(r"\D", "", code) if isinstance(code, str) else ""
        if not re.fullmatch(r"http://[0-9.]{7,15}:\d{2,5}", address) or len(code) != 8:
            return "Type the address and the 8-digit viewer code from the parent app."
        try:
            connection, reply = self._open(address, "POST", "/api/parent/pair", json.dumps({"code": code}).encode(), {"Content-Type": "application/json"})
            token = json.loads(reply.read()).get("token", "") if reply.status == 200 else ""
            connection.close()
        except (OSError, ValueError, http.client.HTTPException):
            return "The parent phone doesn't answer at that address."
        if not token:
            return "That code didn't work. Make a new one in the parent app."
        self.url, self.token = address, token
        self._save()
        return ""

    def disconnect(self) -> None:
        self.url = self.token = ""
        self._save()

    def forward(self, handler, method: str, path: str, body: bytes | None) -> None:
        """Passes one request on; streams (live screen, sound) are copied until either side hangs up."""
        if path.startswith("/api/parent/stream/"):
            path = "/api/parent/stream/" + self.token
        try:
            connection, reply = self._open(self.url, method, path, body, {"X-Parent-Key": self.token, "Content-Type": "application/json"})
        except (OSError, http.client.HTTPException):
            return handler.send_json(503, {"error": "the parent phone is out of reach"})
        try:
            length = reply.getheader("Content-Length")
            if length is not None:
                return handler.send_bytes(reply.status, reply.getheader("Content-Type", "application/json"), reply.read())
            handler.send_response(reply.status)
            handler.send_header("Content-Type", reply.getheader("Content-Type", "application/octet-stream"))
            handler.send_header("Cache-Control", "no-store")
            handler.send_header("Connection", "close")
            handler.end_headers()
            handler.close_connection = True
            connection_socket = connection.sock
            if connection_socket:
                connection_socket.settimeout(25)
            while chunk := reply.read1(65536):
                handler.wfile.write(chunk)
                handler.wfile.flush()
        except (OSError, http.client.HTTPException):
            handler.close_connection = True
        finally:
            connection.close()
