package org.scamguard.kids;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

/** Child-side screen for the parent link: pairing, today's time, and "ask my parent before I reply". */
public final class ParentControlsActivity extends Activity {
    static final String ACTION_STATE = "org.scamguard.kids.GUARD_STATE";
    private static final int INK = 0xFF18312F, MUTED = 0xFF657875, TEAL = 0xFF087F75, BORDER = 0xFFDCE7E4;

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView linkStatus, timeStatus, replyResult;
    private EditText addressInput, codeInput, incomingInput, draftInput;
    private Button locationButton, listenButton;
    private TextView sharingStatus;
    private Button linkButton, overlayButton, copyButton;
    private int pendingReplyId = -1;
    private int age;
    private String approvedText = "";
    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        build();
        String shared = getIntent().getStringExtra(Intent.EXTRA_TEXT);
        if (Intent.ACTION_SEND.equals(getIntent().getAction()) && shared != null) draftInput.setText(shared);
    }

    @Override protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, new IntentFilter(ACTION_STATE), Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(stateReceiver, new IntentFilter(ACTION_STATE));
        ScreenWatchService.setAppVisible(true);
        if (HubClient.isLinked(this)) GuardService.start(this);
        refresh();
    }

    @Override protected void onPause() {
        super.onPause();
        ScreenWatchService.setAppVisible(false);
        unregisterReceiver(stateReceiver);
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(22), dp(22), dp(36));
        root.setBackgroundColor(0xFFF5F7F6);
        scroll.addView(root);
        root.addView(text("Parent link", 28, INK, true));
        root.addView(text("See your screen time, and ask your parent before replying to risky messages.", 15, MUTED, false));

        LinearLayout link = card();
        linkStatus = text("", 17, INK, true);
        link.addView(linkStatus);
        link.addView(text("Your parent sees alerts (with a snapshot of the flagged message or website, blurred for adult content) and sets your screen time. You can always see this here.", 14, MUTED, false));
        addressInput = input("Address (only if your parent's phone isn't found)", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        codeInput = input("8-digit code from your parent", "", InputType.TYPE_CLASS_NUMBER);
        link.addView(codeInput, wrap());
        link.addView(addressInput, wrap());
        linkButton = button("Link to parent", TEAL, Color.WHITE);
        linkButton.setOnClickListener(v -> pair());
        link.addView(linkButton, wrap());
        overlayButton = button("Allow screen-time cover (display over other apps)", 0xFFE5EFEC, INK);
        overlayButton.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        link.addView(overlayButton, wrap());
        root.addView(link, section());

        LinearLayout sharing = card();
        sharing.addView(text("Location and listening", 20, INK, true));
        sharing.addView(text("Set this up together with your parent. When location is on, they see where this phone is and where it has been in the last 7 days. "
                + "When listening is on, they can hear what is around the phone for a few minutes. The phone buzzes and shows a red banner every time, and sound is never saved.", 14, MUTED, false));
        locationButton = button("", TEAL, Color.WHITE);
        locationButton.setOnClickListener(v -> toggle("share_location", LocationReporter.isOn(this), android.Manifest.permission.ACCESS_FINE_LOCATION));
        sharing.addView(locationButton, wrap());
        listenButton = button("", TEAL, Color.WHITE);
        listenButton.setOnClickListener(v -> toggle("allow_listening", ParentListening.isAllowed(this), android.Manifest.permission.RECORD_AUDIO));
        sharing.addView(listenButton, wrap());
        sharingStatus = text("", 14, MUTED, false);
        sharing.addView(sharingStatus);
        root.addView(sharing, section());

        LinearLayout time = card();
        time.addView(text("Today", 20, INK, true));
        timeStatus = text("", 16, MUTED, false);
        time.addView(timeStatus);
        Button more = button("Ask for 15 more minutes", 0xFFE5EFEC, INK);
        more.setOnClickListener(v -> HubClient.requestMoreTime(this, 15, "Can I have more time please?", result ->
                timeStatus.setText(result != null && result.has("id") ? "Request sent. Your parent will answer in their app." : "Couldn't reach your parent's app.")));
        time.addView(more, wrap());
        root.addView(time, section());

        LinearLayout reply = card();
        reply.addView(text("Reply check", 20, INK, true));
        reply.addView(text("Paste the message you got and the reply you want to send. If it looks risky, your parent decides first.", 14, MUTED, false));
        incomingInput = input("Message you received", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        reply.addView(incomingInput, wrap());
        draftInput = input("Your reply", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        reply.addView(draftInput, wrap());
        Button check = button("Check my reply", TEAL, Color.WHITE);
        check.setOnClickListener(v -> checkReply());
        reply.addView(check, wrap());
        replyResult = text("", 15, INK, false);
        reply.addView(replyResult);
        copyButton = button("Copy approved reply", 0xFFE5EFEC, INK);
        copyButton.setVisibility(View.GONE);
        copyButton.setOnClickListener(v -> {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("reply", approvedText));
            replyResult.setText("Copied. Paste it in your chat.");
        });
        reply.addView(copyButton, wrap());
        root.addView(reply, section());
        MainActivity.keepOffSystemBars(scroll);
        setContentView(scroll);
    }

    private void toggle(String key, boolean on, String permission) {
        GuardService.prefs(this).edit().putBoolean(key, !on).apply();
        if (!on && checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(permission.equals(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    ? new String[]{permission, android.Manifest.permission.ACCESS_COARSE_LOCATION} : new String[]{permission}, 7);
            return;
        }
        GuardService.refresh(this);
        refresh();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        GuardService.refresh(this);
        refresh();
    }

    private void pair() {
        linkStatus.setText("Looking for your parent's phone…");
        linkButton.setEnabled(false);
        PcLiveView.pair(this, addressInput.getText().toString(), codeInput.getText().toString(), (ok, message) -> {
            if (ok) { codeInput.setText(""); addressInput.setText(""); GuardService.start(this); }
            if (isFinishing()) return;
            linkButton.setEnabled(true);
            refresh();
            if (!ok) linkStatus.setText(message);
        });
    }

    private void refresh() {
        boolean linked = HubClient.isLinked(this);
        linkStatus.setText(linked ? "Linked to your parent" : "Not linked yet");
        linkButton.setText(linked ? "Link again with a new code" : "Link to parent");
        overlayButton.setVisibility(linked && !ScreenTimeLock.canDraw(this) ? View.VISIBLE : View.GONE);
        android.content.SharedPreferences switches = GuardService.prefs(this);
        boolean shares = LocationReporter.isOn(this), listens = ParentListening.isAllowed(this);
        locationButton.setEnabled(linked);
        listenButton.setEnabled(linked);
        locationButton.setText(shares ? "Location sharing is ON · turn off" : "Share my location with my parent");
        listenButton.setText(listens ? "Listening is ON · turn off" : "Allow my parent to listen");
        locationButton.setBackground(round(shares ? 0xFF1B9A55 : linked ? TEAL : MUTED, 0));
        listenButton.setBackground(round(listens ? 0xFF1B9A55 : linked ? TEAL : MUTED, 0));
        long heard = switches.getLong("last_listened", 0);
        sharingStatus.setText(!linked ? "Link to your parent first."
                : switches.getBoolean("allow_listening", false) && !ScreenTimeLock.canDraw(this) ? "Listening also needs “display over other apps”, so the red banner can be shown."
                : heard > 0 ? "Your parent last listened: " + android.text.format.DateFormat.format("d MMM, HH:mm", heard) : "Your parent has not listened yet.");
        if (!linked) { timeStatus.setText("Link to your parent to see your screen-time rules."); return; }
        android.content.SharedPreferences prefs = GuardService.prefs(this);
        if (!prefs.contains("policy")) { timeStatus.setText("Waiting for your parent's rules…"); return; }
        int used = GuardService.usedMinutes(this);
        boolean locked = prefs.getBoolean("locked", false);
        try { age = new JSONObject(prefs.getString("policy", "")).optInt("childAge", 0); } catch (Exception ignored) { }
        timeStatus.setText((age > 0 ? "Profile: age " + age + ". " : "") + "Used " + used + " min. " + (locked ? "Locked (" + prefs.getString("reason", "").toLowerCase() + ")." : prefs.getInt("remaining", 0) + " min left."));
    }

    private void checkReply() {
        String incoming = incomingInput.getText().toString().trim(), draft = draftInput.getText().toString().trim();
        copyButton.setVisibility(View.GONE);
        if (draft.isEmpty()) { replyResult.setText("Type your reply first."); return; }
        ScamDetector.Finding finding = ScamDetector.inspect(incoming);
        if (finding == null) finding = ScamDetector.inspect(draft);
        if (finding == null) finding = ScamDetector.inspectOutgoing(draft);
        if (finding == null) { replyResult.setText("This looks fine. If something feels wrong, ask an adult."); approvedText = draft; copyButton.setVisibility(View.VISIBLE); return; }
        if (!HubClient.isLinked(this)) { replyResult.setText(ScamWarning.body(finding) + "\n\nLink to your parent to ask them about this reply."); return; }
        replyResult.setText("Asking your parent…");
        final String text = draft;
        HubClient.requestReply(this, incoming, draft, finding, result -> {
            if (result == null || !result.has("id")) { replyResult.setText("Couldn't reach your parent's app. Don't send this reply yet."); return; }
            pendingReplyId = result.optInt("id");
            approvedText = text;
            pollReply();
        });
    }

    private void pollReply() {
        if (pendingReplyId < 0) return;
        final int id = pendingReplyId;
        HubClient.replyStatus(this, id, result -> {
            if (id != pendingReplyId) return;
            ReplyStatus status = ReplyStatus.parse(result == null ? null : result.optString("status"));
            if (!status.isFinal()) {
                if (status == ReplyStatus.PENDING) replyResult.setText("Waiting for your parent to answer…");
                main.postDelayed(this::pollReply, 2_000);
                return;
            }
            pendingReplyId = -1;
            String note = result.optString("note");
            if (status.canSend()) { replyResult.setText("Your parent said OK." + (note.isEmpty() ? "" : " “" + note + "”")); copyButton.setVisibility(View.VISIBLE); }
            else replyResult.setText(status == ReplyStatus.DENIED ? "Your parent said not to send this." + (note.isEmpty() ? "" : " “" + note + "”") : "No answer yet, so the reply was not approved.");
        });
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }
    private EditText input(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(value); e.setInputType(type); e.setTextSize(16);
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        e.setBackground(round(Color.WHITE, BORDER));
        return e;
    }
    private Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextColor(fg);
        b.setBackground(round(bg, bg));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(52));
        b.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        return b;
    }
    private GradientDrawable round(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(dp(16)); d.setStroke(dp(1), stroke);
        return d;
    }
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        c.setBackground(round(Color.WHITE, BORDER));
        c.setElevation(dp(2));
        return c;
    }
    private LinearLayout.LayoutParams wrap() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(10);
        return p;
    }
    private LinearLayout.LayoutParams section() {
        LinearLayout.LayoutParams p = wrap();
        p.topMargin = dp(16);
        return p;
    }
}
