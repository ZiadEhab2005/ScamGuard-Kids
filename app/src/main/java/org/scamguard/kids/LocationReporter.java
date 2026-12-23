package org.scamguard.kids;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Shares the phone's position with the linked parent while the child's "share my location" switch is on.
 * Points wait on the phone while the parent's side is out of reach and are sent, with their real times, later.
 */
final class LocationReporter implements LocationListener {
    private static final long UPDATE_MS = 15_000, REST_POINT_MS = 4 * 60_000;
    private static final int MOVED_M = 25, MAX_WAITING = 3_000, BATCH = 150;

    private final Context context;
    private final LocationManager manager;
    private JSONArray waiting;
    private Location lastKept;
    private long lastGpsAt;
    private boolean running, sending;

    LocationReporter(Context context) {
        this.context = context.getApplicationContext();
        manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        try { waiting = new JSONArray(GuardService.prefs(context).getString("waiting_places", "[]")); }
        catch (Exception damaged) { waiting = new JSONArray(); }
    }

    static boolean permitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    static boolean isOn(Context context) { return GuardService.prefs(context).getBoolean("share_location", false) && permitted(context); }

    /** Main thread; call again whenever the switch or the permission may have changed. */
    void update() {
        boolean wanted = isOn(context) && manager != null;
        if (wanted == running) return;
        running = wanted;
        if (!wanted) {
            if (manager != null) manager.removeUpdates(this);
            waiting = new JSONArray();
            save();
            return;
        }
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                manager.requestLocationUpdates(provider, UPDATE_MS, 0, this, Looper.getMainLooper());
                Location last = manager.getLastKnownLocation(provider);
                if (last != null && System.currentTimeMillis() - last.getTime() < 10 * 60_000) onLocationChanged(last);
            } catch (RuntimeException missingProvider) { /* this phone lacks it; the other one still works */ }
        }
    }

    void stop() { if (running && manager != null) manager.removeUpdates(this); running = false; save(); }

    @Override public void onLocationChanged(Location now) {
        boolean gps = LocationManager.GPS_PROVIDER.equals(now.getProvider());
        if (gps) lastGpsAt = SystemClock.elapsedRealtime();
        else if (lastGpsAt != 0 && SystemClock.elapsedRealtime() - lastGpsAt < 90_000) return; // rougher than what we have
        if (now.getAccuracy() > 2_000) return;
        // At rest one point every few minutes is enough; a move counts once it is larger than the measuring error.
        if (lastKept != null && now.getTime() - lastKept.getTime() < REST_POINT_MS
                && now.distanceTo(lastKept) < Math.max(MOVED_M, now.getAccuracy())
                && !(now.getAccuracy() * 2 < lastKept.getAccuracy())) return;
        lastKept = now;
        try {
            waiting.put(new JSONObject().put("lat", now.getLatitude()).put("lng", now.getLongitude())
                    .put("acc", now.getAccuracy()).put("at", now.getTime()));
        } catch (Exception impossible) { return; }
        while (waiting.length() > MAX_WAITING) waiting.remove(0);
        save();
        send();
    }

    /** Sends what is waiting plus the state of the two switches; also called regularly with nothing waiting. */
    void send() {
        if (sending) return;
        sending = true;
        JSONArray batch = new JSONArray();
        for (int i = 0; i < Math.min(BATCH, waiting.length()); i++) batch.put(waiting.opt(i));
        HubClient.postPlaces(context, batch, isOn(context), blocked(), ParentListening.isAllowed(context), result -> {
            sending = false;
            if (result == null || !result.has("accepted")) return;
            for (int i = 0; i < batch.length() && waiting.length() > 0; i++) waiting.remove(0);
            save();
            if (waiting.length() > 0) send();
        });
    }

    /** Why the phone gives no positions although sharing is on: "off", "saver", or empty. */
    private String blocked() {
        if (manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER) && !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return "off";
        android.os.PowerManager power = (android.os.PowerManager) context.getSystemService(Context.POWER_SERVICE);
        // Battery saver makes Android withhold positions, usually whenever the screen is off.
        return power != null && power.isPowerSaveMode() && (android.os.Build.VERSION.SDK_INT < 28
                || power.getLocationPowerSaveMode() != android.os.PowerManager.LOCATION_MODE_NO_CHANGE) ? "saver" : "";
    }

    private void save() { GuardService.prefs(context).edit().putString("waiting_places", waiting.toString()).apply(); }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onProviderDisabled(String provider) { }
}
