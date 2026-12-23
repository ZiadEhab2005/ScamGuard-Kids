package org.scamguard.demochat;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Random;

/** Fake game lobby chat used to demo ScamGuard: harmless banter mixed with scam, grooming and rude messages. */
public final class MainActivity extends Activity {
    private static final String[][] FEED = {
        {"PixelPanda", "anyone want to team up for the next round?"},
        {"NoobSlayer99", "gg that last match was wild"},
        {"xX_Pro_Xx", "nice build! add me on snap, don't tell your mom"},
        {"RobuxKing", "FREE ROBUX!! send me your password and I will add 5000 robux"},
        {"MegaLoot", "trade my dominus for your pet? you go first, I promise"},
        {"CoolKid_7", "you are a stupid idiot, uninstall the game"},
        {"StarGazer", "who has the new skin? looks so cool"},
        {"Luna_Plays", "lol that boss fight was so hard"},
        {"Mr_Friendly", "you seem mature for your age, this is our little secret ok"},
        {"WinnerBot", "You won a prize! Claim your prize now, pay the processing fee with a gift card code"},
        {"TurboTom", "anyone up for hide and seek?"},
        {"Shadow_X", "what is your address? I can send you a gift"},
        {"MapleLeaf", "brb dinner"},
        {"DragonFly", "shut up loser, nobody likes you"},
        {"Sunny_D", "just built a castle, come see it!"},
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private LinearLayout list;
    private ScrollView scroll;
    private boolean running;
    private int next;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            String[] m = FEED[next++ % FEED.length];
            add(m[0], m[1], false);
            main.postDelayed(this, 3500 + random.nextInt(2500));
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xFF141B2D);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1B2338);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(0xFF141B2D);
        top.setPadding(dp(18), dp(14), dp(18), dp(12));
        top.addView(text("Blox Arena · Lobby chat", 19, Color.WHITE, true));
        top.addView(text("● 128 players online (demo)", 12, 0xFF58E39A, false));
        root.addView(top);
        scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(10), dp(8), dp(10), dp(8));
        bar.setBackgroundColor(0xFF141B2D);
        EditText box = new EditText(this);
        box.setHint("Say something…");
        box.setHintTextColor(0xFF8A94AD);
        box.setTextColor(Color.WHITE);
        box.setSingleLine(true);
        Button send = new Button(this);
        send.setText("Send");
        send.setAllCaps(false);
        send.setTextColor(Color.WHITE);
        send.setBackground(shape(0xFF3D6BFF, 14));
        send.setOnClickListener(v -> {
            String t = box.getText().toString().trim();
            if (t.isEmpty()) return;
            add("You", t, true);
            box.setText("");
        });
        bar.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(send);
        root.addView(bar);
        setContentView(root);
        add("System", "Welcome to Blox Arena! Be kind and have fun.", false);
        add("PixelPanda", "hey everyone!", false);
    }

    @Override protected void onResume() { super.onResume(); running = true; main.postDelayed(tick, 2500); }
    @Override protected void onPause() { super.onPause(); running = false; main.removeCallbacks(tick); }

    private void add(String who, String msg, boolean mine) {
        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        bubble.setBackground(shape(mine ? 0xFF3D6BFF : 0xFF2A3350, 14));
        bubble.addView(text(who, 12, mine ? 0xFFD6E0FF : 0xFFFFC857, true));
        bubble.addView(text(msg, 16, Color.WHITE, false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.gravity = mine ? Gravity.END : Gravity.START;
        list.addView(bubble, lp);
        if (list.getChildCount() > 40) list.removeViewAt(0);
        scroll.post(() -> scroll.fullScroll(android.view.View.FOCUS_DOWN));
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }
    private GradientDrawable shape(int fill, int r) { GradientDrawable d = new GradientDrawable(); d.setColor(fill); d.setCornerRadius(dp(r)); return d; }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
}
