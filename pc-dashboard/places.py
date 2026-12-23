"""Location history and stops for child phones, plus the short live-listening session. Audio is never stored."""

from __future__ import annotations

import collections
import hashlib
import json
import math
import os
import threading
import time

KEEP_SECONDS = 7 * 86400
MAX_POINTS = 5000            # per phone
MAX_BATCH = 200
STOP_RADIUS_M = 120
STOP_MIN_SECONDS = 5 * 60
MAX_GAP_SECONDS = 45 * 60    # longer without a position: nobody knows where the phone was
ROUTE_SECONDS = 86400
MAX_ROUTE_POINTS = 400

LISTEN_MAX_SECONDS = 300
AUDIO_RATE = 16000           # 16-bit mono
MAX_CHUNK = 32000            # one second
BUFFER_CHUNKS = 24


def distance_m(a: dict, b: dict) -> float:
    x = math.radians(b["lng"] - a["lng"]) * math.cos(math.radians((a["lat"] + b["lat"]) / 2))
    return 6371000 * math.hypot(x, math.radians(b["lat"] - a["lat"]))


def clean_point(raw, now: float) -> dict | None:
    if not isinstance(raw, dict):
        return None
    values = [raw.get(k) for k in ("lat", "lng", "acc", "at")]
    if any(isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v) for v in values):
        return None
    lat, lng, acc, at = values
    at /= 1000  # the phone sends milliseconds
    if not -90 <= lat <= 90 or not -180 <= lng <= 180 or not 0 <= acc <= 5000 or not now - KEEP_SECONDS <= at <= now + 120:
        return None
    return {"lat": round(lat, 6), "lng": round(lng, 6), "acc": round(acc), "at": int(min(at, now))}


def find_stops(points: list[dict]) -> list[dict]:
    """Groups consecutive points that stay within one spot for a while: the places the child has been."""
    stops, group = [], []

    def close() -> None:
        if group and group[-1]["at"] - group[0]["at"] >= STOP_MIN_SECONDS:
            best = min(group, key=lambda p: p["acc"])
            stops.append({"lat": best["lat"], "lng": best["lng"], "from": group[0]["at"], "to": group[-1]["at"]})

    for point in points:
        # A vague network fix may land far away without the phone having moved.
        if group and (point["at"] - group[-1]["at"] > MAX_GAP_SECONDS
                      or distance_m(group[0], point) > STOP_RADIUS_M + min(point["acc"], 300)):
            close()
            group = []
        group.append(point)
    close()
    return stops


