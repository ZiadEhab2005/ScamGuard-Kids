package org.scamguard.parent;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small UI kit: one palette, rounded cards, pill buttons and chips, using only framework widgets. */
final class Ui {
    static final int BG = 0xFFF2F7F6, INK = 0xFF10302C, MUTED = 0xFF62787A, TEAL = 0xFF0A8F82, TEAL_DARK = 0xFF055E57,
            MINT = 0xFFE0F3F0, RED = 0xFFD1493B, RED_SOFT = 0xFFFCE9E6, AMBER = 0xFFB87400, AMBER_SOFT = 0xFFFFF1D6,
            PURPLE = 0xFF5B43D6, PURPLE_SOFT = 0xFFE9E5FF, GREEN = 0xFF1B9A55, BORDER = 0xFFDDE9E6;

    private final Context c;
    Ui(Context context) { c = context; }

    int dp(int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    LinearLayout column() { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }

    GradientDrawable shape(int fill, int radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    TextView title(String s) { TextView t = text(s, 22, INK, true); t.setPadding(0, dp(6), 0, dp(2)); return t; }

    TextView chip(String s, int fg, int bg) {
        TextView t = text(s, 11, fg, true);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        t.setBackground(shape(bg, 20, 0));
        return t;
    }

    /** White rounded card with a soft shadow. */
    LinearLayout card() {
        LinearLayout l = column();
        l.setPadding(dp(16), dp(14), dp(16), dp(16));
        l.setBackground(shape(Color.WHITE, 18, BORDER));
        l.setElevation(dp(2));
        return l;
    }

    Button button(String label, int bg, int fg) {
        Button b = new Button(c);
        b.setText(label); b.setAllCaps(false); b.setTextColor(fg); b.setTextSize(14);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(shape(bg, 14, 0));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(46)); b.setMinimumHeight(dp(46));
        return b;
    }

    EditText input(String hint, String value, int type) {
        EditText e = new EditText(c);
        e.setHint(hint); e.setText(value); e.setInputType(type); e.setTextSize(15); e.setTextColor(INK);
        e.setPadding(dp(14), dp(11), dp(14), dp(11)); e.setBackground(shape(Color.WHITE, 12, BORDER));
        return e;
    }

    LinearLayout.LayoutParams wrap(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }
    LinearLayout.LayoutParams weight(int marginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = p.rightMargin = dp(marginDp);
        return p;
    }

    static int categoryFg(String category) {
        switch (category) {
            case "GROOMING_SIGNAL": case "SENSITIVE_CONTENT": case "ADULT_WEBSITE": case "PII": return RED;
            case "HELP_REQUEST": return PURPLE;
            default: return AMBER;
        }
    }
    static int categoryBg(String category) {
        switch (category) {
            case "GROOMING_SIGNAL": case "SENSITIVE_CONTENT": case "ADULT_WEBSITE": case "PII": return RED_SOFT;
            case "HELP_REQUEST": return PURPLE_SOFT;
            default: return AMBER_SOFT;
        }
    }
    static int inputUri() { return InputType.TYPE_TEXT_VARIATION_URI; }
}
