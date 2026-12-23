package org.scamguard.kids;

import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen "screen time" cover that the parent's rules can raise. It is honest about what it is:
 * an overlay, not an OS-level block. It always offers a way to ask for time and to call for help.
 */
final class ScreenTimeLock {
    private final Context context;
    private final WindowManager windowManager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private View view;
    private TextView status;
    private long pausedUntil;
    private int requestId = -1;

    ScreenTimeLock(Context context) {
        this.context = context.getApplicationContext();
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    boolean isShowing() { return view != null; }

    static boolean canDraw(Context context) { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context); }

    void show(ScreenTimePolicy.Reason reason) {
        if (System.currentTimeMillis() < pausedUntil) return;
        if (view != null) { setTitle(reason); return; }
        if (!canDraw(context)) return;
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF055E57, 0xFF0F2623}));
        int pad = (int) (28 * context.getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, pad);
        TextView title = label(26, true);
        title.setTag("title");
        panel.addView(title);
        TextView why = label(16, false);
        why.setTag("why");
        panel.addView(why);
        Button more = button("Ask for 15 more minutes", 0xFF087F75);
        more.setOnClickListener(v -> HubClient.requestMoreTime(context, 15, "Please can I have more time?", result -> {
            requestId = result != null && result.has("id") ? result.optInt("id") : -1;
            status.setText(requestId >= 0 ? "Request sent. Waiting for your parent…" : "Couldn't reach your parent's app.");
        }));
        panel.addView(more, params());
        Button help = button("I need help or an emergency call", 0xFFB84F3D);
        help.setOnClickListener(v -> {
            pausedUntil = System.currentTimeMillis() + 2 * 60_000L;
            dismiss();
            context.startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        panel.addView(help, params());
        status = label(14, false);
        panel.addView(status);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.OPAQUE);
        try {
            windowManager.addView(panel, lp);
            view = panel;
            setTitle(reason);
        } catch (RuntimeException unavailable) {
            view = null;
        }
    }

    private void setTitle(ScreenTimePolicy.Reason reason) {
        if (view == null) return;
        String[] copy;
        switch (reason) {
            case BEDTIME: copy = new String[]{"Bedtime", "Phones rest at night. See you tomorrow!"}; break;
            case PARENT: copy = new String[]{"Your parent locked this phone", "Ask them if you need it unlocked."}; break;
            default: copy = new String[]{"Screen time is up", "You've used all of today's time."}; break;
        }
        ((TextView) view.findViewWithTag("title")).setText(copy[0]);
        ((TextView) view.findViewWithTag("why")).setText(copy[1]);
    }

    /** Shows the parent's answer to the request made from this cover (the hub sync returns recent decisions). */
    void onTimeRequests(org.json.JSONArray list) {
        if (view == null || requestId < 0 || list == null || status == null) return;
        for (int i = 0; i < list.length(); i++) {
            org.json.JSONObject t = list.optJSONObject(i);
            if (t == null || t.optInt("id") != requestId) continue;
            String st = t.optString("status");
            if ("approved".equals(st)) status.setText("Approved! +" + t.optInt("minutes") + " minutes.");
            else if ("denied".equals(st)) status.setText("Your parent said not now.");
        }
    }

    void dismiss() {
        if (view == null) return;
        try { windowManager.removeView(view); } catch (RuntimeException ignored) { }
        view = null;
    }

    private TextView label(int sp, boolean bold) {
        TextView text = new TextView(context);
        text.setTextColor(0xFFFFFFFF);
        text.setTextSize(sp);
        text.setGravity(Gravity.CENTER);
        if (bold) text.setTypeface(text.getTypeface(), android.graphics.Typeface.BOLD);
        text.setPadding(0, 12, 0, 12);
        return text;
    }

    private Button button(String label, int color) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(0xFFFFFFFF);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(16 * context.getResources().getDisplayMetrics().density);
        button.setBackground(bg);
        button.setStateListAnimator(null);
        button.setMinHeight((int) (54 * context.getResources().getDisplayMetrics().density));
        return button;
    }

    private LinearLayout.LayoutParams params() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 24;
        return lp;
    }
}
