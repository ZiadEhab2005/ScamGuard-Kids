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

/** The link to the parent's phone, and the live screen the child chose to show there. */
final class PcLiveView {
    private static final String PREFS = "pc_live_view";
    private static final String TOKEN = "session_token";
    private static final String SHARING = "sharing";
    private static final String PARENT_ID = "parent_id";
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

    /** Where the parent's phone answers. */
    static String hubUrl(Context context) {
        prefs(context);
        return hubUrl;
    }

    private static String cleanUrl(String raw) {
        String url = raw.trim().replaceAll("/+$", "");
        if (!url.startsWith("http")) url = "http://" + url;
        return url.matches("https?://[A-Za-z0-9.\\-]+(:\\d{2,5})?") ? url : null;
    }

    static boolean isParentLinked(Context context) { return isPaired(context) && prefs(context).getBoolean("parent_linked", false); }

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
        prefs(context).edit().remove(TOKEN).remove(PARENT_ID).putBoolean("parent_linked", false).apply();
        AlertOutbox.clear(context);
    }

    /** With an empty address, looks for the parent's phone on this Wi-Fi first. */
    static void pair(Context context, String address, String code, PairCallback callback) {
        Context app = context.getApplicationContext();
        String digits = code.replaceAll("\\D", "");
        if (digits.length() != 8) { callback.complete(false, "Type the 8-digit code from your parent's app."); return; }
        if (!address.trim().isEmpty()) {
            String url = cleanUrl(address);
            if (url == null) callback.complete(false, "That address doesn't look right.");
            else tryPair(app, java.util.Collections.singletonList(url), digits, callback);
            return;
        }
        ParentFinder.find(app, "", found -> {
            if (found.isEmpty()) callback.complete(false, "Couldn't find your parent's phone. Put both phones on the same Wi-Fi, or type the address shown in your parent's app.");
            else tryPair(app, new java.util.ArrayList<>(found.values()), digits, callback);
        });
    }

    private static void tryPair(Context app, java.util.List<String> urls, String code, PairCallback callback) {
        IO.execute(() -> {
            boolean answered = false;
            for (String url : urls) {
                try {
                    JSONObject reply = exchange(url + "/api/pair", new JSONObject().put("code", code));
                    answered = true;
                    String token = reply == null ? "" : reply.optString("token");
                    if (token.isEmpty()) continue;
                    prefs(app).edit().putString(HUB_URL_KEY, url).putString(TOKEN, token).putString(PARENT_ID, reply.optString("id"))
                            .putBoolean(SHARING, false).putBoolean("parent_linked", true).commit();
                    hubUrl = url;
                    MAIN.post(() -> callback.complete(true, "Linked to your parent."));
                    return;
                } catch (Exception outOfReach) { /* try the next one */ }
            }
            String why = answered ? "That code didn't work. Ask your parent for a new one." : "Couldn't reach your parent's phone. Are both on the same Wi-Fi?";
            MAIN.post(() -> callback.complete(false, why));
        });
    }

    /** JSON POST, or GET without a body. Null when the other side refused; throws when it could not be reached. */
    private static JSONObject exchange(String url, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(3_000);
            connection.setReadTimeout(3_000);
            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream output = connection.getOutputStream()) { output.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            if (connection.getResponseCode() != 200) return null;
            try (java.io.InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[512];
                for (int read; (read = input.read(buffer)) != -1 && bytes.size() < 20_000; ) bytes.write(buffer, 0, read);
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally { connection.disconnect(); }
    }

    /** The parent's phone got a new Wi-Fi address: find it again. It must prove it knows our secret before it is sent to it. */
    static void findParentAgain(Context context) {
        Context app = context.getApplicationContext();
        String id = prefs(app).getString(PARENT_ID, ""), token = token(app);
        if (id.isEmpty() || token.isEmpty()) return;
        ParentFinder.find(app, id, found -> {
            String url = found.get(id);
            if (url == null || url.equals(hubUrl)) return;
            IO.execute(() -> {
                try {
                    byte[] raw = new byte[16];
                    new java.security.SecureRandom().nextBytes(raw);
                    String question = new java.math.BigInteger(1, raw).toString(16);
                    JSONObject reply = exchange(url + "/api/prove/" + question, null);
                    javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                    mac.init(new javax.crypto.spec.SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                    String expected = String.format("%064x", new java.math.BigInteger(1, mac.doFinal(question.getBytes(StandardCharsets.UTF_8))));
                    if (reply == null || !expected.equals(reply.optString("proof")) || !token.equals(token(app))) return;
                    prefs(app).edit().putString(HUB_URL_KEY, url).commit();
                    hubUrl = url;
                } catch (Exception notThere) { /* the next failed sync looks again */ }
            });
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
                if (status == 401 && token.equals(token(context))) setSharing(context, false);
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
                if (connection.getResponseCode() == 401 && token.equals(token(context))) setSharing(context, false);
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
            // The frame expires automatically if the connection is gone.
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
