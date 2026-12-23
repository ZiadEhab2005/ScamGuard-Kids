# ScamGuard Kids

Final-year project: an Android safety app for children, a parent companion app, and a PC hub with a web console.

## Repository layout

| Path | What it is |
|---|---|
| `app/` | Child app (`org.scamguard.kids`): on-device screen checking, warnings, blur, screen-time lock, Help |
| `parent/` | Parent app (`org.scamguard.parent`): alerts with snapshots, live screen view, reply approvals, time and lock controls |
| `demochat/` | Demo game-chat app (`org.scamguard.demochat`, "Blox Arena Chat") that posts random harmless and risky messages for demos |
| `pc-dashboard/` | Python (stdlib only) hub, web console and demo stage; `tests/` has the hub unit tests |
| `demo-site/` | Fake game chat used for demos |
| `landing/` | Presentation landing page (`index.html`, works offline) |
| `third_party/` | Third-party model sources and licences |
| `*.pdf`, `AI_MODEL.md` | Proposal, technical report, poster and model notes |

## Build and run

```
./gradlew :app:assembleDebug :parent:assembleDebug     # both APKs
./run-demo.sh                                          # start the hub and open the demo page
cd pc-dashboard && python3 -m unittest discover -s tests   # hub tests
bash app/src/test/run-scam-detector-tests.sh               # detector tests
```

Phone to hub over USB: `adb reverse tcp:8766 tcp:8766`.

---

# ScamGuard Kids — Android prototype

This is a local, visible proof of concept based on the ScamGuard Kids proposal. It demonstrates Android MediaProjection consent, on-device ML Kit text recognition, local safety rules, a bundled on-device AI model for the sample checker, a redacted alert list stored on the phone, and an optional USB-tunneled live PC view.

## Build

Requirements: Android 7.0 or newer (API 24), JDK 17, Android SDK platform 35, and Android build-tools 35.0.0. The Gradle wrapper downloads Gradle 8.11.1 when needed. After installing the SDK packages, build the debug APK with:

```bash
./gradlew assembleDebug
```

The APK output is `app/build/outputs/apk/debug/app-debug.apk`. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## Try it

1. Install and open ScamGuard Kids.
2. Use **Check a message** to check example text with the bundled GLiClass model. Its first run copies about 67 MB of model files into private app storage; the model runs offline and the text is not saved or uploaded.
3. Tap **Start screen check**, read the short disclosure, then accept Android's screen-capture prompt. During that approved session, ScamGuard checks visible text in any app you show. Android may let you share the whole screen or one app.
4. Notification warnings work without overlay access. To also show a dismissible warning over other apps, tap **Turn on pop-up warnings** in ScamGuard and grant Android's separate “display over other apps” permission.
5. Stop from the app or the ongoing notification. Alerts remain on this phone until cleared. If you want an adult to see them, tap **Share redacted summary with an adult** and choose where to send it.

## View the phone on your PC

This optional feature sends a low-resolution live screen preview to a page on the connected PC. It starts only after the phone user taps **Show screen on PC** and approves Android's capture prompt. The phone keeps an ongoing notification with **Stop PC view**. By default the host binds only to PC loopback (`--lan` changes that), receives frames through the USB debugging tunnel, and keeps only the latest frame in memory.

1. Connect the phone to this PC with USB debugging enabled.
2. From this repository, run `python3 pc-dashboard/server.py`. Keep its terminal open. It prints a private dashboard link and an 8-digit pairing code.
3. In another terminal, run `adb reverse tcp:8766 tcp:8766`.
4. Open the printed dashboard link on this PC. In ScamGuard, tap **Connect this PC**, enter the code, then tap **Show screen on PC**.
5. Stop sharing with **Stop PC view** on the phone or in its ongoing notification. Closing the PC host also ends the feed.

