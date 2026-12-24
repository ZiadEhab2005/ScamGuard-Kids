#!/usr/bin/env python3
"""Checks the server inside a DEBUG build of the parent app, over USB. Nothing opens on the phone.
Usage: ANDROID_SERIAL=... python3 parent/tests/test_phone_server.py"""
import socket, atexit, base64, hashlib, hmac, http.client, json, secrets, subprocess, threading, time, urllib.error, urllib.request

PKG, PORT = "org.scamguard.parent", 18777
FOLDER = "/data/local/tmp/scamguard-check"
JPEG = b"\xff\xd8" + b"x" * 40 + b"\xff\xd9"
adb = lambda *a: subprocess.run(["adb", *a], capture_output=True, text=True).stdout
checks = 0


def ok(value, name):
    global checks
    checks += 1
    assert value, name


def call(method, path, body=None, headers=None, raw=None):
    data = raw if raw is not None else json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=8) as r:
            got = r.read(); code = r.status
    except urllib.error.HTTPError as e:
        got = e.read(); code = e.code
    return code, json.loads(got) if got[:1] == b"{" else got


def start():
    """Runs the installed app's server code in its own process: nothing opens on the phone and the app's data is untouched."""
    global running
    apk = adb("shell", "pm", "path", PKG).split(":", 1)[1].split()[0]
    running = subprocess.Popen(["adb", "shell", "-tt", f"CLASSPATH={apk} exec app_process / {PKG}.ServerCheck {FOLDER} {PORT} {token}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for _ in range(40):
        try:
            if call("GET", "/api/ping-hub")[0] == 200: return
        except OSError: pass
        time.sleep(0.25)
    raise SystemExit("the server did not start")


def stop():
    adb("shell", "pkill", "-9", "-f", f"{PKG}.ServerCheck")
    running.wait(5)


def clean():
    stop(); adb("shell", "rm", "-rf", FOLDER); adb("forward", "--remove", f"tcp:{PORT}")


running, token = None, secrets.token_hex(24)
adb("shell", "rm", "-rf", FOLDER); adb("forward", f"tcp:{PORT}", f"tcp:{PORT}")
start(); atexit.register(clean)
P = {"X-Parent-Key": token}
view = lambda: call("GET", "/api/parent/overview", headers=P)[1]

# no child linked: rules still work
ok(view()["child"]["devices"] == [] and view()["policy"]["dailyLimitMin"] == 120, "defaults without a child")
ok(call("POST", "/api/parent/policy", {"dailyLimitMin": 90, "bedStart": "25:00", "childAge": 99}, P)[1]["policy"]["dailyLimitMin"] == 90, "rules save without a child")
ok(view()["policy"]["bedStart"] == "21:00" and view()["policy"]["childAge"] == 10, "bad values ignored")
ok(call("GET", "/api/parent/overview")[0] == 403 and call("GET", "/api/child/sync")[0] == 401, "no key, no access")

# pairing
ok(call("POST", "/api/pair", {"code": ""})[0] == 403, "no code yet")
codes = call("POST", "/api/parent/codes", {}, P)[1]
paired = call("POST", "/api/pair", {"code": codes["childCode"]})[1]
C = {"Authorization": "Bearer " + paired["token"]}
ok(paired["id"] == call("GET", "/api/ping-hub")[1]["id"], "pairing names the server")
ok(call("POST", "/api/pair", {"code": codes["childCode"]})[0] == 403, "code works once")
V = {"X-Parent-Key": call("POST", "/api/parent/pair", {"code": codes["parentCode"]})[1]["token"]}
ok(call("GET", "/api/parent/overview", headers=V)[0] == 200, "second viewer")
ok(call("GET", "/api/parent/overview", headers={"X-Parent-Key": C["Authorization"][7:]})[0] == 403 and call("GET", "/api/child/sync", headers={"Authorization": "Bearer " + token})[0] == 401, "roles stay apart")

ok(call("GET", "/api/prove/abcdef0123")[1]["proof"] == hmac.new(paired["token"].encode(), b"abcdef0123", hashlib.sha256).hexdigest(), "server proves who it is")

# alerts
late = {"kind": "message", "category": "PII", "reason": "late", "at": int((time.time() - 3600) * 1000)}
first = call("POST", "/api/child/events", late, C)[1]
ok(first["id"] == call("POST", "/api/child/events", late, C)[1]["id"] and first["time"][:16] != time.strftime("%Y-%m-%dT%H:%M"), "a late alert keeps its time and is stored once")
event = {"kind": "message", "category": "SCAM_SIGNAL", "reason": "test", "message": "send me ur pässword", "terms": ["send me", 7], "snapshot": base64.b64encode(JPEG).decode()}
e = call("POST", "/api/child/events", event, C)[1]
ok(e["hasSnapshot"] and e["terms"] == ["send me"] and e["message"] == "send me ur pässword" and e["verdict"] is None, "alert stored whole")
ok(call("GET", f"/api/parent/events/{e['id']}/snapshot", headers=P)[1] == JPEG, "picture")
ok(not call("POST", "/api/child/events", {**event, "kind": "image", "category": "SENSITIVE_CONTENT"}, C)[1]["hasSnapshot"], "unblurred adult picture refused")
ok(call("POST", "/api/child/events", {"kind": "message", "category": "NOPE"}, C)[0] == 400, "unknown category")
ok(call("POST", f"/api/parent/events/{e['id']}/verdict", {"verdict": "maybe"}, P)[0] == 404 and call("POST", f"/api/parent/events/{e['id']}/verdict", {"verdict": "wrong"}, P)[0] == 200, "verdict")

# replies, time, lock
r = call("POST", "/api/child/replies", {"incoming": "a", "draft": "my password is x"}, C)[1]
ok(call("POST", f"/api/parent/replies/{r['id']}", {"decision": "denied", "note": "no"}, P)[1]["status"] == "denied", "reply denied")
ok(call("POST", f"/api/parent/replies/{r['id']}", {"decision": "approved"}, P)[0] == 409 and call("GET", f"/api/child/replies/{r['id']}", headers=C)[1]["note"] == "no", "decisions are final")
call("POST", "/api/parent/policy", {"locked": True}, P)
ok(call("GET", "/api/child/sync", headers=C)[1]["state"]["reason"] == "parent", "lock reaches the child")
t = call("POST", "/api/child/time-requests", {"minutes": 15}, C)[1]
call("POST", f"/api/parent/time-requests/{t['id']}", {"decision": "approved"}, P)
s = call("POST", "/api/child/usage", {"minutes": 100, "watching": True}, C)[1]
ok(not s["policy"]["locked"] and s["policy"]["bonusMin"] == 15 and s["usedMin"] == 100, "approved time unlocks")

# places
now = time.time()
pts = [{"lat": 10.0, "lng": 20.0, "acc": 15, "at": (now - 1500 + 60 * i) * 1000} for i in range(12)]
bad = [{**pts[0], "lat": 91}, {**pts[0], "lat": "10"}, {**pts[0], "at": 5}, "x"]
ok(call("POST", "/api/child/places", {"points": pts + bad, "sharing": True, "listenOk": True, "blocked": "saver"}, C)[1]["accepted"] == 12, "bad positions dropped")
phone = call("GET", "/api/parent/places", headers=P)[1]["phones"][0]
ok(phone["latest"]["at"] == max(p["at"] for p in phone["route"]) and len(phone["stops"]) == 1 and phone["blocked"] == "saver", "stops")

# live screen: parallel uploads while a viewer watches
c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=8); c.request("GET", "/api/parent/stream/" + token); stream = c.getresponse()
def upload():
    for _ in range(25): call("POST", "/api/frame", raw=JPEG, headers={**C, "Content-Type": "image/jpeg"})
many = [threading.Thread(target=upload) for _ in range(4)]; [m.start() for m in many]
ok(b"image/jpeg" in stream.read(300), "live stream"); [m.join() for m in many]
ok(call("GET", "/api/status", headers=P)[1]["live"], "live status"); c.close()

# several pictures on their way over one connection, as the child app sends them
pipe = socket.create_connection(("127.0.0.1", PORT), timeout=8)
one = f"POST /api/frame HTTP/1.1\r\nHost: x\r\nAuthorization: {C['Authorization']}\r\nContent-Type: image/jpeg\r\nContent-Length: {len(JPEG)}\r\n\r\n".encode() + JPEG
pipe.sendall(one * 6); answers = b""
while answers.count(b" 204 ") < 6: answers += pipe.recv(4096) or b" 204 " * 9
ok(answers.count(b" 204 ") == 6, "pictures share one connection"); pipe.close()

# listening
sound = lambda: call("POST", "/api/child/audio", raw=b"\x01\x02" * 100, headers=C)[1]["secondsLeft"]
ok(sound() == 0, "microphone stays closed until asked")
c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=8); c.request("GET", "/api/parent/listen/60", headers=P); listen = c.getresponse()
ok(call("GET", "/api/child/sync", headers=C)[1]["listenSeconds"] > 50 and sound() > 50 and b"\x01\x02" * 100 in listen.read(840), "sound arrives")
listen.close(); c.close()
end = time.time() + 6
while sound() and time.time() < end: time.sleep(0.2)
ok(sound() == 0, "hanging up closes the microphone")

# a killed app remembers everything
time.sleep(2.5); stop(); start()
v = view()
ok(v["policy"]["dailyLimitMin"] == 90 and v["usedMin"] == 100 and any(x["verdict"] == "wrong" for x in v["events"]) and v["child"]["devices"] == ["Child phone"], "restart keeps state")
ok(call("GET", "/api/child/sync", headers=C)[0] == 200 and len(call("GET", "/api/parent/places", headers=P)[1]["phones"][0]["stops"]) == 1, "restart keeps link and places")
call("POST", "/api/parent/unlink", {}, P)
ok(call("GET", "/api/child/sync", headers=C)[0] == 401, "unlinked")
print(f"parent phone server: {checks} checks passed")
