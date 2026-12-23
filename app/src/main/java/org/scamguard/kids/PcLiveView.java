package org.scamguard.kids;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sends explicitly approved, low-resolution live frames through an ADB USB tunnel. */
final class PcLiveView {
    private static final String PREFS = "pc_live_view";
    private static final String TOKEN = "session_token";
    private static final String SHARING = "sharing";
    static final String DEFAULT_HUB_URL = "http://127.0.0.1:8766";
    private static final String HUB_URL_KEY = "hub_url";
    private static volatile String hubUrl = DEFAULT_HUB_URL;
    static final int MAX_WIDTH = 720;
    private static final long FRAME_INTERVAL_MS = 20;
    private static final ExecutorService IO = Executors.newFixedThreadPool(4, r -> new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY); r.run(); }, "ScamGuard-Upload"));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.Semaphore UPLOADING = new java.util.concurrent.Semaphore(4);
    private static long lastFrameAt;

    private PcLiveView() { }

    interface PairCallback { void complete(boolean success, String message); }

    /** Hub address (loopback via adb reverse by default, or a LAN address the parent typed in). */
    static String hubUrl(Context context) {
        prefs(context);
        return hubUrl;
    }

    static boolean setHubUrl(Context context, String raw) {
        String url = raw == null ? "" : raw.trim().replaceAll("/+$", "");
        if (!url.matches("https?://[A-Za-z0-9.\\-]+(:\\d{2,5})?")) return false;
        prefs(context).edit().putString(HUB_URL_KEY, url).apply();
        hubUrl = url;
        return true;
    }

    /** Parent monitoring is separate from the PC live view: pairing a PC alone never starts it. */
    static boolean isParentLinked(Context context) { return isPaired(context) && prefs(context).getBoolean("parent_linked", false); }
    static void setParentLinked(Context context, boolean linked) { prefs(context).edit().putBoolean("parent_linked", linked).apply(); }

    static String token(Context context) { return prefs(context).getString(TOKEN, ""); }

    static boolean isPaired(Context context) { return !prefs(context).getString(TOKEN, "").isEmpty(); }
    static boolean isSharing(Context context) { return prefs(context).getBoolean(SHARING, false); }

    static void setSharing(Context context, boolean enabled) {
        SharedPreferences settings = prefs(context);
        boolean wasSharing = settings.getBoolean(SHARING, false);
        boolean next = enabled && !settings.getString(TOKEN, "").isEmpty();
        settings.edit().putBoolean(SHARING, next).apply();
        if (wasSharing && !next) {
            String token = settings.getString(TOKEN, "");
            if (!token.isEmpty()) IO.execute(() -> clearHostFrame(token));
        }
    }

    static void disconnect(Context context) {
        setSharing(context, false);
        prefs(context).edit().remove(TOKEN).putBoolean("parent_linked", false).apply();
    }

    static void pair(Context context, String code, PairCallback callback) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            HttpURLConnection connection = null;
            String token = "";
            try {
                JSONObject payload = new JSONObject().put("code", code.trim());
                connection = (HttpURLConnection) new URL(hubUrl + "/api/pair").openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(2_000);
                connection.setReadTimeout(2_000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream output = connection.getOutputStream()) { output.write(body); }
                if (connection.getResponseCode() == 200) {
                    try (java.io.InputStream input = connection.getInputStream();
                         ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[512];
                        int read;
                        while ((read = input.read(buffer)) != -1) bytes.write(buffer, 0, read);
                        token = new JSONObject(bytes.toString("UTF-8")).optString("token", "");
                    }
                }
            } catch (Exception ignored) {
                // Keep pairing failures child-friendly; the local host may not be running yet.
            } finally {
                if (connection != null) connection.disconnect();
            }
            boolean success = !token.isEmpty();
            if (success) prefs(app).edit().putString(TOKEN, token).putBoolean(SHARING, false).apply();
            String result = success ? "This PC is connected." : "Could not connect. Check the PC page and code.";
            boolean paired = success;
            MAIN.post(() -> callback.complete(paired, result));
        });
    }

    /** Cheap pre-check so the caller skips the bitmap copy when a frame would be dropped anyway. */
    static boolean wantsFrame(Context context) {
        return isSharing(context) && UPLOADING.availablePermits() > 0
                && SystemClock.elapsedRealtime() - lastFrameAt >= FRAME_INTERVAL_MS;
    }

    static void sendFrame(Context context, Bitmap frame) {
        sendFrame(context, frame, false);
    }

    /** Takes ownership of a preview bitmap so no extra full-size copy is needed. */
    static void sendOwnedFrame(Context context, Bitmap frame) {
        sendFrame(context, frame, true);
    }

    private static void sendFrame(Context context, Bitmap frame, boolean ownsFrame) {
        if (!isSharing(context) || !UPLOADING.tryAcquire()) {
            if (ownsFrame && !frame.isRecycled()) frame.recycle();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastFrameAt < FRAME_INTERVAL_MS) {
            UPLOADING.release();
            if (ownsFrame && !frame.isRecycled()) frame.recycle();
            return;
        }
        String token = prefs(context).getString(TOKEN, "");
        if (token.isEmpty()) {
            setSharing(context, false);
            UPLOADING.release();
            if (ownsFrame && !frame.isRecycled()) frame.recycle();
            return;
        }
        lastFrameAt = now;
        Bitmap scaled = null;
        try {
            int width = Math.min(frame.getWidth(), MAX_WIDTH);
            int height = Math.max(1, Math.round(frame.getHeight() * (width / (float) frame.getWidth())));
            Bitmap resized = Bitmap.createScaledBitmap(frame, width, height, true);
            scaled = resized == frame && !ownsFrame ? frame.copy(Bitmap.Config.ARGB_8888, false) : resized;
            if (ownsFrame && scaled != frame && !frame.isRecycled()) frame.recycle();
        } catch (RuntimeException ignored) {
            // A busy/low-memory phone skips this frame and continues checking locally.
        }
        if (scaled == null) {
            UPLOADING.release();
            if (ownsFrame && !frame.isRecycled()) frame.recycle();
            return;
        }
        Bitmap payload = scaled;
        IO.execute(() -> {
            HttpURLConnection connection = null;
            try {
                if (!isSharing(context) || !token.equals(prefs(context).getString(TOKEN, ""))) return;
                long t0 = SystemClock.elapsedRealtime();
                byte[] jpeg;
                try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    if (!payload.compress(Bitmap.CompressFormat.JPEG, 65, bytes)) return;
                    jpeg = bytes.toByteArray();
                }
                long t1 = SystemClock.elapsedRealtime();
                connection = (HttpURLConnection) new URL(hubUrl + "/api/frame").openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(1_000);
                connection.setReadTimeout(1_000);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(jpeg.length);
                connection.setRequestProperty("Content-Type", "image/jpeg");
                connection.setRequestProperty("Authorization", "Bearer " + token);
                try (OutputStream output = connection.getOutputStream()) { output.write(jpeg); }
                int status = connection.getResponseCode();
                if (status == 401) setSharing(context, false);
                android.util.Log.i("ScamGuardPerf", "live encode " + (t1 - t0) + " ms, upload " + (SystemClock.elapsedRealtime() - t1) + " ms");
            } catch (Exception ignored) {
                // Offline host: skip the frame. Never queue it for later delivery.
            } finally {
                if (connection != null) connection.disconnect();
                payload.recycle();
                UPLOADING.release();
            }
        });
    }

    static void sendHeartbeat(Context context) {
        if (!isSharing(context)) return;
        String token = prefs(context).getString(TOKEN, "");
        if (token.isEmpty()) {
            setSharing(context, false);
            return;
        }
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (power != null && !power.isInteractive()) {
            IO.execute(() -> clearHostFrame(token));
            return;
        }
        IO.execute(() -> {
            HttpURLConnection connection = null;
            try {
                if (!isSharing(context) || !token.equals(prefs(context).getString(TOKEN, ""))) return;
                connection = (HttpURLConnection) new URL(hubUrl + "/api/ping").openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(1_000);
                connection.setReadTimeout(1_000);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                if (connection.getResponseCode() == 401) setSharing(context, false);
            } catch (Exception ignored) {
                // The host expires old frames if the phone or USB link goes away.
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    private static SharedPreferences prefs(Context context) {
        SharedPreferences stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        hubUrl = stored.getString(HUB_URL_KEY, DEFAULT_HUB_URL);
        return stored;
    }

    private static void clearHostFrame(String token) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(hubUrl + "/api/stop").openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(1_000);
            connection.setReadTimeout(1_000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.getResponseCode();
        } catch (Exception ignored) {
            // The frame expires automatically if the PC is closed or disconnected.
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
