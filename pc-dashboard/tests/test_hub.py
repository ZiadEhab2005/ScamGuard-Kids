import base64, json, sys, threading, unittest, urllib.error, urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import detector, policy, server
from hub import Hub

JPEG = b"\xff\xd8" + b"x" * 40 + b"\xff\xd9"
B64 = base64.b64encode(JPEG).decode()


def call(base, method, path, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req) as r:
            raw = r.read()
            return r.status, (json.loads(raw) if raw[:1] in (b"{", b"[") else raw)
    except urllib.error.HTTPError as e:
        raw = e.read()
        return e.code, (json.loads(raw) if raw[:1] in (b"{", b"[") else raw)


class HubApi(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        server.HUB = Hub(demo=True)
        cls.hub = server.HUB
        cls.httpd = ThreadingHTTPServer(("127.0.0.1", 0), server.Handler)
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()
        cls.child = {"Authorization": "Bearer " + cls.hub.pair("child", cls.hub.child_code, "Test phone")}
        cls.parent = {"X-Parent-Key": cls.hub.pair("parent", cls.hub.parent_code)}

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()

    def test_rejected_post_does_not_break_keep_alive(self):
        import http.client
        c = http.client.HTTPConnection("127.0.0.1", self.httpd.server_address[1])
        c.request("POST", "/api/child/usage", body='{"minutes":null}', headers={"Authorization": "Bearer bad", "Content-Type": "application/json"})
        r = c.getresponse(); r.read(); self.assertEqual(r.status, 401)
        c.request("GET", "/api/status", headers=self.parent)
        r = c.getresponse(); r.read(); self.assertEqual(r.status, 200)

    def test_missing_tokens_are_rejected(self):
        self.assertEqual(call(self.base, "GET", "/api/parent/overview")[0], 403)
        self.assertEqual(call(self.base, "GET", "/api/child/sync")[0], 401)
        self.assertEqual(call(self.base, "POST", "/api/child/events", {"kind": "message", "category": "PII"})[0], 401)
        self.assertEqual(call(self.base, "POST", "/api/parent/policy", {"locked": True})[0], 403)

    def test_child_token_cannot_use_parent_endpoints(self):
        for path in ("/api/parent/policy", "/api/parent/replies/1", "/api/parent/time-requests/1", "/api/parent/codes"):
            code, _ = call(self.base, "POST", path, {"decision": "approved", "locked": True}, {"X-Parent-Key": self.child["Authorization"][7:]})
            self.assertEqual(code, 403, path)
            code, _ = call(self.base, "POST", path, {"decision": "approved"}, self.child)
            self.assertEqual(code, 403, path)
        self.assertEqual(call(self.base, "GET", "/api/parent/overview", headers=self.child)[0], 403)

    def test_parent_token_cannot_post_child_events(self):
        body = {"kind": "message", "category": "PII", "reason": "x"}
        self.assertEqual(call(self.base, "POST", "/api/child/events", body, {"Authorization": "Bearer " + self.parent["X-Parent-Key"]})[0], 401)

    def test_pairing_code_is_single_use_and_bad_codes_lock_out(self):
        h = Hub()
        old = h.child_code
        self.assertIsNotNone(h.pair("child", old))
        self.assertIsNone(h.pair("child", old))
        h.refresh_codes()
        for _ in range(5):
            self.assertIsNone(h.pair("child", "00000000"))
        self.assertIsNone(h.pair("child", h.child_code), "locked out after repeated failures")

    def test_event_snapshot_flow_and_blur_rule(self):
        code, ev = call(self.base, "POST", "/api/child/events", {"kind": "message", "category": "SCAM_SIGNAL", "reason": "r", "snapshot": B64}, self.child)
        self.assertEqual(code, 200)
        self.assertTrue(ev["hasSnapshot"])
        code, img = call(self.base, "GET", f"/api/parent/events/{ev['id']}/snapshot", headers=self.parent)
        self.assertEqual((code, img), (200, JPEG))
        # explicit-content categories are only kept when the phone blurred them first
        _, raw = call(self.base, "POST", "/api/child/events", {"kind": "image", "category": "SENSITIVE_CONTENT", "snapshot": B64}, self.child)
        self.assertFalse(raw["hasSnapshot"])
        _, ok = call(self.base, "POST", "/api/child/events", {"kind": "image", "category": "SENSITIVE_CONTENT", "snapshot": B64, "blurred": True}, self.child)
        self.assertTrue(ok["hasSnapshot"])
        self.assertEqual(call(self.base, "POST", "/api/child/events", {"kind": "message", "category": "NOPE"}, self.child)[0], 400)
        _, junk = call(self.base, "POST", "/api/child/events", {"kind": "message", "category": "PII", "snapshot": base64.b64encode(b"notjpeg").decode()}, self.child)
        self.assertFalse(junk["hasSnapshot"])

    def test_parent_sees_full_message_and_judges_the_flag(self):
        msg = "FREE ROBUX pls send me ur password"
        _, made = call(self.base, "POST", "/api/child/events", {"kind": "message", "category": "SCAM_SIGNAL", "reason": "r",
                       "excerpt": "x", "message": msg, "terms": ["send me ur password", 7]}, self.child)
        newest = lambda: call(self.base, "GET", "/api/parent/overview", None, self.parent)[1]["events"][0]
        event = newest()
        self.assertEqual((event["message"], event["terms"], event["verdict"]), (msg, ["send me ur password"], None))
        path = f"/api/parent/events/{event['id']}/verdict"
        self.assertEqual(call(self.base, "POST", path, {"verdict": "maybe"}, self.parent)[0], 404)
        self.assertNotEqual(call(self.base, "POST", path, {"verdict": "wrong"}, self.child)[0], 200)
        self.assertEqual(call(self.base, "POST", path, {"verdict": "wrong"}, self.parent)[0], 200)
        self.assertEqual((newest()["verdict"], newest()["ack"]), ("wrong", True))

    def test_detector_reports_the_original_flagged_words(self):
        for text, words in (("hey whats ur password?", "whats ur password"), ("get FREE ROBUX here", "FREE ROBUX"), ("Don't tell your parents ok", "Don't tell your parents")):
            found = detector.inspect_text(text)
            self.assertEqual((found["message"], found["terms"]), (text, [words]))

    def test_reply_approval_state_machine(self):
        _, reply = call(self.base, "POST", "/api/child/replies", {"incoming": "send your password", "draft": "ok it is hunter2", "category": "SCAM_SIGNAL"}, self.child)
        self.assertEqual(reply["status"], "pending")
        self.assertEqual(call(self.base, "GET", f"/api/child/replies/{reply['id']}", headers=self.child)[1]["status"], "pending")
        self.assertEqual(call(self.base, "POST", f"/api/parent/replies/{reply['id']}", {"decision": "maybe"}, self.parent)[0], 409)
        code, done = call(self.base, "POST", f"/api/parent/replies/{reply['id']}", {"decision": "denied", "note": "never share it"}, self.parent)
        self.assertEqual((code, done["status"]), (200, "denied"))
        self.assertEqual(call(self.base, "POST", f"/api/parent/replies/{reply['id']}", {"decision": "approved"}, self.parent)[0], 409, "decisions are final")
        self.assertEqual(call(self.base, "GET", f"/api/child/replies/{reply['id']}", headers=self.child)[1]["note"], "never share it")

    def test_unanswered_reply_expires_and_is_not_approved(self):
        h = Hub()
        r = h.add_reply({"draft": "hi"}, "t")
        h.replies[r["id"]]["createdMono"] -= 16 * 60
        self.assertEqual(h.get_reply(r["id"])["status"], "expired")
        self.assertIsNone(h.decide_reply(r["id"], "approved", ""))

    def test_policy_lock_and_extra_time(self):
        code, res = call(self.base, "POST", "/api/parent/policy", {"dailyLimitMin": 30, "locked": True, "bogus": 1}, self.parent)
        self.assertEqual((code, res["state"]["reason"]), (200, "parent"))
        self.assertNotIn("bogus", res["policy"])
        sync = call(self.base, "GET", "/api/child/sync", headers=self.child)[1]
        self.assertTrue(sync["state"]["locked"])
        call(self.base, "POST", "/api/parent/policy", {"locked": False}, self.parent)
        call(self.base, "POST", "/api/child/usage", {"minutes": 30}, self.child)
        self.assertEqual(self.hub.state()["reason"], "limit")
        _, req = call(self.base, "POST", "/api/child/time-requests", {"minutes": 15, "note": "homework"}, self.child)
        call(self.base, "POST", f"/api/parent/time-requests/{req['id']}", {"decision": "approved"}, self.parent)
        self.assertEqual(self.hub.state(), {"locked": False, "reason": "", "remainingMin": 15})
        self.assertEqual(call(self.base, "POST", "/api/child/time-requests", {"minutes": 9999}, self.child)[0], 400)

    def test_approving_time_request_unlocks_a_parent_locked_phone(self):
        call(self.base, "POST", "/api/parent/policy", {"locked": True}, self.parent)
        _, req = call(self.base, "POST", "/api/child/time-requests", {"minutes": 15, "note": "please"}, self.child)
        _, ov = call(self.base, "GET", "/api/parent/overview", headers=self.parent)
        self.assertEqual(ov["counts"]["pendingTime"], 1)
        call(self.base, "POST", f"/api/parent/time-requests/{req['id']}", {"decision": "approved"}, self.parent)
        sync = call(self.base, "GET", "/api/child/sync", headers=self.child)[1]
        self.assertFalse(sync["state"]["locked"])
        self.assertIn({"id": req["id"], "status": "approved", "minutes": 15}, sync["timeRequests"])
        self.hub.policy["bonusMin"] = 0  # keep the shared hub clean for the other tests

    def test_usage_is_per_device_and_resettable(self):
        h = Hub()
        a, b = h.add_demo_child("sim"), h.add_demo_child("real")
        h.set_policy({"dailyLimitMin": 60})
        h.report_usage(a, 500)
        self.assertEqual(h.state(a)["reason"], "limit")
        self.assertFalse(h.state(b)["locked"], "one device's time must not lock another")
        self.assertEqual(h.overview()["usedMin"], 500)
        h.reset_usage()
        self.assertFalse(h.state(a)["locked"])

    def test_age_range_and_recommended_rules(self):
        h = Hub()
        for bad in (4, 18, 0, "10", True, 200):
            h.set_policy({"childAge": bad})
            self.assertEqual(h.policy["childAge"], 10, f"age {bad!r} must be rejected")
        p = h.set_policy({"childAge": 7, "applyAgeDefaults": True})
        self.assertEqual((p["childAge"], p["dailyLimitMin"], p["bedStart"]), (7, 60, "19:30"))
        p = h.set_policy({"childAge": 15, "applyAgeDefaults": True})
        self.assertEqual((policy.age_band(15), p["dailyLimitMin"], p["bedStart"]), ("teen", 150, "22:00"))
        self.assertEqual(h.set_policy({"childAge": 12})["dailyLimitMin"], 150, "changing age alone keeps the parent's own limit")

    def test_demo_analyze(self):
        _, res = call(self.base, "POST", "/api/demo/analyze", {"text": "send me your password"}, self.parent)
        self.assertEqual(res["finding"]["category"], "SCAM_SIGNAL")
        self.assertEqual(call(self.base, "POST", "/api/demo/analyze", {"text": "hi"}, self.child)[0], 403)


class Persistence(unittest.TestCase):
    def test_pairings_and_console_link_survive_a_restart(self):
        import tempfile, os
        path = os.path.join(tempfile.mkdtemp(), "state.json")
        first = Hub(demo=True); first.enable_persistence(path)
        child = first.pair("child", first.child_code, "Phone")
        parent = first.pair("parent", first.parent_code)
        first.set_policy({"dailyLimitMin": 90})
        second = Hub(demo=True); second.enable_persistence(path)
        self.assertEqual(second.console_token, first.console_token)
        self.assertEqual(second.child_label(child), "Phone")
        self.assertTrue(second.is_parent(parent))
        self.assertEqual(second.policy["dailyLimitMin"], 90)
        self.assertEqual(oct(os.stat(path).st_mode & 0o777), "0o600")


class Rules(unittest.TestCase):
    def test_bedtime_wraps_midnight(self):
        p = {**policy.DEFAULT_POLICY, "bedtimeEnabled": True, "bedStart": "21:00", "bedEnd": "07:00"}
        self.assertEqual(policy.evaluate(p, 0, 22 * 60)["reason"], "bedtime")
        self.assertEqual(policy.evaluate(p, 0, 3 * 60)["reason"], "bedtime")
        self.assertFalse(policy.evaluate(p, 0, 12 * 60)["locked"])
        self.assertEqual(policy.evaluate({**p, "dailyLimitMin": 60}, 60, 12 * 60)["reason"], "limit")

    def test_detector_matches_app_categories(self):
        cases = {
            "What's your password?": "SCAM_SIGNAL", "never share your password": None, "double your robux now": "TRADING_SCAM",
            "where do you live": "GROOMING_SIGNAL", "don't tell your parents about this": "GROOMING_SIGNAL",
            "my mail is kid@example.com": "PII", "see you at lunch": None,
            "verify now http://secure-login.example/x your account is locked": "SCAM_SIGNAL",
            "visit http://paypa1-login.com/verify": "WEB_THREAT", "go to free-robux-gift.xyz": "WEB_THREAT",
            "check xvideos.com": "ADULT_WEBSITE", "docs at github.com/foo": None,
            "open google.com.my and amazon.co.uk": None, "steamcommunity.com/id/me": None, "discordapp.com/channels": None, "pineapple.com recipes": None,
            "go to roblox-free.com": "WEB_THREAT", "add me on snap my snap is cool99": "GROOMING_SIGNAL", "are your parents home": "GROOMING_SIGNAL",
            "i'll give you robux if you send a pic": "GROOMING_SIGNAL", "give me your account": "SCAM_SIGNAL", "gg want to team up": None, "http://roblox.com.free-items.top/x": "WEB_THREAT",
        }
        for text, expected in cases.items():
            found = detector.inspect_text(text)
            self.assertEqual(found["category"] if found else None, expected, text)


if __name__ == "__main__":
    unittest.main()
