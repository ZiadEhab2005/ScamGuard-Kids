# ScamGuard Kids

Final-year project: an Android safety app for children, and a parent companion app. The two phones talk directly to each other; no computer or internet service is needed. A PC page exists only for presenting.

## Repository layout

| Path | What it is |
|---|---|
| `app/` | Child app (`org.scamguard.kids`): on-device screen checking, warnings, blur, screen-time lock, Help |
| `parent/` | Parent app (`org.scamguard.parent`): the server the child phone links to, alerts with snapshots, live screen view, reply approvals, time and lock controls |
| `demochat/` | Demo game-chat app (`org.scamguard.demochat`, "Blox Arena Chat") that posts random harmless and risky messages for demos |
| `pc-dashboard/` | Presenter page (Python, stdlib only): simulator, and a live mirror of the real parent phone; `tests/` has its unit tests |
| `demo-site/` | Fake game chat used for demos |
| `landing/` | Presentation landing page (`index.html`, works offline) |
| `third_party/` | Third-party model sources and licences |
| `*.pdf`, `AI_MODEL.md` | Proposal, technical report, poster and model notes |

## Build and run

```
./gradlew :app:assembleDebug :parent:assembleDebug     # both APKs
./run-demo.sh                                          # presenter page (optional)
cd pc-dashboard && python3 -m unittest discover -s tests   # presenter page tests
bash app/src/test/run-scam-detector-tests.sh               # detector tests
python3 parent/tests/test_phone_server.py                   # parent app server, on a USB-connected phone
```

## Link the two phones

1. Put both phones on the same Wi-Fi or hotspot (one phone may be the hotspot). Some school and office networks stop phones from reaching each other; use a hotspot there.
2. Parent app: tap **Show link code**.
3. ScamGuard Kids: **Open parent link**, type the code, tap **Link to parent**. The parent's phone is found by itself; if not, type the address shown next to the code.

When the parent phone's address changes later, the child app finds it again and checks that it is the same phone before sending anything.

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

## Show the screen to the parent

Live view starts only after the child taps **Show my screen to my parent** and approves Android's capture prompt. The phone keeps an ongoing notification with **Stop showing**. Frames are scaled to at most 720 pixels wide, only the latest one is held in memory, and the picture disappears within six seconds if the connection drops.

## Age range

ScamGuard Kids is designed for ages **5–17**, from when children typically start using their own device. The parent sets the child's age (anything outside 5–17 is rejected); it picks starting rules (young 5–8: 60 min/day, bed 19:30; child 9–12: 90 min, 20:30; teen 13–17: 150 min, 22:00) and word-blur strictness (under 13 also blurs mild words). Every value stays editable. Age is a convenience profile, not age verification.

## Parent companion and presenter page

- **Parent app** (`parent/`, no ML). `FamilyService` keeps a small server (`FamilyServer`, port 8777) running on the parent's phone, also while the app is closed and after a restart. It stores rules, alerts with pictures, requests and 7 days of places in the app's private folder. Every screen works from that, so rules can be changed while the child's phone is away; it picks them up when it reconnects. **Places** shows the live position, the last 24 hours, stops of the last 7 days, and lets the parent listen to the sound around the phone.
- **Child app**: **Parent link** screen (link, today's time, ask for more time, **Reply check**; also in Android's Share menu). Alerts made while the parent is out of reach wait on the phone (up to 40) and arrive later with their original time.
- **Presenter page** (`./run-demo.sh`, not needed by the apps): a simulated child next to the parent view. To show the real phones, open **Controls → Show this app on another screen** in the parent app and type its address and code into the page.

Child and parent have separate secret tokens from one-use codes, so a child token can never approve anything. Pictures of possible nudity and adult websites are blurred on the child's phone, and the parent app refuses unblurred ones.

Bad words on screen are covered by solid patches over the exact words (a click-through overlay; Android cannot truly blur other apps). Possible nudity still gets a full-screen blurred cover. Unchanged screens skip OCR and OCR runs on a downscaled frame to stay fast.

Links to adult and look-alike/phishing sites are flagged by `UrlSafety.java`.

Honest limits of this prototype:

