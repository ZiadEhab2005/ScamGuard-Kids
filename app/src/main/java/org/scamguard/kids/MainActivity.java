package org.scamguard.kids;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.app.NotificationManagerCompat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import org.scamguard.kids.ai.LocalAiScamClassifier;

public final class MainActivity extends Activity {
    static final String ACTION_ALERT_UPDATED = "org.scamguard.kids.ALERT_UPDATED";
    static final String ACTION_CAPTURE_STOPPED = "org.scamguard.kids.CAPTURE_STOPPED";
    static final String ACTION_PC_VIEW_UPDATED = "org.scamguard.kids.PC_VIEW_UPDATED";
    static final String ACTION_HELP_NOW = "org.scamguard.kids.HELP_NOW";
    private static final int REQUEST_CAPTURE = 52;
    private static final int REQUEST_NOTIFICATIONS = 53;
    private static final int INK = 0xFF18312F;
    private static final int MUTED = 0xFF657875;
    private static final int TEAL = 0xFF087F75;
    private static final int PALE = 0xFFEAF5F2;
    private static final int BORDER = 0xFFDCE7E4;
    private LinearLayout root;
    private LinearLayout alertsPanel;
    private TextView statusText;
    private TextView overlayAccessText;
    private Button overlayButton;
    private Button captureButton;
    private Button sampleAnalyzeButton;
    private Button trustedAdultButton;
    private TextView trustedAdultStatus;
    private TextView pcViewStatus;
    private Button pcPairButton;
    private Button pcShareButton;
    private EditText sampleInput;
    private TextView sampleAiResult;
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();
    private LocalAiScamClassifier aiClassifier;
    private boolean watching;
    private boolean pcShareAfterCapture;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xFFF5F7F6);
        getWindow().setNavigationBarColor(0xFFFFFFFF);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        buildScreen();
        refreshAlerts();
        refreshTrustedAdultControls();
        refreshPcViewControls();
        handleHelpAction(getIntent());
        requestNotificationPermission();
        GuardService.start(this);
    }

    @Override protected void onStart() {
        super.onStart();
        ScreenWatchService.setAppVisible(true);
        boolean screenCheckRunning = ScreenWatchService.isRunning();
        if (!screenCheckRunning) PcLiveView.setSharing(this, false);
        setWatching(screenCheckRunning);
        IntentFilter filter = new IntentFilter(ACTION_ALERT_UPDATED);
        filter.addAction(ACTION_CAPTURE_STOPPED);
        filter.addAction(ACTION_PC_VIEW_UPDATED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, filter);
        refreshOverlayPermissionControls();
        refreshAlerts();
        refreshPcViewControls();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshOverlayPermissionControls();
        refreshAlerts();
        refreshTrustedAdultControls();
        refreshPcViewControls();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleHelpAction(intent);
    }

    @Override protected void onStop() {
        ScreenWatchService.setAppVisible(false);
        try { unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) { }
        super.onStop();
    }

    @Override protected void onDestroy() {
        aiExecutor.execute(() -> {
            if (aiClassifier != null) {
                aiClassifier.close();
                aiClassifier = null;
            }
        });
        aiExecutor.shutdown();
        super.onDestroy();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_CAPTURE_STOPPED.equals(intent.getAction())) setWatching(false);
            refreshAlerts();
            refreshPcViewControls();
        }
    };

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(36));
        root.setBackgroundColor(0xFFF2F7F6);
        scroll.addView(root);

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(22), dp(24), dp(22), dp(24));
        android.graphics.drawable.GradientDrawable heroBg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xFF055E57, 0xFF0A8F82});
        heroBg.setCornerRadius(dp(24));
        hero.setBackground(heroBg);
        hero.setElevation(dp(4));
        hero.addView(text("🛡", 34, 0xFFFFFFFF, false));
        TextView title = text("ScamGuard Kids", 28, 0xFFFFFFFF, true);
        title.setPadding(0, dp(2), 0, dp(5));
        hero.addView(title);
        hero.addView(text("A friendly helper for safer chats and games.", 15, 0xFFD3EEEA, false));
        root.addView(hero);

        LinearLayout statusCard = card();
        statusText = text("Screen check is off", 19, INK, true);
        statusText.setPadding(0, dp(8), 0, dp(4));
        statusCard.addView(statusText);
        statusCard.addView(text("Checks words on your screen. Android asks before it starts.", 15, MUTED, false));
        captureButton = button("Start screen check", TEAL, 0xFFFFFFFF);
        captureButton.setOnClickListener(v -> requestScreenCapture());
        statusCard.addView(captureButton, matchWrap());
        overlayAccessText = text("Pop-up warnings are optional.", 14, MUTED, false);
        overlayAccessText.setPadding(0, dp(12), 0, dp(4));
        statusCard.addView(overlayAccessText);
        overlayButton = button("Turn on pop-up warnings", 0xFFE5EFEC, INK);
        overlayButton.setOnClickListener(v -> requestOverlayPermission());
        statusCard.addView(overlayButton, matchWrap());
        root.addView(statusCard, sectionMargin());

        LinearLayout helpCard = card();
        helpCard.addView(text("Need help?", 20, INK, true));
        helpCard.addView(text("Stop replying. Tell an adult you trust.", 15, MUTED, false));
        Button helpNow = button("Help now", 0xFFB84F3D, 0xFFFFFFFF);
        helpNow.setOnClickListener(v -> showHelpNow());
        helpCard.addView(helpNow, sectionMargin());
        trustedAdultStatus = text("No trusted adult email set.", 14, MUTED, false);
        trustedAdultStatus.setPadding(0, dp(10), 0, dp(2));
        helpCard.addView(trustedAdultStatus);
        trustedAdultButton = button("Set up trusted adult", 0xFFE5EFEC, INK);
        trustedAdultButton.setOnClickListener(v -> showTrustedAdultSettings());
        helpCard.addView(trustedAdultButton, matchWrap());
        root.addView(helpCard, sectionMargin());

        LinearLayout parentCard = card();
        parentCard.addView(text("Parent link", 20, INK, true));
        parentCard.addView(text("Link with your parent to see screen time and ask before replying to risky messages.", 15, MUTED, false));
        Button parentButton = button("Open parent link", 0xFFE5EFEC, INK);
        parentButton.setOnClickListener(v -> startActivity(new Intent(this, ParentControlsActivity.class)));
        parentCard.addView(parentButton, matchWrap());
        root.addView(parentCard, sectionMargin());

        LinearLayout privacy = card();
        privacy.setBackgroundColor(PALE);
        privacy.addView(text("Screen checks run on this phone. Only if you link with a parent, alerts (with a snapshot of what was flagged; adult pictures are blurred first) go to your parent.", 15, INK, false));
        root.addView(privacy, sectionMargin());

        LinearLayout pcView = card();
        pcView.addView(text("View screen on your PC", 20, INK, true));
        pcView.addView(text("Your screen is shared live only after you turn it on. Your PC page does not save screenshots. Stop anytime.", 15, MUTED, false));
        pcViewStatus = text("Connect your PC over USB to set it up.", 14, MUTED, false);
        pcViewStatus.setPadding(0, dp(10), 0, dp(4));
        pcView.addView(pcViewStatus);
        pcPairButton = button("Connect this PC", 0xFFE5EFEC, INK);
        pcPairButton.setOnClickListener(v -> showPcPairingDialog());
        pcView.addView(pcPairButton, matchWrap());
        pcShareButton = button("Show screen on PC", TEAL, 0xFFFFFFFF);
        pcShareButton.setOnClickListener(v -> requestPcLiveView());
        pcView.addView(pcShareButton, sectionMargin());
        root.addView(pcView, sectionMargin());

        TextView alertTitle = text("Recent alerts", 22, INK, true);
        alertTitle.setPadding(0, dp(10), 0, dp(4));
        root.addView(alertTitle);
        root.addView(text("Saved on this phone until cleared.", 14, MUTED, false));
        alertsPanel = new LinearLayout(this);
        alertsPanel.setOrientation(LinearLayout.VERTICAL);
        root.addView(alertsPanel, sectionMargin());

        TextView tryTitle = text("Check a message", 21, INK, true);
        tryTitle.setPadding(0, dp(9), 0, dp(4));
        root.addView(tryTitle);
        root.addView(text("AI can be wrong. Ask an adult if you’re unsure.", 14, MUTED, false));
        sampleInput = new EditText(this);
        sampleInput.setHint("Type or paste a message");
        sampleInput.setTextSize(17);
        sampleInput.setGravity(Gravity.TOP | Gravity.START);
        sampleInput.setMinLines(2);
        sampleInput.setPadding(dp(16), dp(14), dp(16), dp(14));
        sampleInput.setBackground(roundRect(0xFFFFFFFF, BORDER, 14));
        LinearLayout.LayoutParams inputParams = matchWrap();
        inputParams.topMargin = dp(12);
        root.addView(sampleInput, inputParams);
        sampleAnalyzeButton = button("Check message", 0xFFE5EFEC, INK);
        sampleAnalyzeButton.setOnClickListener(v -> analyzeSample());
        root.addView(sampleAnalyzeButton, sectionMargin());
        sampleAiResult = text("Your message stays on this phone.", 14, MUTED, false);
        sampleAiResult.setPadding(0, dp(4), 0, dp(8));
        root.addView(sampleAiResult, sectionMargin());
        setContentView(scroll);
    }

    private void requestScreenCapture() { requestScreenCapture(false); }

    private void requestScreenCapture(boolean shareWithPc) {
        if (watching) {
            if (!shareWithPc) {
                stopService(new Intent(this, ScreenWatchService.class).setAction(ScreenWatchService.ACTION_STOP));
                setWatching(false);
            }
            return;
        }
        if (!hasWarningNotificationPermission()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Allow ScamGuard notifications?")
                    .setMessage("Turn on notifications in Settings before starting. Pop-up warnings are optional.")
                    .setNegativeButton("Not now", null)
                    .setPositiveButton("Open Settings", (dialog, which) -> openAppSettings())
                    .show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Start screen check?")
                .setMessage(shareWithPc
                        ? "ScamGuard will check your screen and show it live on your paired PC. Your PC host does not save screenshots. You can stop sharing from the app or the phone notification. Android will ask before capture starts."
                        : "ScamGuard checks words and pictures on your screen and blurs possible nudity. Your screen is checked on this phone and nothing is saved there. If you linked a parent, alerts go to them with a snapshot of what was flagged (adult pictures are blurred first). Android will ask before screen sharing. It can miss things or make mistakes. You can stop anytime.")
                .setNegativeButton("Not now", (dialog, which) -> pcShareAfterCapture = false)
                .setPositiveButton("Continue", (dialog, which) -> {
                    pcShareAfterCapture = shareWithPc;
                    MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                    startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE);
                }).show();
    }

    @Override protected void onActivityResult(int request, int resultCode, Intent data) {
        super.onActivityResult(request, resultCode, data);
        boolean shareWithPc = pcShareAfterCapture;
        pcShareAfterCapture = false;
        if (request != REQUEST_CAPTURE || resultCode != RESULT_OK || data == null) return;
        Intent service = new Intent(this, ScreenWatchService.class)
                .setAction(ScreenWatchService.ACTION_START)
                .putExtra(ScreenWatchService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(ScreenWatchService.EXTRA_RESULT_DATA, data)
                .putExtra(ScreenWatchService.EXTRA_SHARE_LIVE, shareWithPc);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service); else startService(service);
        setWatching(true);
    }

    private void setWatching(boolean active) {
        watching = active;
        if (statusText == null) return;
        statusText.setText(active ? "Screen check is on" : "Screen check is off");
        if (captureButton != null) captureButton.setText(active ? "Stop screen check" : "Start screen check");
        refreshPcViewControls();
    }

    private void showPcPairingDialog() {
        EditText codeInput = new EditText(this);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeInput.setHint("8-digit code from PC");
        codeInput.setTextSize(20);
        codeInput.setPadding(dp(16), dp(14), dp(16), dp(14));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Connect your PC")
                .setMessage("Start the ScamGuard PC host, then enter its code. Keep the phone connected to this PC by USB.")
                .setView(codeInput)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String code = codeInput.getText().toString().trim();
            if (!code.matches("[0-9]{8}")) {
                codeInput.setError("Enter the 8-digit code from your PC");
                return;
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            PcLiveView.pair(this, code, (success, message) -> {
                if (isFinishing()) return;
                if (dialog.isShowing()) dialog.dismiss();
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                refreshPcViewControls();
            });
        }));
        dialog.show();
    }

    private void requestPcLiveView() {
        if (!PcLiveView.isPaired(this)) {
            showPcPairingDialog();
            return;
        }
        if (PcLiveView.isSharing(this)) {
            PcLiveView.setSharing(this, false);
            startService(new Intent(this, ScreenWatchService.class)
                    .setAction(ScreenWatchService.ACTION_REFRESH_NOTIFICATION));
            refreshPcViewControls();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Show screen on PC?")
                .setMessage("Your full screen will appear live on the paired PC while sharing is on. The PC page does not save it. You can stop here or from the phone notification.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Show screen", (dialog, which) -> {
                    if (watching) {
                        PcLiveView.setSharing(this, true);
                        startService(new Intent(this, ScreenWatchService.class)
                                .setAction(ScreenWatchService.ACTION_REFRESH_NOTIFICATION));
                        refreshPcViewControls();
                    } else {
                        requestScreenCapture(true);
                    }
                }).show();
    }

    private void refreshPcViewControls() {
        if (pcViewStatus == null || pcShareButton == null || pcPairButton == null) return;
        boolean paired = PcLiveView.isPaired(this);
        boolean sharing = paired && PcLiveView.isSharing(this) && watching;
        pcViewStatus.setText(sharing
                ? "Your screen is live on this PC. Stop whenever you want."
                : paired ? "PC paired. Your screen is not being shared."
                : "Connect your PC over USB to set it up.");
        pcPairButton.setText(paired ? "Pair a different PC" : "Connect this PC");
        pcShareButton.setEnabled(paired);
        pcShareButton.setText(sharing ? "Stop PC view" : "Show screen on PC");
    }

    private void analyzeSample() {
        String sample = sampleInput.getText().toString().trim();
        if (sample.isEmpty()) {
            Toast.makeText(this, "Type a message first.", Toast.LENGTH_LONG).show();
            return;
        }
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(sampleInput.getWindowToken(), 0);
        ScamDetector.Finding finding = ScamDetector.inspect(sample);
        if (finding != null) {
            AlertStore.add(this, finding);
            refreshAlerts();
        }
        sampleAnalyzeButton.setEnabled(false);
        sampleAiResult.setText("Checking…");
        aiExecutor.execute(() -> {
            try {
                if (aiClassifier == null) {
                    AiModelAssets.install(getApplicationContext());
                    aiClassifier = new LocalAiScamClassifier(getApplicationContext());
                    aiClassifier.initialize();
                }
                LocalAiScamClassifier.Match match = aiClassifier.classify(sample);
                String rulesLine = finding == null
                        ? "No safety pattern was found. That doesn’t mean the message is safe."
                        : "ScamGuard noticed: " + ScamDetector.displayName(finding.category) + ". An alert was saved here.";
                String result = "AI guess: " + match.getLabel() + ".\n" + rulesLine
                        + "\nAI can be wrong. Ask a trusted adult if you’re unsure.";
                runOnUiThread(() -> {
                    sampleAnalyzeButton.setEnabled(true);
                    sampleAiResult.setText(result);
                });
            } catch (Exception failure) {
                if (aiClassifier != null) {
                    aiClassifier.close();
                    aiClassifier = null;
                }
                String message = failure.getMessage();
                boolean tooLong = message != null && message.contains("largest graph holds");
                String result = tooLong
                        ? "Try a shorter message."
                        : "Could not check. Ask an adult for help.";
                runOnUiThread(() -> {
                    sampleAnalyzeButton.setEnabled(true);
                    sampleAiResult.setText(result);
                });
            }
        });
    }

    private void refreshAlerts() {
        if (alertsPanel == null) return;
        alertsPanel.removeAllViews();
        JSONArray alerts = AlertStore.get(this);
        if (alerts.length() == 0) {
            LinearLayout empty = card();
            empty.addView(text("No alerts yet", 17, INK, true));
            alertsPanel.addView(empty);
            return;
        }
        for (int i = 0; i < alerts.length(); i++) {
            JSONObject row = alerts.optJSONObject(i);
            if (row == null) continue;
            LinearLayout alert = card();
            TextView heading = text("●  " + row.optString("category", "Safety alert"), 17, TEAL, true);
            alert.addView(heading);
            TextView reason = text(safeAlertReason(row), 15, INK, false);
            reason.setPadding(0, dp(5), 0, dp(3));
            alert.addView(reason);
            alert.addView(text(row.optString("time", ""), 13, MUTED, false));
            LinearLayout.LayoutParams params = sectionMargin();
            alertsPanel.addView(alert, params);
        }
        Button share = button("Share with an adult", 0xFFE5EFEC, INK);
        share.setOnClickListener(v -> shareAlertSummary(alerts));
        alertsPanel.addView(share, sectionMargin());
        Button clear = button("Clear alerts", 0xFFE5EFEC, INK);
        clear.setOnClickListener(v -> {
            new android.app.AlertDialog.Builder(this).setTitle("Clear saved alerts?")
                    .setMessage("They’ll be removed from this phone.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Clear", (dialog, which) -> { AlertStore.clear(this); refreshAlerts(); }).show();
        });
        alertsPanel.addView(clear, sectionMargin());
    }

    private void shareAlertSummary(JSONArray alerts) {
        String email = TrustedAdultStore.getEmail(this);
        if (email.isEmpty()) {
            Toast.makeText(this, "Ask an adult to set up their email first.", Toast.LENGTH_LONG).show();
            showTrustedAdultSettings();
            return;
        }
        StringBuilder summary = new StringBuilder("ScamGuard safety summary\n\n");
        for (int i = 0; i < alerts.length(); i++) {
            JSONObject row = alerts.optJSONObject(i);
            if (row == null) continue;
            summary.append("• ").append(row.optString("category", "Safety alert"))
                    .append(" — ").append(safeAlertReason(row))
                    .append(" ( ").append(row.optString("time", "")).append(" )\n");
        }
        summary.append("\nThis summary contains no screenshots or chat transcript.");
        openEmailDraft(email, "ScamGuard safety summary", summary.toString());
    }

    private void handleHelpAction(Intent intent) {
        if (intent != null && ACTION_HELP_NOW.equals(intent.getAction())) showHelpNow();
    }

    private void showHelpNow() {
        if (HubClient.isLinked(this)) { sendHelpToParent(); return; }
        boolean hasEmail = !TrustedAdultStore.getEmail(this).isEmpty();
        String message = "Stop replying. Move away from the chat and tell an adult you trust."
                + (hasEmail
                ? " You can open a short alert email and check it before you send."
                : " Ask an adult to add their email in Trusted adult settings.");
        new AlertDialog.Builder(this).setTitle("Get help")
                .setMessage(message)
                .setNegativeButton("I’ll tell them", null)
                .setPositiveButton(hasEmail ? "Open email" : "Set up email", (dialog, which) -> {
                    if (hasEmail) composeLatestAlert(); else showTrustedAdultSettings();
                }).show();
    }

    private void sendHelpToParent() {
        JSONObject latest = AlertStore.get(this).optJSONObject(0);
        String brief = latest == null ? "I need help with a chat."
                : "I need help. ScamGuard noticed: " + latest.optString("category", "Safety alert")
                + " - " + safeAlertReason(latest);
        HubClient.postHelp(this, brief, ScreenWatchService.recentView());
        new AlertDialog.Builder(this).setTitle("Your parent was told")
                .setMessage("They got a message with what was on your screen. Stop replying and wait for them.")
                .setPositiveButton("OK", null).show();
    }

    private void composeLatestAlert() {
        String email = TrustedAdultStore.getEmail(this);
        if (email.isEmpty()) {
            showTrustedAdultSettings();
            return;
        }
        JSONArray alerts = AlertStore.get(this);
        StringBuilder body = new StringBuilder("I need help with a chat.\n\n");
        JSONObject latest = alerts.optJSONObject(0);
        if (latest != null) {
            body.append("ScamGuard noticed: ").append(latest.optString("category", "Safety alert"))
                    .append(".\n").append(safeAlertReason(latest))
                    .append("\nTime: ").append(latest.optString("time", ""));
        } else {
            body.append("I’d like help checking a message.");
        }
        body.append("\n\nNo chat text, sender name, or screenshots are included.");
        openEmailDraft(email, "Can you help me?", body.toString());
    }

    private String safeAlertReason(JSONObject row) {
        if ("Content warning".equals(row.optString("category"))) return "A picture may be unsafe.";
        return row.optString("reason", "Something may be unsafe.");
    }

    private void openEmailDraft(String email, String subject, String body) {
        Uri emailUri = Uri.parse("mailto:" + email + "?subject=" + Uri.encode(subject)
                + "&body=" + Uri.encode(body));
        Intent draft = new Intent(Intent.ACTION_SENDTO, emailUri)
                .putExtra(Intent.EXTRA_EMAIL, new String[]{email})
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .putExtra(Intent.EXTRA_TEXT, body);
        try {
            startActivity(draft);
        } catch (android.content.ActivityNotFoundException ignored) {
            Toast.makeText(this, "No email app is set up. Ask an adult to check the phone.", Toast.LENGTH_LONG).show();
        }
    }

    private void showTrustedAdultSettings() {
        EditText emailInput = new EditText(this);
        emailInput.setSingleLine(true);
        emailInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        emailInput.setHint("adult@example.com");
        emailInput.setText(TrustedAdultStore.getEmail(this));
        emailInput.setPadding(dp(18), dp(12), dp(18), dp(12));
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Trusted adult email")
                .setMessage("Saved only on this phone. ScamGuard opens an email draft; it will not send until you press Send.")
                .setView(emailInput)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null);
        if (!TrustedAdultStore.getEmail(this).isEmpty()) {
            builder.setNeutralButton("Remove", (dialog, which) -> {
                TrustedAdultStore.clear(this);
                refreshTrustedAdultControls();
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String email = emailInput.getText().toString().trim();
            if (!TrustedAdultStore.isValidEmail(email)) {
                emailInput.setError("Enter the adult’s email address");
                return;
            }
            if (!TrustedAdultStore.saveEmail(this, email)) {
                emailInput.setError("Could not save. Please try again.");
                return;
            }
            dialog.dismiss();
            refreshTrustedAdultControls();
        }));
        dialog.show();
    }

    private void refreshTrustedAdultControls() {
        if (trustedAdultStatus == null || trustedAdultButton == null) return;
        boolean configured = !TrustedAdultStore.getEmail(this).isEmpty();
        trustedAdultStatus.setText(configured
                ? "Trusted adult email is saved on this phone."
                : "No trusted adult email set.");
        trustedAdultButton.setText(configured ? "Change trusted adult email" : "Set up trusted adult");
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
    }

    private void requestOverlayPermission() {
        if (Settings.canDrawOverlays(this)) {
            openOverlaySettings();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Turn on pop-up warnings?")
                .setMessage("A pop-up warning can show while ScamGuard checks your screen. Notifications still work if you skip this.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Open Settings", (dialog, which) -> openOverlaySettings())
                .show();
    }

    private void openOverlaySettings() {
        Intent settings = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(settings);
        } catch (android.content.ActivityNotFoundException ignored) {
            Toast.makeText(this, "Open Settings to turn on pop-up warnings.", Toast.LENGTH_LONG).show();
        }
    }

    private void openAppSettings() {
        Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(settings);
        } catch (android.content.ActivityNotFoundException ignored) {
            Toast.makeText(this, "Open Settings to turn on notifications.", Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasWarningNotificationPermission() {
        boolean granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        return AndroidVersionPolicy.canPostWarnings(Build.VERSION.SDK_INT, granted)
                && NotificationManagerCompat.from(this).areNotificationsEnabled();
    }

    private void refreshOverlayPermissionControls() {
        if (overlayAccessText == null || overlayButton == null) return;
        boolean notificationsAllowed = hasWarningNotificationPermission();
        boolean allowed = Settings.canDrawOverlays(this);
        if (!notificationsAllowed) {
            overlayAccessText.setText("Turn on notifications before starting. Pop-up warnings are optional.");
        } else if (allowed) {
            overlayAccessText.setText("Pop-up warnings are on.");
        } else {
            overlayAccessText.setText("Pop-up warnings are optional.");
        }
        overlayButton.setText(allowed ? "Pop-up warning settings" : "Turn on pop-up warnings");
    }

    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(17), dp(16), dp(17), dp(16));
        box.setBackground(roundRect(0xFFFFFFFF, 0xFFE3EEEC, 20));
        box.setElevation(dp(2));
        return box;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(android.graphics.Typeface.create(bold ? "sans-serif-medium" : "sans-serif", bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        view.setLineSpacing(dp(3), 1f);
        return view;
    }

    private Button button(String label, int background, int foreground) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(foreground);
        button.setTextSize(17);
        button.setAllCaps(false);
        button.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        button.setStateListAnimator(null);
        button.setBackground(roundRect(background, background, 16));
        button.setMinHeight(dp(56));
        button.setPadding(dp(16), dp(12), dp(16), dp(12));
        return button;
    }

    private android.graphics.drawable.Drawable roundRect(int fill, int stroke, int radius) {
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(fill); bg.setCornerRadius(dp(radius)); bg.setStroke(dp(1), stroke);
        return bg;
    }

    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    private LinearLayout.LayoutParams sectionMargin() { LinearLayout.LayoutParams p = matchWrap(); p.topMargin = dp(12); return p; }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
}