class Places:
    def __init__(self) -> None:
        self.lock = threading.RLock()
        self.phones: dict[str, dict] = {}
        self.path: str | None = None
        self.saved_at = 0.0

    # ---- storage: one private file, seven days ----------------------------------------------
    def enable_persistence(self, path: str) -> None:
        with self.lock:
            self.path = path
            try:
                with open(path, encoding="utf-8") as fh:
                    for key, phone in json.load(fh).items():
                        self.phones[key] = {"label": str(phone["label"]), "points": list(phone["points"]), "sharing": None, "listenOk": None, "blocked": ""}
            except (OSError, ValueError, KeyError, AttributeError, TypeError):
                pass

    def _save(self, force: bool = False) -> None:
        if not self.path or (not force and time.monotonic() - self.saved_at < 10):
            return
        self.saved_at = time.monotonic()
        data = {k: {"label": p["label"], "points": p["points"]} for k, p in self.phones.items() if not p["label"].startswith("Demo phone")}
        tmp = self.path + ".tmp"
        try:
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                json.dump(data, fh)
            os.replace(tmp, self.path)
        except OSError:
            pass

    # ---- child side -------------------------------------------------------------------------
    @staticmethod
    def key(token: str) -> str:
        return hashlib.sha256(token.encode()).hexdigest()[:12]

    def report(self, token: str, label: str, body: dict) -> dict | None:
        raw = body.get("points", [])
        if not isinstance(raw, list) or len(raw) > MAX_BATCH:
            return None
        now = time.time()
        fresh = [p for p in (clean_point(r, now) for r in raw) if p]
        with self.lock:
            phone = self.phones.setdefault(self.key(token), {"label": label, "points": [], "sharing": None, "listenOk": None, "blocked": ""})
            phone["label"] = label
            for field in ("sharing", "listenOk"):
                if isinstance(body.get(field), bool):
                    phone[field] = body[field]
            if body.get("blocked") in ("", "off", "saver"):
                phone["blocked"] = body["blocked"]
            if fresh:
                merged = {p["at"]: p for p in phone["points"] + fresh}  # late batches slot in by time
                phone["points"] = [merged[t] for t in sorted(merged) if t >= now - KEEP_SECONDS][-MAX_POINTS:]
                self._save()
        return {"accepted": len(fresh)}

    # ---- parent side ------------------------------------------------------------------------
    def view(self) -> list[dict]:
        now = time.time()
        with self.lock:
            result = []
            for key, phone in self.phones.items():
                points = [p for p in phone["points"] if p["at"] >= now - KEEP_SECONDS]
                route = [p for p in points if p["at"] >= now - ROUTE_SECONDS]
                step = max(1, math.ceil(len(route) / MAX_ROUTE_POINTS))
                result.append({"id": key, "label": phone["label"], "sharing": phone["sharing"], "listenOk": phone["listenOk"], "blocked": phone["blocked"],
                               "latest": points[-1] if points else None, "route": route[::-step][::-1],
                               "stops": find_stops(points)[-40:][::-1]})
            result.sort(key=lambda d: (d["latest"] is None, d["label"].startswith("Demo phone"), -(d["latest"] or {"at": 0})["at"]))
            return result

    def clear(self) -> None:
        with self.lock:
            for phone in self.phones.values():
                phone["points"] = []
            self._save(force=True)


class Listening:
    """One time-limited session. Chunks wait only in a small memory buffer until the parent's phone plays them."""

    def __init__(self) -> None:
        self.cond = threading.Condition()
        self.until = 0.0
        self.session = 0
        self.source: str | None = None
        self.chunks: collections.deque = collections.deque(maxlen=BUFFER_CHUNKS)
        self.sent = 0
        self.last_audio = 0.0

    def left(self) -> int:
        return max(0, math.ceil(self.until - time.monotonic()))

    def start(self, seconds) -> dict | None:
        if isinstance(seconds, bool) or not isinstance(seconds, int) or not 0 <= seconds <= LISTEN_MAX_SECONDS:
            return None
        with self.cond:
            self.until = time.monotonic() + seconds if seconds else 0.0
            self.session += 1
            self.source = None
            self.chunks.clear()
            self.last_audio = 0.0
            self.cond.notify_all()
            return self.state()

    def stop(self, session: int) -> None:
        with self.cond:
            if session == self.session:
                self.start(0)

    def state(self) -> dict:
        return {"secondsLeft": self.left(), "session": self.session,
                "hearing": self.left() > 0 and self.last_audio > 0 and time.monotonic() - self.last_audio < 3}

    def add(self, token: str, chunk: bytes) -> int:
        """Returns the seconds left; 0 tells the phone to close its microphone."""
        with self.cond:
            if not self.left() or not chunk or len(chunk) > MAX_CHUNK or len(chunk) % 2:
                return 0
            if self.source is None:
                self.source = token
            if self.source != token:
                return 0
            self.sent += 1
            self.chunks.append((self.sent, chunk))
            self.last_audio = time.monotonic()
            self.cond.notify_all()
            return self.left()

    def next_chunks(self, session: int, after: int, wait: float = 1.0) -> tuple[bool, list]:
        with self.cond:
            fresh = lambda: [c for c in self.chunks if c[0] > after]
            self.cond.wait_for(lambda: session != self.session or not self.left() or fresh(), timeout=wait)
            alive = session == self.session and self.left() > 0
            return alive, fresh() if alive else []
