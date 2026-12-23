package org.scamguard.kids;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Visible "parent controls are on" service: counts screen-on time, syncs the parent's rules and
 * raises the screen-time cover. It runs only after a parent has linked this phone and stops on unlink.
 */
public final class GuardService extends Service {
    static final String ACTION_STOP = "org.scamguard.kids.STOP_GUARD";
    private static final String PREFS = "screen_time_guard";
    private static final String CHANNEL = "scamguard_guard";
    private static final int NOTIFICATION_ID = 4103;
    private static final long TICK_MS = 3_000;
    private static final int USAGE_EVERY_TICKS = 5; // usage is counted and reported every 15 s
    private int tickCount;
    private static volatile boolean running;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ScreenTimeLock lock;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            tickOnce();
            main.postDelayed(this, TICK_MS);
        }
    };

    static boolean isRunning() { return running; }

    static void start(Context context) {
        if (!HubClient.isLinked(context) || running) return;
        Intent intent = new Intent(context, GuardService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
        } catch (RuntimeException notAllowedInBackground) {
            // Android only lets this start while the app is visible; the next app open retries.
        }
    }

    static void stop(Context context) { context.stopService(new Intent(context, GuardService.class)); }

    @Override public void onCreate() {
        super.onCreate();
        lock = new ScreenTimeLock(this);
        if (Build.VERSION.SDK_INT >= 26)
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel(CHANNEL, "ScamGuard parent controls", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        Notification note = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("Parent controls are on")
                .setContentText("Your parent set screen time. Open ScamGuard to see today's time.")
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 5, new Intent(this, ParentControlsActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)))
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION_ID, note);
        if (!running) { running = true; main.post(tick); }
        return START_NOT_STICKY;
    }

    private void tickOnce() {
        if (!HubClient.isLinked(this)) { stopSelf(); return; }
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        boolean screenOn = power != null && power.isInteractive();
        tickCount++;
        boolean usageTick = tickCount % USAGE_EVERY_TICKS == 0;
        if (screenOn && usageTick && !lock.isShowing()) addUsage(TICK_MS * USAGE_EVERY_TICKS / 1000);
        if (screenOn) {
            HubClient.sync(this, result -> {
                if (result == null) { applyRules(null); return; }
                if (result.optBoolean("unlinked")) { PcLiveView.disconnect(this); stopSelf(); return; }
                lock.onTimeRequests(result.optJSONArray("timeRequests"));
                applyRules(result);
            });
            if (usageTick) {
                HubClient.postUsage(this, usedMinutes(this), ScreenWatchService.isRunning());
                nudgeIfNotWatching();
            }
        } else if (lock.isShowing()) {
            lock.dismiss();
        }
    }

    /** Reminds the child (once per 30 min) to turn on screen check while the phone is in use without it. */
    private void nudgeIfNotWatching() {
        if (ScreenWatchService.isRunning()) { idleTicks = 0; return; }
        idleTicks++;
        long now = System.currentTimeMillis();
        if (idleTicks < 8 || now - lastNudge < 30 * 60_000L) return;
        lastNudge = now;
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) return;
        manager.notify(NOTIFICATION_ID + 1, new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Turn on ScamGuard screen check")
                .setContentText("It can't watch game chats (Roblox, Minecraft…) until you start it.")
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(this, 6, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0))).build());
    }

    private int idleTicks;
    private long lastNudge;

    /** Uses fresh rules when the hub answered, else the last ones it sent (so the limit still holds offline). */
    private void applyRules(@Nullable JSONObject sync) {
        SharedPreferences prefs = prefs(this);
        if (sync != null) {
            JSONObject policy = sync.optJSONObject("policy");
            if (policy != null) prefs.edit().putString("policy", policy.toString())
                    .putInt("server_used", sync.optInt("usedMin", 0)).apply();
        }
        JSONObject policy;
        try { policy = new JSONObject(prefs.getString("policy", "")); } catch (Exception none) { return; }
        int used = Math.max(usedMinutes(this), prefs.getInt("server_used", 0));
        Calendar now = Calendar.getInstance();
        ScreenTimePolicy.State state = ScreenTimePolicy.evaluate(policy.optInt("dailyLimitMin", 120), policy.optInt("bonusMin", 0),
                policy.optBoolean("locked"), policy.optBoolean("bedtimeEnabled"), policy.optString("bedStart"),
                policy.optString("bedEnd"), used, now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE));
        prefs.edit().putBoolean("locked", state.locked).putInt("remaining", state.remainingMin).putString("reason", state.reason.name()).apply();
        if (state.locked) lock.show(state.reason); else lock.dismiss();
        sendBroadcast(new Intent(ParentControlsActivity.ACTION_STATE).setPackage(getPackageName()));
    }

    private void addUsage(long seconds) {
        SharedPreferences prefs = prefs(this);
        String today = today();
        long total = (today.equals(prefs.getString("date", "")) ? prefs.getLong("seconds", 0) : 0) + seconds;
        prefs.edit().putString("date", today).putLong("seconds", total).apply();
    }

    static int usedMinutes(Context context) {
        SharedPreferences prefs = prefs(context);
        return today().equals(prefs.getString("date", "")) ? (int) (prefs.getLong("seconds", 0) / 60) : 0;
    }

    private static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override public void onDestroy() {
        running = false;
        main.removeCallbacks(tick);
        if (lock != null) lock.dismiss();
        super.onDestroy();
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }
}
