package org.scamguard.parent;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.SpannableString;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

/** ScamGuard Parent: pair with the hub, review alerts, watch the child's screen live, approve replies, set screen time. */
public final class MainActivity extends Activity {
    private static final String[][] TABS = {{"alerts", "Alerts"}, {"live", "Live"}, {"approvals", "Approvals"}, {"controls", "Controls"}, {"places", "Places"}};
    private final Handler main = new Handler(Looper.getMainLooper());
    private Ui ui;
    private HubApi api;
    private LinearLayout page, body, nav;
    private ScrollView scroll;
    private View livePanel;
    private PlacesPanel places;
    private TextView headerStatus, liveChip, livePlaceholder, liveToggle;
    private View statusDot;
    private ImageView liveImage;
    private final TextView[] badges = new TextView[TABS.length];
    private final TextView[] navLabels = new TextView[TABS.length];
    private final View[] navPills = new View[TABS.length];
    private String tab = "alerts", lastSig = "";
    private JSONObject overview;
    private int lastUnread = -1, lastPending = -1, editedLimit = -1, frames, shownFps;
    private boolean polling, livePaused;
    private long lastFrameAt;
    private LiveStream live;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!polling) return;
            api.get("/api/parent/overview", (status, json) -> {
                if (status == 200 && json != null) { overview = json; render(); notifyIfNew(json); }
                else if (status == 403) { showPairing("This phone is no longer linked. Pair again."); return; }
                else if (headerStatus != null) { headerStatus.setText("Hub unreachable · retrying…"); statusDot.setBackground(ui.shape(Ui.AMBER, 8, 0)); }
            });
            main.postDelayed(this, 2_000);
        }
    };

    private final Runnable liveTick = new Runnable() {
        @Override public void run() {
            if (!tab.equals("live") || liveChip == null) return;
            boolean fresh = SystemClock.elapsedRealtime() - lastFrameAt < 2_500;
            shownFps = frames; frames = 0;
            if (livePaused) setChip("PAUSED", Ui.MUTED, 0xFFE9EEED);
            else if (fresh) setChip("● LIVE · " + shownFps + " fps", Ui.GREEN, 0xFFDDF5E7);
            else { setChip("CONNECTING…", Ui.AMBER, Ui.AMBER_SOFT); }
            livePlaceholder.setVisibility(fresh && !livePaused ? View.GONE : (liveImage.getDrawable() == null ? View.VISIBLE : View.GONE));
            if (!fresh && !livePaused && liveImage.getDrawable() == null)
                livePlaceholder.setText(overview != null && watching() ? "Waiting for the child's screen…" : "Screen check is off on the child's phone.\nAsk them to tap “Start screen check”, then “Show screen on PC”.");
            main.postDelayed(this, 1_000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        api = new HubApi(this);
        getWindow().setStatusBarColor(Ui.TEAL_DARK);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("parent", "Child safety alerts", NotificationManager.IMPORTANCE_HIGH));
        if (api.linked()) showMain(); else showPairing("");
    }

    @Override protected void onResume() { super.onResume(); if (api.linked()) { startPolling(); updateLive(); if (places != null) places.setVisible(tab.equals("places")); } }
    @Override protected void onPause() { super.onPause(); polling = false; main.removeCallbacks(poll); stopLive(); if (places != null) places.setVisible(false); }

    private void startPolling() { if (polling) return; polling = true; main.post(poll); }
    private boolean watching() {
        JSONObject child = overview == null ? null : overview.optJSONObject("child");
        return child != null && child.optBoolean("online") && child.optBoolean("watching", true);
    }

    // ---- pairing ------------------------------------------------------------------------
    private void showPairing(String message) {
        polling = false; stopLive();
        if (places != null) { places.setVisible(false); places = null; }
        getWindow().setStatusBarColor(Ui.TEAL_DARK);
        LinearLayout root = ui.column();
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.TEAL_DARK, Ui.TEAL}));
        root.setPadding(ui.dp(24), ui.dp(60), ui.dp(24), ui.dp(24));
        TextView logo = ui.text("🛡", 44, Color.WHITE, true);
        root.addView(logo);
        root.addView(ui.text("ScamGuard Parent", 30, Color.WHITE, true));
        TextView sub = ui.text("See what your child sees, approve risky replies and set healthy limits.", 15, 0xFFD3EEEA, false);
        sub.setPadding(0, ui.dp(4), 0, ui.dp(20));
        root.addView(sub);
        LinearLayout card = ui.card();
        card.addView(ui.text("Link this phone", 18, Ui.INK, true));
        card.addView(ui.text("Open the parent hub on your PC and type the 8-digit parent code.", 14, Ui.MUTED, false));
        TextView note = ui.text(message, 14, Ui.RED, false);
        EditText address = ui.input("Hub address", api.url(), InputType.TYPE_TEXT_VARIATION_URI);
        EditText code = ui.input("8-digit parent code from the hub", "", InputType.TYPE_CLASS_NUMBER);
        card.addView(address, ui.wrap(12));
        card.addView(code, ui.wrap(8));
        card.addView(note, ui.wrap(6));
        Button go = ui.button("Pair", Ui.TEAL, Color.WHITE);
        go.setOnClickListener(v -> api.pair(address.getText().toString(), code.getText().toString(), (status, json) -> {
            if (status == 200) showMain(); else note.setText(status == 0 ? "Can't reach the hub. Is it running (and adb reverse set)?" : "Wrong or expired code.");
        }));
        card.addView(go, ui.wrap(8));
        root.addView(card, ui.wrap(0));
        setContentView(root);
    }

    // ---- shell: header, content, bottom navigation ---------------------------------------
    private void showMain() {
        getWindow().setStatusBarColor(Ui.TEAL_DARK);
        page = ui.column();
        page.setBackgroundColor(Ui.BG);
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(16));
        GradientDrawable hb = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.TEAL_DARK, Ui.TEAL});
        hb.setCornerRadii(new float[]{0, 0, 0, 0, ui.dp(22), ui.dp(22), ui.dp(22), ui.dp(22)});
        header.setBackground(hb);
        header.setElevation(ui.dp(4));
        LinearLayout titles = ui.column();
        titles.addView(ui.text("ScamGuard Parent", 20, Color.WHITE, true));
        LinearLayout statusRow = ui.row();
        statusDot = new View(this);
        statusDot.setBackground(ui.shape(0xFF9AB5B1, 8, 0));
        statusRow.addView(statusDot, new LinearLayout.LayoutParams(ui.dp(9), ui.dp(9)));
        headerStatus = ui.text("Connecting…", 13, 0xFFD3EEEA, false);
        headerStatus.setPadding(ui.dp(7), 0, 0, 0);
        statusRow.addView(headerStatus);
        titles.addView(statusRow, ui.wrap(2));
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(header);

        FrameLayout content = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        body = ui.column();
        body.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(20));
        scroll.addView(body);
        content.addView(scroll);
        livePanel = buildLivePanel();
        content.addView(livePanel);
        places = new PlacesPanel(this, ui, api);
        content.addView(places.view);
        page.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(buildNav());
        setContentView(page);
        setTab(tab);
        startPolling();
    }

    private View buildNav() {
        nav = ui.row();
        nav.setBackgroundColor(Color.WHITE);
        nav.setElevation(ui.dp(8));
        nav.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        for (int i = 0; i < TABS.length; i++) {
            final String id = TABS[i][0];
            FrameLayout cell = new FrameLayout(this);
            TextView label = ui.text(TABS[i][1], 13, Ui.MUTED, true);
            label.setGravity(Gravity.CENTER);
            label.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(12));
            cell.addView(label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView badge = ui.text("", 10, Color.WHITE, true);
            badge.setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1));
            badge.setBackground(ui.shape(Ui.RED, 10, 0));
            badge.setVisibility(View.GONE);
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            bp.topMargin = ui.dp(2); bp.rightMargin = ui.dp(6);
            cell.addView(badge, bp);
            navLabels[i] = label; badges[i] = badge; navPills[i] = cell;
            cell.setOnClickListener(v -> { releaseFocus(); setTab(id); });
            nav.addView(cell, ui.weight(3));
        }
        return nav;
    }

    private void setTab(String id) {
        tab = id;
        for (int i = 0; i < TABS.length; i++) {
            boolean on = TABS[i][0].equals(id);
            navLabels[i].setTextColor(on ? Ui.TEAL_DARK : Ui.MUTED);
            navPills[i].setBackground(on ? ui.shape(Ui.MINT, 14, 0) : null);
        }
        boolean isLive = id.equals("live");
        livePanel.setVisibility(isLive ? View.VISIBLE : View.GONE);
        places.setVisible(id.equals("places"));
        scroll.setVisibility(isLive || id.equals("places") ? View.GONE : View.VISIBLE);
        scroll.scrollTo(0, 0);
        updateLive();
        lastSig = "";
        render();
    }

    // ---- live view ------------------------------------------------------------------------
    private View buildLivePanel() {
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(ui.shape(0xFF0B1B19, 22, 0));
        frame.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        liveImage = new ImageView(this);
        liveImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frame.addView(liveImage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        livePlaceholder = ui.text("Waiting for the child's screen…", 15, 0xFFB7CCC9, false);
        livePlaceholder.setGravity(Gravity.CENTER);
        livePlaceholder.setPadding(ui.dp(30), 0, ui.dp(30), 0);
        frame.addView(livePlaceholder, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        liveChip = ui.chip("CONNECTING…", Ui.AMBER, Ui.AMBER_SOFT);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        cp.topMargin = ui.dp(12); cp.leftMargin = ui.dp(12);
        frame.addView(liveChip, cp);
        panel.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        liveToggle = ui.button("Pause", Ui.MINT, Ui.TEAL_DARK);
        liveToggle.setOnClickListener(v -> { livePaused = !livePaused; liveToggle.setText(livePaused ? "Resume" : "Pause"); updateLive(); });
        panel.addView(liveToggle, ui.wrap(10));
        TextView hint = ui.text("Live from the child's phone through the hub. Adult content is covered on the child's screen first.", 12, Ui.MUTED, false);
        hint.setGravity(Gravity.CENTER);
        panel.addView(hint, ui.wrap(6));
        return panel;
    }

    private void setChip(String s, int fg, int bg) { liveChip.setText(s); liveChip.setTextColor(fg); liveChip.setBackground(ui.shape(bg, 20, 0)); }

    private void updateLive() {
        main.removeCallbacks(liveTick);
        if (tab.equals("live") && !livePaused && api.linked() && polling) {
            if (live == null) live = new LiveStream(api, new LiveStream.Listener() {
                @Override public void frame(Bitmap bitmap) { lastFrameAt = SystemClock.elapsedRealtime(); frames++; liveImage.setImageBitmap(bitmap); }
                @Override public void expired() { showPairing("This phone is no longer linked. Pair again."); }
            });
            live.start();
        } else stopLive();
        if (tab.equals("live")) main.post(liveTick);
    }

    private void stopLive() { main.removeCallbacks(liveTick); if (live != null) live.stop(); live = null; }

    // ---- polling + incremental render ----------------------------------------------------
    private void render() {
        if (body == null || overview == null) return;
        JSONObject child = overview.optJSONObject("child"), counts = overview.optJSONObject("counts");
        boolean online = child != null && child.optBoolean("online");
        boolean any = child != null && child.optJSONArray("devices") != null && child.optJSONArray("devices").length() > 0;
        boolean off = online && child.has("watching") && !child.isNull("watching") && !child.optBoolean("watching");
        headerStatus.setText(online ? (off ? "Child phone online · screen check OFF" : "Child phone online · watching") : any ? "Child phone offline" : "No child phone linked");
        statusDot.setBackground(ui.shape(online ? (off ? 0xFFFFC857 : 0xFF58E39A) : 0xFFFF8A7A, 8, 0));
        setBadge(0, counts.optInt("unread"));
        setBadge(2, counts.optInt("pendingReplies") + counts.optInt("pendingTime"));
        // The overview changes every poll (last-seen seconds); only rebuild the cards when something real changed.
        String sig;
        try { JSONObject copy = new JSONObject(overview.toString()); copy.getJSONObject("child").remove("lastSeenSeconds"); sig = tab + editedLimit + copy; }
        catch (Exception e) { sig = String.valueOf(System.nanoTime()); }
        if (sig.equals(lastSig) || tab.equals("live") || tab.equals("places")) return;
        if (body.findFocus() instanceof EditText) return;  // don't rebuild while the parent is typing
        lastSig = sig;
        int y = scroll.getScrollY();
        body.removeAllViews();
        if (tab.equals("alerts")) renderAlerts(); else if (tab.equals("approvals")) renderApprovals(); else renderControls();
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void setBadge(int i, int n) { badges[i].setVisibility(n > 0 ? View.VISIBLE : View.GONE); badges[i].setText(String.valueOf(n)); }
    private void rebuild() { lastSig = ""; render(); }

    private TextView empty(String title, String hint) {
        TextView t = ui.text(title + "\n" + hint, 14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(ui.dp(24), ui.dp(60), ui.dp(24), ui.dp(24));
        return t;
    }

    private void renderAlerts() {
        JSONArray events = overview.optJSONArray("events");
        if (events.length() == 0) { body.addView(empty("All quiet", "Flagged messages, websites and pictures show up here with a snapshot.")); return; }
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.optJSONObject(i);
            String category = e.optString("category");
            LinearLayout card = ui.card();
            LinearLayout top = ui.row();
            top.addView(ui.chip(label(category), Ui.categoryFg(category), Ui.categoryBg(category)));
            TextView time = ui.text(shortTime(e.optString("time")), 12, Ui.MUTED, false);
            time.setGravity(Gravity.END);
            top.addView(time, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(top);
            card.addView(ui.text(e.optString("reason"), 16, Ui.INK, true), ui.wrap(8));
            String message = e.optString("message");
            if (!message.isEmpty()) {
                JSONArray terms = e.optJSONArray("terms");
                card.addView(ui.text("FULL MESSAGE", 11, Ui.MUTED, true), ui.wrap(10));
                TextView full = ui.text("", 16, Ui.INK, false);
                full.setText(highlight(message, terms));
                full.setTextIsSelectable(true);
                full.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
                full.setBackground(ui.shape(Ui.BG, 12, 0));
                card.addView(full, ui.wrap(4));
                if (terms != null && terms.length() > 0) {
                    StringBuilder words = new StringBuilder("Flagged words: ");
                    for (int t = 0; t < terms.length(); t++) words.append(t == 0 ? "“" : ", “").append(terms.optString(t)).append("”");
                    card.addView(ui.text(words.toString(), 13, Ui.RED, true), ui.wrap(6));
                }
            } else if (!e.optString("excerpt").isEmpty()) {
                TextView quote = ui.text("“" + e.optString("excerpt") + "”", 14, Ui.MUTED, false);
                quote.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
                quote.setBackground(ui.shape(Ui.BG, 10, 0));
                card.addView(quote, ui.wrap(6));
            }
            if (e.optBoolean("hasSnapshot")) {
                ImageView image = new ImageView(this);
                image.setAdjustViewBounds(true);
                image.setMaxHeight(ui.dp(280));
                image.setBackground(ui.shape(0xFF0B1B19, 14, 0));
                image.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
                card.addView(image, ui.wrap(10));
                api.snapshot(e.optInt("id"), (Bitmap bitmap) -> { if (bitmap != null) image.setImageBitmap(bitmap); });
            }
            if (e.optBoolean("blurred")) card.addView(ui.text("The picture was blurred on the phone before sending.", 12, Ui.MUTED, false), ui.wrap(6));
            if (!category.equals("HELP_REQUEST")) verdictButtons(card, e);
            if (!e.optBoolean("ack")) {
                Button seen = ui.button("Mark as seen", Ui.MINT, Ui.TEAL_DARK);
                seen.setOnClickListener(v -> api.post("/api/parent/events/" + e.optInt("id") + "/ack", new JSONObject(), (s, j) -> refreshNow()));
                card.addView(seen, ui.wrap(10));
            }
            body.addView(card, ui.wrap(i == 0 ? 0 : 12));
        }
    }

    /** Marks every flagged phrase inside the full message. */
    private static CharSequence highlight(String message, JSONArray terms) {
        SpannableString styled = new SpannableString(message);
        String lower = message.toLowerCase(Locale.ROOT);
        for (int t = 0; terms != null && t < terms.length() && lower.length() == message.length(); t++) {
            String term = terms.optString(t).toLowerCase(Locale.ROOT);
            for (int at = lower.indexOf(term); !term.isEmpty() && at >= 0; at = lower.indexOf(term, at + term.length())) {
                int end = at + term.length();
                styled.setSpan(new BackgroundColorSpan(0xFFFFD9D4), at, end, 0);
                styled.setSpan(new ForegroundColorSpan(0xFFA3261A), at, end, 0);
                styled.setSpan(new StyleSpan(Typeface.BOLD), at, end, 0);
            }
        }
        return styled;
    }

    private void verdictButtons(LinearLayout card, JSONObject e) {
        String verdict = e.isNull("verdict") ? "" : e.optString("verdict");
        boolean right = verdict.equals("correct"), wrong = verdict.equals("wrong");
        card.addView(ui.text(right ? "You said this flag is correct" : wrong ? "You said this flag is wrong" : "Was this flag right?", 13, Ui.MUTED, true), ui.wrap(12));
        LinearLayout row = ui.row();
        Button yes = ui.button("✓ Correct", right ? Ui.TEAL : Ui.MINT, right ? Color.WHITE : Ui.TEAL_DARK);
        Button no = ui.button("✕ Wrong", wrong ? Ui.RED : Ui.RED_SOFT, wrong ? Color.WHITE : Ui.RED);
        yes.setOnClickListener(v -> judge(e.optInt("id"), "correct"));
        no.setOnClickListener(v -> judge(e.optInt("id"), "wrong"));
        row.addView(yes, ui.weight(3));
        row.addView(no, ui.weight(3));
        card.addView(row, ui.wrap(6));
    }

    private void judge(int id, String verdict) {
        try {
            api.post("/api/parent/events/" + id + "/verdict", new JSONObject().put("verdict", verdict), (status, reply) -> {
                if (status != 200) android.widget.Toast.makeText(this, "Could not save your answer. Try again.", android.widget.Toast.LENGTH_SHORT).show();
                refreshNow();
            });
        } catch (org.json.JSONException ignored) { }
    }

    private void renderApprovals() {
        JSONArray replies = overview.optJSONArray("replies"), times = overview.optJSONArray("timeRequests");
        body.addView(ui.title("Reply requests"));
        if (replies.length() == 0) body.addView(ui.text("Nothing waiting.", 14, Ui.MUTED, false));
        for (int i = 0; i < replies.length(); i++) {
            JSONObject r = replies.optJSONObject(i);
            LinearLayout card = ui.card();
            card.addView(ui.chip(label(r.optString("category")), Ui.categoryFg(r.optString("category")), Ui.categoryBg(r.optString("category"))));
            if (!r.optString("incoming").isEmpty()) card.addView(ui.text("They received: " + r.optString("incoming"), 14, Ui.MUTED, false), ui.wrap(8));
            card.addView(ui.text("They want to send:", 12, Ui.MUTED, false), ui.wrap(8));
            card.addView(ui.text(r.optString("draft"), 16, Ui.INK, true));
            decisionButtons(card, "/api/parent/replies/" + r.optInt("id"), r.optString("status"), true);
            body.addView(card, ui.wrap(10));
        }
        body.addView(ui.title("More-time requests"), ui.wrap(16));
        if (times.length() == 0) body.addView(ui.text("Nothing waiting.", 14, Ui.MUTED, false));
        for (int i = 0; i < times.length(); i++) {
            JSONObject t = times.optJSONObject(i);
            LinearLayout card = ui.card();
            card.addView(ui.text("Asks for " + t.optInt("minutes") + " more minutes", 16, Ui.INK, true));
            if (!t.optString("note").isEmpty()) card.addView(ui.text(t.optString("note"), 14, Ui.MUTED, false));
            decisionButtons(card, "/api/parent/time-requests/" + t.optInt("id"), t.optString("status"), false);
            body.addView(card, ui.wrap(10));
        }
    }

    private void decisionButtons(LinearLayout card, String path, String status, boolean withNote) {
        if (!status.equals("pending")) {
            boolean ok = status.equals("approved");
            card.addView(ui.chip(ok ? "Approved" : status.equals("denied") ? "Not allowed" : "Expired (not sent)", ok ? Ui.GREEN : Ui.MUTED, ok ? 0xFFDDF5E7 : 0xFFE9EEED), ui.wrap(10));
            return;
        }
        EditText note = ui.input("Optional message to your child", "", InputType.TYPE_CLASS_TEXT);
        if (withNote) card.addView(note, ui.wrap(10));
        LinearLayout row = ui.row();
        Button yes = ui.button("Approve", Ui.TEAL, Color.WHITE), no = ui.button("Don't allow", Ui.RED_SOFT, Ui.RED);
        yes.setOnClickListener(v -> decide(path, "approved", note.getText().toString()));
        no.setOnClickListener(v -> decide(path, "denied", note.getText().toString()));
        row.addView(yes, ui.weight(3));
        row.addView(no, ui.weight(3));
        card.addView(row, ui.wrap(10));
    }

    private void releaseFocus() {
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        View f = getCurrentFocus();
        if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
        if (body != null) { body.setFocusableInTouchMode(true); body.requestFocus(); }
    }

    private void decide(String path, String decision, String note) {
        releaseFocus();
        try { api.post(path, new JSONObject().put("decision", decision).put("note", note), (s, j) -> refreshNow()); }
        catch (Exception ignored) { }
    }

    private void renderControls() {
        JSONObject p = overview.optJSONObject("policy"), s = overview.optJSONObject("state");
        int limit = editedLimit >= 0 ? editedLimit : p.optInt("dailyLimitMin");
        int total = p.optInt("dailyLimitMin") + p.optInt("bonusMin"), used = overview.optInt("usedMin");
        LinearLayout today = ui.card();
        today.addView(ui.text("Screen time today", 13, Ui.MUTED, false));
        today.addView(ui.text(used + " of " + total + " min", 26, Ui.INK, true));
        today.addView(bar(total == 0 ? 1f : Math.min(1f, used / (float) total), s.optBoolean("locked")), ui.wrap(8));
        today.addView(ui.text(s.optBoolean("locked") ? "Phone is locked (" + s.optString("reason") + ")" : s.optInt("remainingMin") + " min left", 14, s.optBoolean("locked") ? Ui.RED : Ui.MUTED, false), ui.wrap(8));
        body.addView(today);

        boolean locked = p.optBoolean("locked");
        Button lock = ui.button(locked ? "Unlock phone" : "Lock phone now", locked ? Ui.TEAL : Ui.RED, Color.WHITE);
        lock.setOnClickListener(v -> postPolicy("locked", !locked));
        body.addView(lock, ui.wrap(12));

        LinearLayout limitCard = ui.card();
        limitCard.addView(ui.text("Daily limit: " + limit + " min", 17, Ui.INK, true));
        LinearLayout row = ui.row();
        Button minus = ui.button("− 15", Ui.MINT, Ui.TEAL_DARK), plus = ui.button("+ 15", Ui.MINT, Ui.TEAL_DARK), save = ui.button("Save", Ui.TEAL, Color.WHITE);
        minus.setOnClickListener(v -> { editedLimit = Math.max(0, limit - 15); rebuild(); });
        plus.setOnClickListener(v -> { editedLimit = Math.min(480, limit + 15); rebuild(); });
        save.setOnClickListener(v -> postPolicy("dailyLimitMin", limit));
        row.addView(minus, ui.weight(3)); row.addView(plus, ui.weight(3)); row.addView(save, ui.weight(3));
        limitCard.addView(row, ui.wrap(10));
        body.addView(limitCard, ui.wrap(12));

        LinearLayout ageCard = ui.card();
        int age = p.optInt("childAge", 10);
        ageCard.addView(ui.text("Child's age: " + age, 17, Ui.INK, true));
        ageCard.addView(ui.text("The app is built for ages 5–17 and tunes its warnings to the age.", 13, Ui.MUTED, false));
        LinearLayout ageRow = ui.row();
        Button ageMinus = ui.button("− 1", Ui.MINT, Ui.TEAL_DARK), agePlus = ui.button("+ 1", Ui.MINT, Ui.TEAL_DARK), ageApply = ui.button("Apply age defaults", Ui.TEAL, Color.WHITE);
        ageMinus.setOnClickListener(v -> postPolicy("childAge", Math.max(5, age - 1)));
        agePlus.setOnClickListener(v -> postPolicy("childAge", Math.min(17, age + 1)));
        ageApply.setOnClickListener(v -> { try { api.post("/api/parent/policy", new JSONObject().put("childAge", age).put("applyAgeDefaults", true), (st, j) -> { editedLimit = -1; refreshNow(); }); } catch (Exception ignored) { } });
        ageRow.addView(ageMinus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));
        ageRow.addView(agePlus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));
        ageRow.addView(ageApply, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
        ageCard.addView(ageRow, ui.wrap(10));
        boolean blur = p.optBoolean("blurBadWords", true);
        Button words = ui.button(blur ? "Bad-word blur: ON (tap to turn off)" : "Bad-word blur: OFF (tap to turn on)", Ui.MINT, Ui.TEAL_DARK);
        words.setOnClickListener(v -> postPolicy("blurBadWords", !blur));
        ageCard.addView(words, ui.wrap(8));
        body.addView(ageCard, ui.wrap(12));

        LinearLayout bed = ui.card();
        boolean bedOn = p.optBoolean("bedtimeEnabled");
        bed.addView(ui.text("Bedtime " + p.optString("bedStart") + " – " + p.optString("bedEnd") + (bedOn ? " (on)" : " (off)"), 17, Ui.INK, true));
        Button toggle = ui.button(bedOn ? "Turn bedtime off" : "Turn bedtime on", Ui.MINT, Ui.TEAL_DARK);
        toggle.setOnClickListener(v -> postPolicy("bedtimeEnabled", !bedOn));
        bed.addView(toggle, ui.wrap(8));
        body.addView(bed, ui.wrap(12));

        Button reset = ui.button("Reset today's counted time", Ui.MINT, Ui.TEAL_DARK);
        reset.setOnClickListener(v -> api.post("/api/parent/usage-reset", new JSONObject(), (st, j) -> refreshNow()));
        body.addView(reset, ui.wrap(12));
        Button unlink = ui.button("Unlink this phone", 0xFFE9EEED, Ui.MUTED);
        unlink.setOnClickListener(v -> { api.unlink(); showPairing(""); });
        body.addView(unlink, ui.wrap(8));
    }

    private View bar(float fraction, boolean red) {
        FrameLayout track = new FrameLayout(this);
        track.setBackground(ui.shape(Ui.MINT, 6, 0));
        View fill = new View(this);
        fill.setBackground(ui.shape(red || fraction > 0.9f ? Ui.RED : Ui.TEAL, 6, 0));
        track.addView(fill, new FrameLayout.LayoutParams(0, ui.dp(10)));
        track.post(() -> { ViewGroup.LayoutParams lp = fill.getLayoutParams(); lp.width = Math.round(track.getWidth() * fraction); fill.setLayoutParams(lp); });
        track.setMinimumHeight(ui.dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(10));
        track.setLayoutParams(lp);
        return track;
    }

    private void postPolicy(String key, Object value) {
        try { api.post("/api/parent/policy", new JSONObject().put(key, value), (s, j) -> { editedLimit = -1; refreshNow(); }); }
        catch (Exception ignored) { }
    }

    private void refreshNow() { main.removeCallbacks(poll); polling = true; main.post(poll); }

    private void notifyIfNew(JSONObject json) {
        JSONObject c = json.optJSONObject("counts");
        int unread = c.optInt("unread"), pending = c.optInt("pendingReplies") + c.optInt("pendingTime");
        if (lastUnread >= 0 && (unread > lastUnread || pending > lastPending)) {
            Notification.Builder n = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "parent") : new Notification.Builder(this);
            n.setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("ScamGuard: your child needs you")
                    .setContentText(pending > lastPending ? "A reply or request is waiting for your decision." : "New flagged message, website or picture.").setAutoCancel(true);
            getSystemService(NotificationManager.class).notify(7, n.build());
        }
        lastUnread = unread; lastPending = pending;
    }

    private static String shortTime(String iso) { return iso.length() >= 16 ? iso.substring(11, 16) + " · " + iso.substring(5, 10) : iso; }

    private String label(String category) {
        switch (category) {
            case "PII": return "Personal info";
            case "TRADING_SCAM": return "Trade scam";
            case "HELP_REQUEST": return "Asked for help";
            case "SCAM_SIGNAL": return "Scam";
            case "GROOMING_SIGNAL": return "Unsafe chat";
            case "SENSITIVE_CONTENT": return "Sensitive image";
            case "WEB_THREAT": return "Dangerous website";
            case "ADULT_WEBSITE": return "Adult website";
            default: return category;
        }
    }
}
