package org.scamguard.parent;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

/** The Places tab: where the child's phone is now, where it has been, and what can be heard around it. */
final class PlacesPanel {
    private static final int LISTEN_SECONDS = 120;
    private final Activity activity;
    private final Ui ui;
    private final HubApi api;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    final ScrollView view;
    private final RouteMap map;
    private final TextView where, when, soundStatus;
    private final Button listen, open, streets;
    private final ProgressBar level;
    private final LinearLayout stopList;
    private boolean visible;
    private SoundStream sound;
    private JSONObject phone;
    private String lastStops = "";

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            api.get("/api/parent/places", (status, json) -> {
                if (status == 200 && json != null) {
                    JSONArray phones = json.optJSONArray("phones");
                    show(phones == null ? null : phones.optJSONObject(0));
                } else if (status == 0) when.setText("Can't reach the child's phone link. Trying again…");
            });
            main.postDelayed(this, 4_000);
        }
    };

    PlacesPanel(Activity activity, Ui ui, HubApi api) {
        this.activity = activity;
        this.ui = ui;
        this.api = api;
        prefs = activity.getSharedPreferences("places", Context.MODE_PRIVATE);
        view = new ScrollView(activity);
        view.setVerticalScrollBarEnabled(false);
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(20));
        view.addView(page);

        LinearLayout now = ui.card();
        where = ui.text("Location", 18, Ui.INK, true);
        when = ui.text("Loading…", 13, Ui.MUTED, false);
        now.addView(where);
        now.addView(when, ui.wrap(2));
        map = new RouteMap(activity);
        LinearLayout.LayoutParams mp = ui.wrap(10);
        mp.height = ui.dp(250);
        now.addView(map, mp);
        LinearLayout buttons = ui.row();
        open = ui.button("Open in Maps", Ui.TEAL, Color.WHITE);
        open.setOnClickListener(v -> openMaps(phone == null ? null : phone.optJSONObject("latest")));
        buttons.addView(open, ui.weight(2));
        streets = ui.button("", Ui.MINT, Ui.TEAL_DARK);
        streets.setOnClickListener(v -> askForStreets());
        buttons.addView(streets, ui.weight(2));
        now.addView(buttons, ui.wrap(10));
        page.addView(now);
        applyStreets();

        LinearLayout hear = ui.card();
        hear.addView(ui.text("Listen around the phone", 18, Ui.INK, true));
        soundStatus = ui.text("", 13, Ui.MUTED, false);
        hear.addView(soundStatus, ui.wrap(2));
        level = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        level.setMax(100);
        level.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        level.setVisibility(View.GONE);
        hear.addView(level, ui.wrap(8));
        listen = ui.button("", Ui.TEAL, Color.WHITE);
        listen.setOnClickListener(v -> { if (sound == null) startListening(); else stopListening(); });
        hear.addView(listen, ui.wrap(10));
        page.addView(hear, ui.wrap(12));
        idleSound();

        LinearLayout been = ui.card();
        been.addView(ui.text("Where they have been", 18, Ui.INK, true));
        been.addView(ui.text("Places where the phone stayed 5 minutes or more, last 7 days. Tap one to see it on a map.", 13, Ui.MUTED, false), ui.wrap(2));
        stopList = ui.column();
        been.addView(stopList, ui.wrap(6));
        Button clear = ui.button("Delete location history", Ui.RED_SOFT, Ui.RED);
        clear.setOnClickListener(v -> new android.app.AlertDialog.Builder(activity).setTitle("Delete location history?")
                .setMessage("All saved places are removed. This can't be undone.")
                .setPositiveButton("Delete", (d, w) -> api.post("/api/parent/places/clear", new JSONObject(), (status, json) -> { main.removeCallbacks(refresh); refresh.run(); }))
                .setNegativeButton("Keep", null).show());
        been.addView(clear, ui.wrap(12));
        page.addView(been, ui.wrap(12));
    }

    void setVisible(boolean on) {
        view.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on == visible) return;
        visible = on;
        main.removeCallbacks(refresh);
        if (on) main.post(refresh); else stopListening();
    }

    private void show(JSONObject child) {
        phone = child;
        JSONObject latest = child == null ? null : child.optJSONObject("latest");
        boolean off = child == null || child.isNull("sharing") ? latest == null : !child.optBoolean("sharing");
        long age = latest == null ? 0 : System.currentTimeMillis() / 1000 - latest.optLong("at");
        where.setText(off ? "Location sharing is off" : latest == null ? "Waiting for the first position…" : age < 360 ? "Live location" : "Last known location");
        String hint = "On the child's phone open Parent link and tap “Share my location with my parent”.";
        when.setText(latest == null ? hint : "Updated " + time(latest.optLong("at")) + " · accurate to about " + latest.optInt("acc") + " m" + (off ? "\n" + hint : ""));
        String blocked = child == null || off ? "" : child.optString("blocked");
        if (blocked.equals("saver")) when.append("\nBattery saver is on, so location pauses while the child's screen is off.");
        else if (blocked.equals("off")) when.append("\nLocation is switched off in the child's phone settings.");
        open.setEnabled(latest != null);
        map.setVisibility(latest == null ? View.GONE : View.VISIBLE);
        ((View) open.getParent()).setVisibility(latest == null ? View.GONE : View.VISIBLE);
        if (child != null) map.show(child);
        if (sound == null) idleSound();

        JSONArray stops = child == null ? new JSONArray() : child.optJSONArray("stops");
        if (stops.toString().equals(lastStops)) return;
        lastStops = stops.toString();
        stopList.removeAllViews();
        if (stops.length() == 0) stopList.addView(ui.text("No longer stops yet.", 14, Ui.MUTED, false));
        String day = "";
        for (int i = 0; i < stops.length(); i++) {
            JSONObject stop = stops.optJSONObject(i);
            long from = stop.optLong("from"), to = stop.optLong("to"), minutes = (to - from) / 60;
            String thisDay = DateFormat.format("EEEE d MMM", from * 1000).toString();
            if (!thisDay.equals(day)) stopList.addView(ui.text(day = thisDay, 12, Ui.MUTED, true), ui.wrap(8));
            LinearLayout row = ui.row();
            row.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
            row.setBackground(ui.shape(Ui.BG, 12, 0));
            row.addView(ui.chip(String.valueOf(i + 1), Color.WHITE, Ui.PURPLE));
            TextView label = ui.text(DateFormat.format("HH:mm", from * 1000) + " – " + DateFormat.format("HH:mm", to * 1000)
                    + "   ·   " + (minutes >= 60 ? minutes / 60 + " h " : "") + minutes % 60 + " min", 15, Ui.INK, false);
            label.setPadding(ui.dp(10), 0, 0, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(ui.text("Map ›", 13, Ui.TEAL_DARK, true));
            row.setOnClickListener(v -> openMaps(stop));
            stopList.addView(row, ui.wrap(6));
        }
    }

    private static String time(long seconds) {
        long age = System.currentTimeMillis() / 1000 - seconds;
        return age < 60 ? "just now" : age < 3600 ? age / 60 + " min ago" : DateFormat.format("EEE HH:mm", seconds * 1000).toString();
    }

    private void openMaps(JSONObject place) {
        if (place == null) return;
        String at = place.optDouble("lat") + "," + place.optDouble("lng");
        try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + at + "?q=" + at))); }
        catch (android.content.ActivityNotFoundException noMaps) { when.setText("No maps app on this phone. Position: " + at); }
    }

    private void askForStreets() {
        if (prefs.getBoolean("streets", false)) { prefs.edit().putBoolean("streets", false).apply(); applyStreets(); return; }
        new android.app.AlertDialog.Builder(activity).setTitle("Show streets?")
                .setMessage("Street pictures are downloaded from OpenStreetMap, which can then see roughly which area you are looking at. Needs internet.")
                .setPositiveButton("Show streets", (d, w) -> { prefs.edit().putBoolean("streets", true).apply(); applyStreets(); })
                .setNegativeButton("Not now", null).show();
    }

    private void applyStreets() {
        boolean on = prefs.getBoolean("streets", false);
        map.setStreets(on);
        streets.setText(on ? "Hide streets" : "Show streets");
    }

    // ---- listening ------------------------------------------------------------------------
    private void idleSound() {
        boolean ready = phone != null && phone.optBoolean("listenOk");
        soundStatus.setText(ready ? "The child's phone buzzes and shows a red banner while you listen. Sound is live only and never saved."
                : "Off. On the child's phone open Parent link and tap “Allow my parent to listen”.");
        listen.setText("Listen for 2 minutes");
        listen.setEnabled(ready);
        listen.setBackground(ui.shape(ready ? Ui.TEAL : 0xFFB9C9C6, 14, 0));
        level.setVisibility(View.GONE);
    }

    private void startListening() {
        soundStatus.setText("Opening the microphone…");
        listen.setText("Stop listening");
        listen.setBackground(ui.shape(Ui.RED, 14, 0));
        level.setProgress(0);
        level.setVisibility(View.VISIBLE);
        activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        SoundStream[] mine = new SoundStream[1];
        mine[0] = sound = new SoundStream(api, LISTEN_SECONDS, new SoundStream.Listener() {
            @Override public void level(float loudness, boolean hearing) {
                if (sound != mine[0]) return;
                if (hearing) soundStatus.setText("● Live sound from the child's phone");
                level.setProgress(Math.round(loudness * 100));
            }
            @Override public void ended(boolean reached) { if (sound == mine[0]) { stopListening(); if (!reached) soundStatus.setText("Couldn't connect. Try again."); } }
        });
    }

    private void stopListening() {
        activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (sound != null) sound.stop();
        sound = null;
        idleSound();
    }
}
