#!/usr/bin/env python3
"""ScamGuard parent hub: child phone <-> parent app/web console, plus the approved live screen view.

Loopback-only by default (phones reach it through `adb reverse tcp:8766 tcp:8766`).
Use --lan to listen on the local network; tokens are still required for every call.
Alerts, pictures and sound are held in memory only. Pairings, rules and seven days of places are kept in
private files under ~/.cache.
"""

from __future__ import annotations

import argparse
import hmac
import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

import detector
from hub import Hub
from mirror import Mirror
from places import AUDIO_RATE, Listening, Places

WEB = Path(__file__).with_name("web")
MAX_JSON_BYTES = 700_000
MAX_FRAME_BYTES = 2_000_000
STALE_AFTER_SECONDS = 6

HUB = Hub()
PLACES = Places()
LISTENING = Listening()
MIRROR = Mirror()
live = {"frame": None, "at": 0.0, "version": 0}
live_cond = threading.Condition()


def live_age() -> float | None:
    return time.monotonic() - live["at"] if live["at"] else None


def live_is_fresh() -> bool:
    age = live_age()
    return live["frame"] is not None and age is not None and age < STALE_AFTER_SECONDS


class Handler(BaseHTTPRequestHandler):
    server_version = "ScamGuardHub/2.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, *_args) -> None:  # keep codes and tokens out of the terminal
        return

    # ---- helpers --------------------------------------------------------------------------
    def send_bytes(self, status: int, ctype: str, body: bytes = b"", headers: dict | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Cache-Control", "no-store, max-age=0")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "SAMEORIGIN")
        self.send_header("Content-Length", str(len(body)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def send_json(self, status: int, payload) -> None:
        self.send_bytes(status, "application/json", json.dumps(payload).encode())

    def read_json(self, limit: int = MAX_JSON_BYTES) -> dict | None:
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return None
        if length < 2 or length > limit:
            return None
        try:
            data = json.loads(self.rfile.read(length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            return None
        return data if isinstance(data, dict) else None

    def bearer(self) -> str:
        value = self.headers.get("Authorization", "")
        return value[7:] if value.startswith("Bearer ") else ""

    def child_device(self) -> str | None:
        label = HUB.child_label(self.bearer()) if self.bearer() else None
        if label is not None:
            HUB.touch_child()
        return label

    def parent_ok(self) -> bool:
        key = self.headers.get("X-Parent-Key", "") or self.headers.get("X-Dashboard-Key", "")
        return bool(key) and HUB.is_parent(key)

    def mirrored(self, method: str, path: str) -> bool:
        """The presenter page (and only it) looks at the real parent phone while one is connected."""
        if not MIRROR.on or path in ("/api/parent/pair", "/api/parent/codes") or not (path.startswith("/api/parent/") or path == "/api/status"):
            return False
        key = path.rsplit("/", 1)[1] if path.startswith("/api/parent/stream/") else self.headers.get("X-Parent-Key", "")
        if not hmac.compare_digest(key.encode(), HUB.console_token.encode()):
            return False
        MIRROR.forward(self, method, path, self.rfile.read() if method == "POST" and int(self.headers.get("Content-Length", "0")) > 0 else None)
        return True

    # ---- GET ------------------------------------------------------------------------------
    def do_GET(self) -> None:
        path = urlparse(self.path).path
        token = HUB.console_token
        if path in (f"/console/{token}", f"/dashboard/{token}"):
            return self.page("console.html")
        if path == f"/demo/{token}" and HUB.demo:
            return self.page("demo.html")
        if path == "/api/demo/mirror":
            return self.send_json(200, {"on": MIRROR.on, "address": MIRROR.url}) if HUB.demo and self.parent_ok() else self.deny(403)
        if self.mirrored("GET", path):
            return
        if path == "/api/parent/overview":
            return self.send_json(200, HUB.overview() | {"live": self.live_info(), "listening": LISTENING.state()["hearing"]}) if self.parent_ok() else self.deny(403)
        m = re.fullmatch(r"/api/parent/events/(\d+)/snapshot", path)
        if m:
            if not self.parent_ok():
                return self.deny(403)
            data = HUB.snapshot(int(m.group(1)))
            return self.send_bytes(200, "image/jpeg", data) if data else self.send_bytes(404, "text/plain", b"No snapshot")
        if path.startswith("/api/parent/stream/"):
            return self.live_stream(path.rsplit("/", 1)[1])
        if path == "/api/parent/places":
            return self.send_json(200, {"phones": PLACES.view()}) if self.parent_ok() else self.deny(403)
        m = re.fullmatch(r"/api/parent/listen/(\d{1,3})", path)
        if m:
            return self.listen(int(m.group(1))) if self.parent_ok() else self.deny(403)
        if path == "/api/parent/live":
            return self.live_frame() if self.parent_ok() else self.send_bytes(403, "text/plain", b"No access")
        if path == "/api/status":
            return self.send_json(200, self.live_info() | {"paired": bool(HUB.child_tokens), "hasFrame": live["frame"] is not None,
                                                           "frameVersion": live["version"]}) if self.parent_ok() else self.deny(403)
        if path == "/api/child/sync":
            return self.send_json(200, HUB.sync_for_child(self.bearer()) | {"listenSeconds": LISTENING.left()}) if self.child_device() is not None else self.deny(401)
        m = re.fullmatch(r"/api/child/replies/(\d+)", path)
        if m:
            if self.child_device() is None:
                return self.deny(401)
            reply = HUB.get_reply(int(m.group(1)))
            return self.send_json(200, {"id": reply["id"], "status": reply["status"], "note": reply["note"]}) if reply else self.deny(404)
        if path == "/api/ping-hub":
            return self.send_json(200, {"service": "scamguard-hub", "version": 2})
        self.deny(404)

    def page(self, name: str) -> None:
        html = (WEB / name).read_text(encoding="utf-8").replace("__CONSOLE_TOKEN__", HUB.console_token)
        self.send_bytes(200, "text/html; charset=utf-8", html.encode())

    def deny(self, status: int) -> None:
        self.send_json(status, {"error": {401: "pair this device first", 403: "no access", 404: "not found"}.get(status, "error")})

    def live_info(self) -> dict:
        age = live_age()
        return {"live": live_is_fresh(), "frameAge": age}

    def live_stream(self, key: str) -> None:
        """MJPEG push: each frame goes to the browser the moment the phone uploads it."""
        if not HUB.is_parent(key):
            return self.send_bytes(403, "text/plain", b"No access")
        self.send_response(200)
        self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        sent = -1
        last_write = time.monotonic()
        try:
            while True:
                with live_cond:
                    live_cond.wait_for(lambda: live["version"] != sent, timeout=1.0)
                    frame, version = live["frame"], live["version"]
                if frame is None or not live_is_fresh():
                    sent = -1
                    if time.monotonic() - last_write > 20:
                        return  # nothing live for a long time: let the page reconnect later
                    continue
                if version == sent and time.monotonic() - last_write < 1.0:
                    continue
                sent = version
                last_write = time.monotonic()
                # Only JPEG parts: Chrome stops decoding a multipart stream after a non-image part.
                self.wfile.write(b"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + str(len(frame)).encode() + b"\r\n\r\n" + frame + b"\r\n")
                self.wfile.flush()
        except (BrokenPipeError, ConnectionError, OSError):
            return

    def listen(self, seconds: int) -> None:
        """Opens a listening session and streams raw 16-bit mono PCM. The session ends with this connection."""
        started = LISTENING.start(seconds) if seconds else None
        if started is None:
            return self.send_json(400, {"error": "bad request"})
        session, sent = started["session"], 0
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("X-Audio-Rate", str(AUDIO_RATE))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        try:
            while True:
                alive, chunks = LISTENING.next_chunks(session, sent)
                if not alive:
                    return
                for number, chunk in chunks:
                    self.wfile.write(chunk)
                    sent = number
                if not chunks:
                    self.wfile.write(bytes(320))  # 10 ms of silence: notices at once if the parent hung up
                self.wfile.flush()
        except (BrokenPipeError, ConnectionError, OSError):
            return
        finally:
            LISTENING.stop(session)

    def live_frame(self) -> None:
        if live["frame"] is not None and not live_is_fresh():
            live["frame"], live["at"] = None, 0.0
        headers = {"X-Live": "true" if live_is_fresh() else "false", "X-Frame-Version": str(live["version"])}
        since = self.headers.get("If-None-Match", "").strip('"')
        if live["frame"] is None or since == str(live["version"]):
            return self.send_bytes(204, "image/jpeg", b"", headers)
        self.send_bytes(200, "image/jpeg", live["frame"], headers)

    # ---- POST -----------------------------------------------------------------------------
    def do_POST(self) -> None:
        # Always consume the whole body so an early rejection cannot desync the keep-alive connection.
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        cap = 8_000_000
        if length > cap:
            self.close_connection = True
            return self._post()
        if length <= 0:
            return self._post()
        import io
        original = self.rfile
        self.rfile = io.BytesIO(original.read(length))
        try:
            self._post()
        finally:
            self.rfile = original

    def _post(self) -> None:
        path = urlparse(self.path).path

        if path == "/api/pair":  # child phone (kept for the existing app build)
            return self.pair("child")
        if path == "/api/parent/pair":
            return self.pair("parent")

        if path == "/api/frame":
            return self.post_frame()
        if path in ("/api/stop", "/api/ping"):
            if self.child_device() is None:
                return self.deny(401)
            if path == "/api/stop":
                live["frame"], live["at"] = None, 0.0
            elif live["frame"] is not None:
                live["at"] = time.monotonic()
            return self.send_bytes(204, "text/plain")

        if path == "/api/child/audio":
            if self.child_device() is None:
                return self.deny(401)
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                length = 0
            chunk = self.rfile.read(length) if 0 < length <= 32000 else b""
            return self.send_json(200, {"secondsLeft": LISTENING.add(self.bearer(), chunk)})

        # --- child phone ---
        if path in ("/api/child/events", "/api/child/usage", "/api/child/replies", "/api/child/time-requests", "/api/child/places"):
            device = self.child_device()
            if device is None:
                return self.deny(401)
            body = self.read_json()
            if body is None:
                return self.send_json(400, {"error": "bad request"})
            if path.endswith("/events"):
                result = HUB.add_event(body, device)
            elif path.endswith("/usage"):
                HUB.report_usage(self.bearer(), body.get("minutes"), body.get("watching"))
                result = HUB.sync_for_child(self.bearer())
            elif path.endswith("/places"):
                result = PLACES.report(self.bearer(), device, body)
            elif path.endswith("/replies"):
                result = HUB.add_reply(body, device)
            else:
                result = HUB.add_time_request(body, device)
            return self.send_json(200, result) if result is not None else self.send_json(400, {"error": "rejected"})

        # --- parent (phone app or web console); child tokens never pass this gate ---
        if path.startswith("/api/parent/") or path.startswith("/api/demo/"):
            if not self.parent_ok():
                return self.deny(403)
            if self.mirrored("POST", path):
                return
            return self.parent_post(path)
        self.deny(404)

    def pair(self, role: str) -> None:
        body = self.read_json(512)
        if body is None:
            return self.send_json(400, {"error": "bad request"})
        token = HUB.pair(role, body.get("code", ""), body.get("name", ""))
        if token is None:
            return self.send_json(403, {"error": "pairing code is invalid or expired"})
        self.send_json(200, {"token": token})

    def post_frame(self) -> None:
        if self.child_device() is None:
            return self.send_bytes(401, "text/plain", b"Pair this phone first")
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length < 4 or length > MAX_FRAME_BYTES:
            return self.send_bytes(413, "text/plain", b"Frame size is not allowed")
        if self.headers.get("Content-Type", "").split(";", 1)[0].strip().lower() != "image/jpeg":
            return self.send_bytes(415, "text/plain", b"JPEG required")
        frame = self.rfile.read(length)
        if len(frame) != length or not frame.startswith(b"\xff\xd8") or not frame.endswith(b"\xff\xd9"):
            return self.send_bytes(400, "text/plain", b"Invalid JPEG")
        with live_cond:
            live["frame"], live["at"] = frame, time.monotonic()
            live["version"] += 1
            live_cond.notify_all()
        self.send_bytes(204, "text/plain")

    def parent_post(self, path: str) -> None:
        if path == "/api/parent/codes":
            return self.send_json(200, HUB.refresh_codes())
        body = self.read_json(4096) if path != "/api/parent/codes" else {}
        if body is None:
            return self.send_json(400, {"error": "bad request"})
        if path == "/api/parent/places/clear":
            PLACES.clear()
            return self.send_json(200, {"ok": True})
        if path == "/api/parent/usage-reset":
            HUB.reset_usage()
            return self.send_json(200, {"ok": True})
        if path == "/api/parent/policy":
            return self.send_json(200, {"policy": HUB.set_policy(body), "state": HUB.state()})
        m = re.fullmatch(r"/api/parent/events/(\d+)/ack", path)
        if m:
            return self.send_json(200, {"ok": True}) if HUB.ack_event(int(m.group(1))) else self.deny(404)
        m = re.fullmatch(r"/api/parent/events/(\d+)/verdict", path)
        if m:
            return self.send_json(200, {"ok": True}) if HUB.judge_event(int(m.group(1)), body.get("verdict")) else self.deny(404)
        m = re.fullmatch(r"/api/parent/(replies|time-requests)/(\d+)", path)
        if m:
            decision, note = body.get("decision"), body.get("note", "")
            result = (HUB.decide_reply(int(m.group(2)), decision, note) if m.group(1) == "replies"
                      else HUB.decide_time_request(int(m.group(2)), decision))
            return self.send_json(200, result) if result else self.send_json(409, {"error": "unknown, already decided or expired"})
        if HUB.demo and path == "/api/demo/child-token":
            return self.send_json(200, {"token": HUB.add_demo_child("Demo phone (simulator)")})
        if HUB.demo and path == "/api/demo/mirror":
            if body.get("off"):
                MIRROR.disconnect()
                return self.send_json(200, {"on": False})
            problem = MIRROR.connect(body.get("address"), body.get("code"))
            return self.send_json(400, {"error": problem}) if problem else self.send_json(200, {"on": True})
        if HUB.demo and path == "/api/demo/analyze":
            text = body.get("text", "")
            return self.send_json(200, {"finding": detector.inspect_text(text) if isinstance(text, str) else None})
        self.deny(404)


def serve_also(address: str, port: int) -> None:
    """The hotspot may be switched on after the hub, so keep trying until its address exists."""
    while True:
        try:
            extra = ThreadingHTTPServer((address, port), Handler)
        except OSError:
            time.sleep(3)
            continue
        extra.daemon_threads = True
        print(f"Phones on the hotspot can use http://{address}:{port}")
        extra.serve_forever(poll_interval=0.25)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--lan", action="store_true", help="listen on all interfaces (for a parent phone on the same Wi-Fi)")
    parser.add_argument("--also", metavar="ADDRESS", help="also listen on this one address, e.g. the PC's own hotspot; waits until it exists")
    parser.add_argument("--demo", action="store_true", help="enable the two-app demo stage and simulator endpoints")
    args = parser.parse_args()
    HUB.demo = args.demo
    state = Path.home() / ".cache" / "scamguard-hub-state.json"
    state.parent.mkdir(parents=True, exist_ok=True)
    HUB.enable_persistence(str(state))
    MIRROR.enable_persistence(str(state.with_name("scamguard-parent-phone.json")))
    PLACES.enable_persistence(str(state.with_name("scamguard-places.json")))
    server = ThreadingHTTPServer(("0.0.0.0" if args.lan else "127.0.0.1", args.port), Handler)
    server.daemon_threads = True
    if args.also and not args.lan:
        threading.Thread(target=serve_also, args=(args.also, args.port), daemon=True).start()
    base = f"http://127.0.0.1:{args.port}"
    print("ScamGuard parent hub is ready" + (" (LAN mode: any device on this network can reach it)" if args.lan else " (this PC + USB debugging only)") + ".")
    print(f"Parent console : {base}/console/{HUB.console_token}")
    if args.demo:
        print(f"Demo stage     : {base}/demo/{HUB.console_token}")
    print(f"Child pairing code  (10 min, one use): {HUB.child_code}")
    print(f"Parent pairing code (10 min, one use): {HUB.parent_code}")
    print("Keep this terminal open. Ctrl+C stops the hub; alerts live in memory only.")
    try:
        server.serve_forever(poll_interval=0.25)
    except KeyboardInterrupt:
        print("\nScamGuard hub stopped.")
    finally:
        live["frame"] = None
        server.server_close()


if __name__ == "__main__":
    main()
