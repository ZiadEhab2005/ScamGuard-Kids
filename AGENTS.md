# ScamGuard project instructions

## Phone verification

- After every app code change, build the debug APK, install it on Ziad's connected Android phone with `adb install -r`, launch ScamGuard, and exercise the changed flow on the phone.
- Check `adb devices` each time; do not assume a device serial. Prefer the phone Ziad has connected for the task.
- Preserve app data and saved alert history. Do not uninstall the app or clear app data/preferences unless Ziad explicitly asks.
- If the phone is locked or unavailable, report that the on-device check could not be completed and ask Ziad to make it available. Never bypass its lock screen or credentials.
