"""In-memory state and rules for the ScamGuard parent hub. No disk writes, everything is capped."""

from __future__ import annotations

import base64
import binascii
import hmac
import json
import os
import secrets
import threading
import time
from datetime import datetime

import policy as policy_rules

MAX_EVENTS = 200
MAX_SNAPSHOT_BYTES = 400_000
MAX_SNAPSHOT_TOTAL = 40_000_000
REPLY_TTL_SECONDS = 15 * 60
PAIR_WINDOW_SECONDS = 600
CATEGORIES = {"PII", "TRADING_SCAM", "SCAM_SIGNAL", "GROOMING_SIGNAL", "SENSITIVE_CONTENT", "WEB_THREAT", "ADULT_WEBSITE", "HELP_REQUEST"}
# Anything that may contain explicit imagery is only stored if the phone says it was blurred first.
BLUR_REQUIRED = {"SENSITIVE_CONTENT", "ADULT_WEBSITE"}
KINDS = {"message", "web", "image"}


def new_code() -> str:
    return f"{secrets.randbelow(100_000_000):08d}"


MAX_MESSAGE = 1500


def _clip(value, limit: int) -> str:
    return value.strip()[:limit] if isinstance(value, str) else ""


def _terms(value) -> list[str]:
    if not isinstance(value, list):
        return []
    return [t for t in (_clip(v, 200) for v in value[:8]) if t]


