#!/bin/sh
# Starts the parent hub with the two-app demo stage. Add --lan to let a parent phone on the same Wi-Fi reach it.
# Every USB-connected phone gets the tunnel (a plain `adb reverse` fails with two phones attached).
for serial in $(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1}'); do
    adb -s "$serial" reverse tcp:8766 tcp:8766 >/dev/null && echo "adb reverse set for $serial"
done
# Note: restarting the hub forgets all pairings, so phones must pair again.
cd "$(dirname "$0")/pc-dashboard" && exec python3 -u server.py --demo "$@"