- **Location and listening are off by default and never hidden.** They are switched on in the child app (Parent link) and need Android's permissions. Listening always buzzes and shows a red banner on the child's phone, lasts at most 5 minutes (the app asks for 2), and is not recorded. Recording people without their knowledge is illegal in many places; there is deliberately no hidden mode.
- **The phones must be able to reach each other.** There is no internet relay, so when child and parent are in different places nothing arrives live. The child phone keeps the last rules, holds alerts, and stores up to 3,000 positions and sends them when it reconnects. Sharing keeps the phone awake, so it uses more battery, and Android's battery saver pauses positions while the screen is off (the parent app says so). Restarting the phone stops it until ScamGuard is opened again.
- **Map streets are optional.** They come from OpenStreetMap after the parent agrees, which tells that server roughly which area is viewed. "Open in Maps" hands the position to the phone's maps app.
- **Reply approval is a "reply check" step, not interception.** Android does not let a normal app read or hold back what is typed inside WhatsApp or other apps. The child pastes or shares the draft into ScamGuard; nothing is sent from other apps by ScamGuard. An unanswered request expires and counts as not approved.
- **Screen-time limits are an overlay, not an OS lock.** The child can still stop the guard service or revoke overlay permission; strong enforcement needs Android Enterprise / device-owner or Family Link. The cover always offers "ask for more time" and an emergency-call button. Time is device-wide screen-on time counted while the service runs.
- Text alerts send the full flagged message, unblurred, with the matched words, so the parent can judge the flag as Correct or Wrong. The answer is kept with the alert; it does not change the rules.
- Snapshots of flagged text screens may contain other private text from that screen and go to the parent. The child sees this in the Parent link screen. Only adult/nudity images are blurred.
- The link is plain HTTP with secret tokens. Someone on the same Wi-Fi with the right tools could read it, so use a home network or your own hotspot, not public Wi-Fi.
- Alerts show as notifications while the parent app's background service runs. Some phones stop background apps to save power; the parent app offers to be exempted.
- Web demo detection is an English-only Python port (`pc-dashboard/detector.py`).

Tests: `sh app/src/test/run-scam-detector-tests.sh` (147 checks) and `python3 -I -m unittest discover -s pc-dashboard/tests`.

## Privacy and prototype limits

- Screen capture runs only after a person starts it and approves Android's prompt. Android displays the active capture indicator/notification, and the user can stop it.
- The active, user-approved screen session can inspect visible text in any app shown on screen. Android may hide protected or obscured content, and OCR may not recognize some text.
- OCR and matching run on-device. Frames and ordinary recognized text are held only in memory; the optional parent link (alerts, live screen, and location or live sound if switched on) uses the network only to reach the parent's phone. The app does not send data to an internet server or save screenshots, transcripts, or safe chat on the phone; after a parent link, snapshots of flagged items are kept in the parent app's private storage, and wait in the child app's private storage until delivered.
- Likely scam signals produce a notification and, when separately allowed, a dismissible overlay with a suggested next step. Android or another app may prevent that overlay from appearing. The overlay does not lock the screen or stop typing; a warning is a prompt to review, not a verdict or an automatic block.
- The local alert list stores only a category, a brief reason, a generic redacted signal, and a timestamp. It does not store the message, sender, or source app. It reaches a parent only if the child has linked to a parent (see Parent companion below).
- Without a parent link, sharing is manual through Android's chooser and includes only alert summaries. With a link, alerts go to the parent's phone, never to an internet service.
- OCR checks ML Kit's text blocks and lines directly, reading new rows first and the whole screen once it rests; frame-to-frame scroll tracking moves the word covers with the text. Phone speed, animations, tiny text, and protected screens can still cause misses.
- The active screen check uses deterministic rules for password, security-code, bank-detail, home-location, and intimate-image requests, plus urgent account links, prize-fee requests, suspicious investment promises, in-game trade patterns, and personal information. Rules can miss differently worded messages or flag harmless lookalikes.
- ScamGuard does not analyze its own controls or saved-alert list while its app is in front, to avoid triggering itself; the live view still shows that screen.
- The AI model is used only by **Try a sample**; it does not classify captured screen text or automatically create alerts.
- The bundled GLiClass-Edge model is a general English zero-shot text classifier, not a child-safety model. Its label score is relative to the labels shown, not a calibrated chance. It has not been evaluated for grooming or child-chat detection. It may miss harmful messages or flag harmless ones; talk to a trusted adult if something feels wrong.
- This build does not include the proposal's trained MobileBERT model, calibrated child-safety thresholds, or cloud tier. The parent app is a prototype that links two phones directly, not a cloud service.
- Rules can miss harmful content or flag harmless content. This prototype is not a safety guarantee and should not be used as the only protection.

Without a parent link, ScamGuard does not lock the phone, block another app, or remotely control a child's session. With a link, the parent's screen-time rules raise a full-screen cover (see limits below).

See [AI_MODEL.md](AI_MODEL.md) for model provenance, limits, and included licenses.

## Local detector checks

Run the dependency-free detector regression checks with a JDK:

```bash
sh app/src/test/run-scam-detector-tests.sh
```