The code works once for 10 minutes. Restarting the PC host creates a new code, so pair again. Frames are scaled to at most 600 pixels wide (JPEG q65) and sent at about 22 frames per second on a Galaxy A7 (measured in Chrome); the hub pushes each frame to the page as an MJPEG stream the moment it arrives. A small heartbeat keeps an unchanged screen marked live; locking the phone clears the preview, and unlocking resumes it. If the USB link drops, the host clears the frame within six seconds. Live view does not upload screen text or save streamed frames. Use this only on a PC you trust.

## Age range

ScamGuard Kids is designed for ages **5–17**, from when children typically start using their own device. The parent sets the child's age (the hub rejects anything outside 5–17); it picks starting rules (young 5–8: 60 min/day, bed 19:30; child 9–12: 90 min, 20:30; teen 13–17: 150 min, 22:00) and word-blur strictness (under 13 also blurs mild words). Every value stays editable. Age is a convenience profile, not age verification.

## Parent companion, hub and demo

Three pieces share one protocol (`pc-dashboard/`):

- **Parent hub** (`pc-dashboard/server.py`, Python stdlib; alerts, pictures and sound stay in memory, pairings, rules and 7 days of places are kept in private files under `~/.cache`). Pairs devices with separate one-use codes, so a child token can never approve anything. Start it with `./run-demo.sh` (add `--also <address>` to accept phones on the PC's own hotspot, or `--lan` for every network).
- **Parent Android app** (`parent/`, `org.scamguard.parent`, no ML). Pair, view alerts with snapshots, approve/deny flagged replies and extra-time requests, set the daily limit, bedtime, and lock now. **Places** shows the live position, the route of the last 24 hours, stops of the last 7 days, and lets the parent listen to the sound around the phone.
- **Web console** (`/console/<token>`) is the same parent client in a browser, and **demo stage** (`/demo/<token>`) shows a simulated child phone next to it, so the whole flow can be presented without hardware. A real phone can pair at the same time.

Bad words on screen are covered by solid patches over the exact words (a click-through overlay; Android cannot truly blur other apps). Possible nudity still gets a full-screen blurred cover. Unchanged screens skip OCR and OCR runs on a downscaled frame to stay fast.

Child app: **Parent link** screen (pair, today's time, ask for more time, **Reply check**; also reachable via Android's Share menu). Flagged screen findings are uploaded with a snapshot; possible-nudity and adult-website snapshots are blurred on the phone before upload, and the hub refuses unblurred ones. New rules flag adult sites and look-alike/phishing links (`UrlSafety.java`).

Run: `./run-demo.sh`, open the printed demo URL; `adb reverse tcp:8766 tcp:8766` for real phones; build with `./gradlew assembleDebug :parent:assembleDebug`.

Honest limits of this prototype:

- **Location and listening are off by default and never hidden.** They are switched on in the child app (Parent link) and need Android's permissions. Listening always buzzes and shows a red banner on the child's phone, lasts at most 5 minutes (the app asks for 2), and is not recorded. Recording people without their knowledge is illegal in many places; there is deliberately no hidden mode.
- **Live position needs a connection to the hub.** Away from it, the phone stores up to 3,000 positions and sends them when it reconnects. Sharing keeps the phone awake, so it uses more battery, and Android's battery saver pauses positions while the screen is off (the parent app says so). Restarting the phone stops it until ScamGuard is opened again.
- **Map streets are optional.** They come from OpenStreetMap after the parent agrees, which tells that server roughly which area is viewed. "Open in Maps" hands the position to the phone's maps app.
- **Reply approval is a "reply check" step, not interception.** Android does not let a normal app read or hold back what is typed inside WhatsApp or other apps. The child pastes or shares the draft into ScamGuard; nothing is sent from other apps by ScamGuard. An unanswered request expires and counts as not approved.
- **Screen-time limits are an overlay, not an OS lock.** The child can still stop the guard service or revoke overlay permission; strong enforcement needs Android Enterprise / device-owner or Family Link. The cover always offers "ask for more time" and an emergency-call button. Time is device-wide screen-on time counted while the service runs.
- Text alerts send the full flagged message, unblurred, with the matched words, so the parent can judge the flag as Correct or Wrong. The answer is kept with the alert; it does not change the rules.
- Snapshots of flagged text screens may contain other private text from that screen and go to the parent. The child sees this in the Parent link screen. Only adult/nudity images are blurred.
- The hub is plain HTTP on loopback/LAN with bearer tokens; use `--lan` only on a network you trust. Data lives in memory and is lost when the hub stops.
- Parent push notifications only fire while the parent app is open; there is no cloud push.
- Web demo detection is an English-only Python port (`pc-dashboard/detector.py`).

Tests: `sh app/src/test/run-scam-detector-tests.sh` (147 checks) and `python3 -I -m unittest discover -s pc-dashboard/tests`.

## Privacy and prototype limits

- Screen capture runs only after a person starts it and approves Android's prompt. Android displays the active capture indicator/notification, and the user can stop it.
- The active, user-approved screen session can inspect visible text in any app shown on screen. Android may hide protected or obscured content, and OCR may not recognize some text.
- OCR and matching run on-device. Frames and ordinary recognized text are held only in memory; the PC view and the optional parent link (alerts, and location or live sound if switched on) use network access only to the hub address (loopback via ADB reverse, or a LAN address the parent types in). The app does not send data to an internet server or save screenshots, transcripts, or safe chat on the phone; after a parent link, snapshots of flagged items are held by the hub in memory.
- Likely scam signals produce a notification and, when separately allowed, a dismissible overlay with a suggested next step. Android or another app may prevent that overlay from appearing. The overlay does not lock the screen or stop typing; a warning is a prompt to review, not a verdict or an automatic block.
- The local alert list stores only a category, a brief reason, a generic redacted signal, and a timestamp. It does not store the message, sender, or source app. It reaches a parent only if the child has linked to a parent hub (see Parent companion below).
- Without a parent link, sharing is manual through Android's chooser and includes only alert summaries. With a link, alerts go to the parent hub on the PC/LAN, never to an internet service.
- OCR checks ML Kit's text blocks and lines directly, reading new rows first and the whole screen once it rests; frame-to-frame scroll tracking moves the word covers with the text. Phone speed, animations, tiny text, and protected screens can still cause misses.
- The active screen check uses deterministic rules for password, security-code, bank-detail, home-location, and intimate-image requests, plus urgent account links, prize-fee requests, suspicious investment promises, in-game trade patterns, and personal information. Rules can miss differently worded messages or flag harmless lookalikes.
- ScamGuard does not analyze its own controls or saved-alert list while its app is in front, to avoid triggering itself; PC live view still shows that screen.
- The AI model is used only by **Try a sample**; it does not classify captured screen text or automatically create alerts.
- The bundled GLiClass-Edge model is a general English zero-shot text classifier, not a child-safety model. Its label score is relative to the labels shown, not a calibrated chance. It has not been evaluated for grooming or child-chat detection. It may miss harmful messages or flag harmless ones; talk to a trusted adult if something feels wrong.
- This build does not include the proposal's trained MobileBERT model, calibrated child-safety thresholds, or cloud tier. The parent app is a prototype that talks to a PC hub, not a cloud service.
- Rules can miss harmful content or flag harmless content. This prototype is not a safety guarantee and should not be used as the only protection.

Without a parent link, ScamGuard does not lock the phone, block another app, or remotely control a child's session. With a link, the parent's screen-time rules raise a full-screen cover (see limits below).

See [AI_MODEL.md](AI_MODEL.md) for model provenance, limits, and included licenses.

## Local detector checks

Run the dependency-free detector regression checks with a JDK:

```bash
sh app/src/test/run-scam-detector-tests.sh
```
