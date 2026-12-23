package org.scamguard.kids;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Persists only redacted findings; ordinary OCR text is never written to disk. */
final class AlertStore {
    private static final String PREFS = "local_safety_alerts";
    private static final String ITEMS = "items";
    private static final int MAX_ALERTS = 100;
    private AlertStore() { }

    static synchronized void add(Context context, ScamDetector.Finding finding) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray old;
        try { old = new JSONArray(prefs.getString(ITEMS, "[]")); }
        catch (Exception ignored) { old = new JSONArray(); }
        JSONArray next = new JSONArray();
        try {
            JSONObject row = new JSONObject();
            row.put("category", ScamDetector.displayName(finding.category));
            row.put("reason", ScamWarning.historyReason(finding));
            row.put("excerpt", finding.excerpt);
            row.put("time", new SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(new Date()));
            next.put(row);
            for (int i = 0; i < old.length() && i < MAX_ALERTS - 1; i++) {
                JSONObject previous = old.optJSONObject(i);
                if (previous != null) next.put(previous);
            }
        } catch (Exception ignored) { }
        if (!prefs.edit().putString(ITEMS, next.toString()).commit()) {
            Log.e("ScamGuard", "Could not save the safety alert history");
        }
    }

    static synchronized JSONArray get(Context context) {
        try { return new JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ITEMS, "[]")); }
        catch (Exception ignored) { return new JSONArray(); }
    }

    static synchronized void clear(Context context) {
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(ITEMS).commit()) {
            Log.e("ScamGuard", "Could not clear the safety alert history");
        }
    }
}
