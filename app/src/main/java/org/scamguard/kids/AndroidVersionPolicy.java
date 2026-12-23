package org.scamguard.kids;

/** Version gates for Android APIs that affect capture and warning delivery. */
final class AndroidVersionPolicy {
    private AndroidVersionPolicy() { }

    static boolean usesTypedForegroundStart(int sdk) {
        return sdk >= 29;
    }

    static boolean canPostWarnings(int sdk, boolean notificationPermissionGranted) {
        return sdk < 33 || notificationPermissionGranted;
    }
}
