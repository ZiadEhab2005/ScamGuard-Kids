package org.scamguard.kids;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
import androidx.core.app.NotificationCompat;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/**
 * Opens the microphone when the linked parent asks to hear what is around the phone. Never secret: the child
 * switched it on, the phone buzzes, and a banner stays on screen for as long as the microphone is open.
 * Sound goes straight to the parent and is not saved.
 */
final class ParentListening {
    private static final int RATE = 16_000, CHUNK = RATE * 2 / 5; // 200 ms
    private static final long LONGEST_MS = 5 * 60_000, OUT_OF_REACH_MS = 5_000;
    private static final int NOTIFICATION_ID = 4105;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView banner;
    private volatile boolean open;
    private long blockedUntil;

    ParentListening(Context context) { this.context = context.getApplicationContext(); }

    static boolean permitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }
    /** Without the on-screen banner there is no listening. */
    static boolean isAllowed(Context context) {
        return GuardService.prefs(context).getBoolean("allow_listening", false) && permitted(context) && ScreenTimeLock.canDraw(context);
    }

    boolean isOpen() { return open; }

    /** Main thread, with every sync: opens when the parent asks, closes when they stop or the child switches it off. */
    void onAsked(int seconds) {
        if (seconds <= 0 || !isAllowed(context)) { open = false; return; }
        if (open || banner != null || SystemClock.elapsedRealtime() < blockedUntil) return;
        if (!showBanner()) return;
        open = true;
        GuardService.prefs(context).edit().putLong("last_listened", System.currentTimeMillis()).apply();
        Thread thread = new Thread(this::run, "ScamGuard-Listening");
        thread.start();
    }

    void close() { open = false; }

    private void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        AudioRecord recorder = null;
        try {
            Thread.sleep(700); // the banner and buzz come first
            int size = Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 4);
            recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) return;
            recorder.startRecording();
            long started = SystemClock.elapsedRealtime(), lastSent = started;
            byte[] chunk = new byte[CHUNK];
            while (open && SystemClock.elapsedRealtime() - started < LONGEST_MS) {
                int got = 0;
                while (got < chunk.length) {
                    int n = recorder.read(chunk, got, chunk.length - got);
                    if (n <= 0) return;
                    got += n;
                }
                int left = send(chunk);
                if (left == 0) return;
                if (left > 0) lastSent = SystemClock.elapsedRealtime();
                else if (SystemClock.elapsedRealtime() - lastSent > OUT_OF_REACH_MS) return;
            }
        } catch (Exception microphoneBusy) {
            android.util.Log.w("ScamGuard", "Listening stopped", microphoneBusy);
        } finally {
            if (recorder != null) { try { recorder.stop(); } catch (IllegalStateException neverStarted) { } recorder.release(); }
            main.post(this::ended);
        }
    }

    /** Seconds the parent still wants to listen, or -1 if they could not be reached. */
    private int send(byte[] chunk) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(PcLiveView.hubUrl(context) + "/api/child/audio").openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(1_500);
            connection.setReadTimeout(2_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(chunk.length);
            connection.setRequestProperty("Authorization", "Bearer " + PcLiveView.token(context));
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            try (OutputStream out = connection.getOutputStream()) { out.write(chunk); }
            if (connection.getResponseCode() != 200) return 0;
            byte[] answer = new byte[128];
            int n;
            // Reading to the end keeps the connection open for the next chunk.
            try (InputStream in = connection.getInputStream()) { n = in.read(answer); while (in.read() >= 0) { } }
            return new JSONObject(new String(answer, 0, Math.max(0, n), "UTF-8")).optInt("secondsLeft", 0);
        } catch (Exception outOfReach) {
            if (connection != null) connection.disconnect();
            return -1;
        }
    }

    private void ended() {
        open = false;
        blockedUntil = SystemClock.elapsedRealtime() + 1_500;
        WindowManager windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (banner != null) try { windows.removeView(banner); } catch (RuntimeException gone) { }
        banner = null;
        ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
    }

    private boolean showBanner() {
        float density = context.getResources().getDisplayMetrics().density;
        TextView view = new TextView(context);
        view.setText("🎤  Your parent is listening");
        view.setTextColor(0xFFFFFFFF);
        view.setTextSize(14);
        view.setPadding((int) (16 * density), (int) (8 * density), (int) (16 * density), (int) (8 * density));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0xFFC23B2E);
        shape.setCornerRadius(40 * density);
        view.setBackground(shape);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = (int) (30 * density);
        try { ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).addView(view, lp); } catch (RuntimeException refused) { return false; }
        banner = view;
        ((NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID,
                new NotificationCompat.Builder(context, GuardService.CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setContentTitle("Your parent is listening").setContentText("The microphone is on. It closes when they stop.").setOngoing(true).build());
        Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator != null) {
            if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 180, 120, 180}, -1)); else vibrator.vibrate(300);
        }
        try { RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)).play(); } catch (RuntimeException noSound) { }
        return true;
    }
}