class Hub:
    def __init__(self, demo: bool = False) -> None:
        self.lock = threading.RLock()
        self.demo = demo
        self.console_token = secrets.token_urlsafe(24)
        self.child_tokens: dict[str, str] = {}      # token -> device label
        self.parent_tokens: set[str] = {self.console_token}
        self.child_code, self.parent_code = new_code(), new_code()
        self.codes_expire = time.monotonic() + PAIR_WINDOW_SECONDS
        self.failures: list[float] = []
        self.policy = dict(policy_rules.DEFAULT_POLICY)
        self.bonus_date = self.today()
        self.usage_date, self.usage = self.today(), {}   # device token -> minutes today
        self.watching: dict[str, bool] = {}   # device token -> is its screen check running
        self.events: list[dict] = []
        self.replies: dict[int, dict] = {}
        self.time_requests: list[dict] = []
        self.next_id = 1
        self.child_seen = 0.0
        self.snapshot_bytes = 0
        self.state_path: str | None = None

    # ---- optional persistence: only pairings, console link and rules survive a restart ----------
    def enable_persistence(self, path: str) -> None:
        """Keeps phones paired and the demo link stable across hub restarts (events/frames stay in memory)."""
        with self.lock:
            self.state_path = path
            try:
                with open(path, encoding="utf-8") as fh:
                    saved = json.load(fh)
                self.console_token = saved["console"]
                self.child_tokens = {k: str(v) for k, v in saved.get("children", {}).items()}
                self.parent_tokens = {self.console_token, *saved.get("parents", [])}
                self.policy = policy_rules.sanitize(saved.get("policy", {}), self.policy)
            except (OSError, ValueError, KeyError, AttributeError):
                pass
            self._save()

    def _save(self) -> None:
        if not self.state_path:
            return
        data = {"console": self.console_token,
                "children": {k: v for k, v in self.child_tokens.items() if not v.startswith("Demo phone")},
                "parents": [t for t in self.parent_tokens if t != self.console_token],
                "policy": self.policy}
        tmp = self.state_path + ".tmp"
        try:
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                json.dump(data, fh)
            os.replace(tmp, self.state_path)
        except OSError:
            pass

    # ---- identity -------------------------------------------------------------------------
    @staticmethod
    def today() -> str:
        return datetime.now().strftime("%Y-%m-%d")

    @staticmethod
    def now_min() -> int:
        now = datetime.now()
        return now.hour * 60 + now.minute

    def refresh_codes(self) -> dict:
        with self.lock:
            self.child_code, self.parent_code = new_code(), new_code()
            self.codes_expire = time.monotonic() + PAIR_WINDOW_SECONDS
            self.failures.clear()
            return {"childCode": self.child_code, "parentCode": self.parent_code, "expiresInSeconds": PAIR_WINDOW_SECONDS}

    def pair(self, role: str, code: str, label: str = "") -> str | None:
        """One-use code -> role token. Five wrong guesses lock pairing for a minute."""
        with self.lock:
            now = time.monotonic()
            self.failures = [t for t in self.failures if now - t < 60]
            if len(self.failures) >= 5:
                return None
            expected = self.child_code if role == "child" else self.parent_code
            if not expected or now >= self.codes_expire or not isinstance(code, str) or not hmac.compare_digest(code, expected):
                self.failures.append(now)
                return None
            token = secrets.token_urlsafe(32)
            if role == "child":
                self.child_tokens[token] = _clip(label, 40) or "Child phone"
                self.child_code = ""
            else:
                self.parent_tokens.add(token)
                self.parent_code = ""
            self._save()
            return token

    def child_label(self, token: str) -> str | None:
        with self.lock:
            for known, label in self.child_tokens.items():
                if hmac.compare_digest(known, token):
                    return label
        return None

    def is_parent(self, token: str) -> bool:
        with self.lock:
            return any(hmac.compare_digest(known, token) for known in self.parent_tokens)

    def add_demo_child(self, label: str = "Demo phone") -> str:
        with self.lock:
            token = secrets.token_urlsafe(32)
            self.child_tokens[token] = label
            return token

    # ---- policy and screen time -----------------------------------------------------------
    def _roll_day(self) -> None:
        today = self.today()
        if self.usage_date != today:
            self.usage_date, self.usage = today, {}
        if self.bonus_date != today:
            self.bonus_date = today
            self.policy["bonusMin"] = 0

    def used_for(self, token: str | None = None) -> int:
        """One device's minutes today, or (for the parent's overview) the busiest device's."""
        with self.lock:
            self._roll_day()
            return self.usage.get(token, 0) if token else max(self.usage.values(), default=0)

    def state(self, token: str | None = None) -> dict:
        with self.lock:
            return policy_rules.evaluate(self.policy, self.used_for(token), self.now_min())

    def reset_usage(self) -> None:
        with self.lock:
            self.usage = {}

    def set_policy(self, update: dict) -> dict:
        with self.lock:
            self._roll_day()
            self.policy = policy_rules.sanitize(update, self.policy)
            if not self.policy["locked"]:
                self.policy["lockReason"] = ""
            self._save()
            return dict(self.policy)

    def report_usage(self, token: str, minutes, watching=None) -> None:
        with self.lock:
            if isinstance(watching, bool):
                self.watching[token] = watching
        if isinstance(minutes, bool) or not isinstance(minutes, int) or not 0 <= minutes <= 1440:
            return
        with self.lock:
            self._roll_day()
            self.usage[token] = max(self.usage.get(token, 0), minutes)

    def touch_child(self) -> None:
        with self.lock:
            self.child_seen = time.monotonic()

    def sync_for_child(self, token: str | None = None) -> dict:
        with self.lock:
            self._roll_day()
            decided = [{"id": r["id"], "status": self._reply_status(r), "note": r["note"]} for r in list(self.replies.values())[-20:]]
            granted = [{"id": t["id"], "status": t["status"], "minutes": t["minutes"]} for t in self.time_requests[-10:]]
            return {"policy": dict(self.policy), "state": self.state(token), "usedMin": self.used_for(token), "date": self.usage_date,
                    "replies": decided, "timeRequests": granted}

    # ---- events (flagged messages, websites, images) --------------------------------------
    def add_event(self, body: dict, device: str) -> dict | None:
        category = body.get("category")
        kind = body.get("kind")
        if category not in CATEGORIES or kind not in KINDS:
            return None
        snapshot = None
        blurred = body.get("blurred") is True
        encoded = body.get("snapshot")
        if isinstance(encoded, str) and encoded and len(encoded) <= MAX_SNAPSHOT_BYTES * 4 // 3 + 8:
            try:
                raw = base64.b64decode(encoded, validate=True)
            except (binascii.Error, ValueError):
                raw = b""
            valid = 4 < len(raw) <= MAX_SNAPSHOT_BYTES and raw.startswith(b"\xff\xd8") and raw.endswith(b"\xff\xd9")
            if valid and (blurred or category not in BLUR_REQUIRED):
                snapshot = raw
        with self.lock:
            event = {"id": self.next_id, "kind": kind, "category": category, "reason": _clip(body.get("reason"), 200),
                     "excerpt": _clip(body.get("excerpt"), 160), "source": _clip(body.get("source"), 60),
                     "device": device, "time": datetime.now().astimezone().isoformat(timespec="seconds"),
                     "blurred": blurred, "ack": False,
                     "message": _clip(body.get("message"), MAX_MESSAGE), "terms": _terms(body.get("terms")), "verdict": None}
            self.next_id += 1
            if snapshot:
                event["_snapshot"] = snapshot
                self.snapshot_bytes += len(snapshot)
            self.events.insert(0, event)
            while len(self.events) > MAX_EVENTS or self.snapshot_bytes > MAX_SNAPSHOT_TOTAL:
                dropped = self.events.pop()
                self.snapshot_bytes -= len(dropped.get("_snapshot", b""))
            return self.public_event(event)

    @staticmethod
    def public_event(event: dict) -> dict:
        return {**{k: v for k, v in event.items() if not k.startswith("_")}, "hasSnapshot": "_snapshot" in event}

    def snapshot(self, event_id: int) -> bytes | None:
        with self.lock:
            for event in self.events:
                if event["id"] == event_id:
                    return event.get("_snapshot")
        return None

    def ack_event(self, event_id: int) -> bool:
        with self.lock:
            for event in self.events:
                if event["id"] == event_id:
                    event["ack"] = True
                    return True
        return False

    def judge_event(self, event_id: int, verdict) -> bool:
        """The parent says whether a flag was right. Judging an alert also marks it as seen."""
        if verdict not in ("correct", "wrong"):
            return False
        with self.lock:
            for event in self.events:
                if event["id"] == event_id:
                    event["verdict"], event["ack"] = verdict, True
                    return True
        return False

    # ---- reply approvals ------------------------------------------------------------------
    def _reply_status(self, reply: dict) -> str:
        if reply["status"] == "pending" and time.monotonic() - reply["createdMono"] > REPLY_TTL_SECONDS:
            reply["status"] = "expired"          # fail closed: an unanswered reply is not approved
        return reply["status"]

    def add_reply(self, body: dict, device: str) -> dict | None:
        draft = _clip(body.get("draft"), 500)
        if not draft:
            return None
        with self.lock:
            reply = {"id": self.next_id, "incoming": _clip(body.get("incoming"), 500), "draft": draft,
                     "category": body.get("category") if body.get("category") in CATEGORIES else "SCAM_SIGNAL",
                     "reason": _clip(body.get("reason"), 200), "device": device, "status": "pending", "note": "",
                     "time": datetime.now().astimezone().isoformat(timespec="seconds"), "createdMono": time.monotonic()}
            self.next_id += 1
            self.replies[reply["id"]] = reply
            while len(self.replies) > 100:
                self.replies.pop(next(iter(self.replies)))
            return self.public_reply(reply)

    def public_reply(self, reply: dict) -> dict:
        with self.lock:
            self._reply_status(reply)
            return {k: v for k, v in reply.items() if k != "createdMono"}

    def get_reply(self, reply_id: int) -> dict | None:
        with self.lock:
            reply = self.replies.get(reply_id)
            return self.public_reply(reply) if reply else None

    def decide_reply(self, reply_id: int, decision: str, note: str) -> dict | None:
        if decision not in ("approved", "denied"):
            return None
        with self.lock:
            reply = self.replies.get(reply_id)
            if not reply or self._reply_status(reply) != "pending":
                return None
            reply["status"], reply["note"] = decision, _clip(note, 200)
            return self.public_reply(reply)

    # ---- extra-time requests --------------------------------------------------------------
    def add_time_request(self, body: dict, device: str) -> dict | None:
        minutes = body.get("minutes")
        if isinstance(minutes, bool) or not isinstance(minutes, int) or not 5 <= minutes <= 120:
            return None
        with self.lock:
            if sum(1 for t in self.time_requests if t["status"] == "pending") >= 5:
                return None
            request = {"id": self.next_id, "minutes": minutes, "note": _clip(body.get("note"), 160), "device": device,
                       "status": "pending", "time": datetime.now().astimezone().isoformat(timespec="seconds")}
            self.next_id += 1
            self.time_requests.append(request)
            del self.time_requests[:-30]
            return dict(request)

    def decide_time_request(self, request_id: int, decision: str) -> dict | None:
        if decision not in ("approved", "denied"):
            return None
        with self.lock:
            for request in self.time_requests:
                if request["id"] == request_id and request["status"] == "pending":
                    request["status"] = decision
                    if decision == "approved":
                        self._roll_day()
                        self.policy["bonusMin"] = min(self.policy["bonusMin"] + request["minutes"], 600)
                        self.policy["locked"] = False  # approving a request from a parent-locked phone unlocks it
                    return dict(request)
        return None

    # ---- parent view ----------------------------------------------------------------------
    def overview(self) -> dict:
        with self.lock:
            self._roll_day()
            seen = time.monotonic() - self.child_seen if self.child_seen else None
            known = list(self.watching.values())
            return {"child": {"devices": sorted(set(self.child_tokens.values())), "lastSeenSeconds": seen,
                              "online": seen is not None and seen < 45,
                              "watching": (all(known) if known else None)},
                    "policy": dict(self.policy), "state": self.state(), "usedMin": self.used_for(),
                    "usageByDevice": {self.child_tokens.get(t, "?"): m for t, m in self.usage.items()},
                    "events": [self.public_event(e) for e in self.events[:60]],
                    "replies": [self.public_reply(r) for r in list(self.replies.values())[-30:]][::-1],
                    "timeRequests": [dict(t) for t in self.time_requests[-15:]][::-1],
                    "counts": {"unread": sum(1 for e in self.events if not e["ack"]),
                               "pendingReplies": sum(1 for r in self.replies.values() if self._reply_status(r) == "pending"),
                               "pendingTime": sum(1 for t in self.time_requests if t["status"] == "pending")},
                    "demo": self.demo}
