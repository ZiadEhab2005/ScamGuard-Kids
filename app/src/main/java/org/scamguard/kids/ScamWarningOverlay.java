package org.scamguard.kids;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Displays a small, dismissible warning only after Android overlay access is granted. */
final class ScamWarningOverlay {
    private final Context context;
    private final WindowManager windowManager;
    private View view;
    private Bitmap blurredContent;
    private Runnable contentDismissed;

    ScamWarningOverlay(Context context) {
        this.context = context.getApplicationContext();
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    void show(ScamDetector.Finding finding) {
        dismiss();
        if (windowManager == null || !Settings.canDrawOverlays(context)) return;

        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(16), dp(18), dp(12));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xFFFFF2CC);
        background.setCornerRadius(dp(20));
        panel.setBackground(background);

        TextView title = new TextView(context);
        title.setText(ScamWarning.title(finding));
        title.setTextSize(20);
        title.setTextColor(0xFF664D03);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView body = new TextView(context);
        body.setText(ScamWarning.body(finding));
        body.setTextSize(16);
        body.setTextColor(0xFF302A1B);
        body.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = dp(6);
        panel.addView(body, bodyParams);

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(6);

        Button help = actionButton("Help now", 0xFFB84F3D);
        help.setOnClickListener(ignored -> openHelp());
        LinearLayout.LayoutParams helpParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        helpParams.rightMargin = dp(8);
        actions.addView(help, helpParams);

        Button dismiss = actionButton("Got it", 0xFF087F75);
        dismiss.setOnClickListener(ignored -> dismiss());
        actions.addView(dismiss, new LinearLayout.LayoutParams(0, dp(52), 1f));
        panel.addView(actions, actionsParams);

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                overlayWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = dp(48);

        try {
            windowManager.addView(panel, params);
            view = panel;
            // Fade away so the warning never keeps hiding game chat from the scanner.
            final View shown = panel;
            panel.postDelayed(() -> { if (view == shown) dismiss(); }, 10_000);
        } catch (WindowManager.BadTokenException | SecurityException ignored) {
            // A permission change or an app/system overlay policy can block display; notification remains.
            view = null;
        }
    }

    /** Covers the captured screen with a blurred copy until the child leaves or asks for help. */
    boolean showSensitiveContent(ScamDetector.Finding finding, Bitmap preview, Runnable onDismiss) {
        dismiss();
        if (preview == null || windowManager == null || !Settings.canDrawOverlays(context)) {
            if (preview != null) preview.recycle();
            if (onDismiss != null) onDismiss.run();
            return false;
        }

        FrameLayout cover = new FrameLayout(context);
        ImageView background = new ImageView(context);
        background.setImageBitmap(preview);
        background.setScaleType(ImageView.ScaleType.FIT_XY);
        cover.addView(background, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View shade = new View(context);
        shade.setBackgroundColor(0x770D2020);
        cover.addView(shade, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(22), dp(22), dp(18));
        panel.setBackground(roundRect(0xFFFFF5D8, 0xFFFFD56A, dp(24)));
        TextView title = new TextView(context);
        title.setText("Screen blurred for safety");
        title.setTextSize(24);
        title.setTextColor(0xFF233B36);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView body = new TextView(context);
        body.setText("A picture or page may be unsafe. Press Back to leave, then tell an adult you trust. It could be a mistake.");
        body.setTextSize(18);
        body.setTextColor(0xFF344C46);
        body.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = dp(12);
        panel.addView(body, bodyParams);

        Button help = actionButton("Help now", 0xFFB84F3D);
        help.setOnClickListener(ignored -> openHelp());
        LinearLayout.LayoutParams helpParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        helpParams.topMargin = dp(18);
        panel.addView(help, helpParams);

        Button leftPage = actionButton("I left this page", 0xFF087F75);
        leftPage.setOnClickListener(ignored -> dismiss());
        LinearLayout.LayoutParams leaveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        leaveParams.topMargin = dp(10);
        panel.addView(leftPage, leaveParams);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                overlayWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        panelParams.leftMargin = dp(12);
        panelParams.rightMargin = dp(12);
        cover.addView(panel, panelParams);

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        try {
            windowManager.addView(cover, params);
            view = cover;
            blurredContent = preview;
            contentDismissed = onDismiss;
            return true;
        } catch (WindowManager.BadTokenException | SecurityException ignored) {
            preview.recycle();
            if (onDismiss != null) onDismiss.run();
            view = null;
            return false;
        }
    }

    void dismiss() {
        View oldView = view;
        view = null;
        if (oldView != null && windowManager != null) {
            try {
                windowManager.removeView(oldView);
            } catch (IllegalArgumentException ignored) {
                // Android may have removed the window while a capture session was ending.
            } catch (SecurityException ignored) {
                // Permission revocation must not prevent capture shutdown.
            }
        }
        Bitmap oldPreview = blurredContent;
        blurredContent = null;
        if (oldPreview != null && !oldPreview.isRecycled()) oldPreview.recycle();
        Runnable callback = contentDismissed;
        contentDismissed = null;
        if (callback != null) callback.run();
    }

    private void openHelp() {
        dismiss();
        Intent help = new Intent(context, MainActivity.class)
                .setAction(MainActivity.ACTION_HELP_NOW)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            context.startActivity(help);
        } catch (SecurityException ignored) {
            // Keep the safety warning visible if Android blocks opening the help screen.
        }
    }

    private Button actionButton(String label, int color) {
        Button button = new Button(context);
        button.setText(label);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setTextColor(0xFFFFFFFF);
        button.setTypeface(button.getTypeface(), Typeface.BOLD);
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(12));
        button.setBackground(background);
        button.setMinHeight(dp(52));
        button.setPadding(dp(8), dp(8), dp(8), dp(8));
        return button;
    }

    private int overlayWidth() {
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        return Math.max(dp(220), Math.min(screenWidth - dp(24), dp(460)));
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundRect(int color, int stroke, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(radius);
        background.setStroke(dp(2), stroke);
        return background;
    }
}
