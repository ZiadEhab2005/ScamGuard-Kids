# PC live view acceptance criteria

- The PC hosts a local-only browser page that displays the connected phone screen and refreshes while sharing is active.
- Pairing requires a short-lived code printed by the PC host; the phone stores the returned session token locally.
- A person must explicitly start PC sharing on the phone after Android screen-capture consent. A visible ongoing notification includes a stop action.
- Stopping PC sharing immediately stops frame uploads. Stopping the screen check also stops sharing.
- A static screen stays marked live while the phone is awake; locking the phone clears the preview, and unlocking resumes it.
- The host keeps only the latest frame in memory and never writes screenshots or screen text to disk.
- If the phone or USB connection disappears, the host clears the frame after six seconds.
- The page and API bind to loopback only; the phone reaches them through `adb reverse` over the connected USB debugging session.
- The preview targets up to 15 frames per second at a maximum width of 416 pixels, and the page fetches each new frame in one request over reusable HTTP connections.
- The phone build installs without clearing app data, and the host pairing and live-frame flow can be exercised locally.
