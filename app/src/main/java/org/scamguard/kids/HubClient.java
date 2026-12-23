package org.scamguard.kids;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Talks to the parent's phone using the token from pairing. Does nothing until a parent has linked this phone. */
final class HubClient {
    interface Callback { void done(JSONObject result); }

    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int SNAPSHOT_WIDTH = 360;
    private HubClient() { }

    static boolean isLinked(Context context) { return PcLiveView.isParentLinked(context); }

    /** JPEG bytes of the frame scaled for a parent preview. Blurred snapshots are already small. */
    static byte[] encodeSnapshot(Bitmap frame, boolean alreadyBlurred) {
        if (frame == null || frame.isRecycled()) return null;
        Bitmap scaled = frame;
        try {
            if (!alreadyBlurred && frame.getWidth() > SNAPSHOT_WIDTH) {
                int h = Math.max(1, Math.round(frame.getHeight() * (SNAPSHOT_WIDTH / (float) frame.getWidth())));
                scaled = Bitmap.createScaledBitmap(frame, SNAPSHOT_WIDTH, h, true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            return scaled.compress(Bitmap.CompressFormat.JPEG, alreadyBlurred ? 45 : 60, out) ? out.toByteArray() : null;
        } finally {
            if (scaled != frame) scaled.recycle();
        }
    }

    static boolean mustBlur(ScamDetector.Category category) {
        return category == ScamDetector.Category.SENSITIVE_CONTENT || category == ScamDetector.Category.ADULT_WEBSITE;
    }

    /** Sends a flagged item. Images of possible adult content are only ever sent already blurred. */
    static void postEvent(Context context, ScamDetector.Finding finding, byte[] jpeg, boolean blurred) {
        if (!isLinked(context)) return;
        boolean image = finding.category == ScamDetector.Category.SENSITIVE_CONTENT;
        boolean web = finding.category == ScamDetector.Category.WEB_THREAT || finding.category == ScamDetector.Category.ADULT_WEBSITE;
        try {
            JSONObject body = new JSONObject().put("kind", image ? "image" : web ? "web" : "message")
                    .put("category", finding.category.name()).put("reason", finding.reason)
                    .put("excerpt", finding.excerpt).put("blurred", blurred)
                    .put("message", finding.message).put("terms", new org.json.JSONArray(ScamDetector.flaggedWords(finding)));
            if (jpeg != null && (blurred || !mustBlur(finding.category)))
                body.put("snapshot", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            AlertOutbox.add(context, body);
        } catch (Exception ignored) { }
    }

    /** Child pressed Help: tells the parent app with a short brief and the last screen seen (never adult content). */
    static void postHelp(Context context, String brief, byte[] jpeg) {
        if (!isLinked(context)) return;
        try {
            JSONObject body = new JSONObject().put("kind", "message").put("category", "HELP_REQUEST")
                    .put("reason", "Your child asked for help").put("excerpt", brief).put("blurred", false);
            if (jpeg != null) body.put("snapshot", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            AlertOutbox.add(context, body);
        } catch (Exception ignored) { }
    }

    static void sync(Context context, Callback callback) { request(context, "GET", "/api/child/sync", null, callback); }

    static void postUsage(Context context, int minutes, boolean watching) {
        try { request(context, "POST", "/api/child/usage", new JSONObject().put("minutes", minutes).put("watching", watching), null); }
        catch (Exception ignored) { }
    }

    static void postPlaces(Context context, org.json.JSONArray points, boolean sharing, String blocked, boolean listenOk, Callback callback) {
        try { request(context, "POST", "/api/child/places", new JSONObject().put("points", points).put("sharing", sharing).put("blocked", blocked).put("listenOk", listenOk), callback); }
        catch (Exception failed) { post(callback, null); }
    }

    static void requestReply(Context context, String incoming, String draft, ScamDetector.Finding finding, Callback callback) {
        try {
            request(context, "POST", "/api/child/replies", new JSONObject().put("incoming", incoming).put("draft", draft)
                    .put("category", finding.category.name()).put("reason", finding.reason), callback);
        } catch (Exception failed) { post(callback, null); }
    }

    static void replyStatus(Context context, int id, Callback callback) { request(context, "GET", "/api/child/replies/" + id, null, callback); }

    static void requestMoreTime(Context context, int minutes, String note, Callback callback) {
        try { request(context, "POST", "/api/child/time-requests", new JSONObject().put("minutes", minutes).put("note", note), callback); }
        catch (Exception failed) { post(callback, null); }
    }

    /** Blocking send for the outbox; 0 means the parent's phone was out of reach. */
    static int sendNow(Context context, String path, byte[] json) {
        String token = PcLiveView.token(context);
        if (token.isEmpty()) return 0;
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(PcLiveView.hubUrl(context) + path).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(2_500);
            connection.setReadTimeout(6_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(json.length);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) { out.write(json); }
            return connection.getResponseCode();
        } catch (Exception outOfReach) { return 0; }
        finally { if (connection != null) connection.disconnect(); }
    }

    private static void post(Callback callback, JSONObject result) {
        if (callback != null) MAIN.post(() -> callback.done(result));
    }

    private static void request(Context context, String method, String path, JSONObject body, Callback callback) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            String token = PcLiveView.token(app);
            if (token.isEmpty()) { post(callback, null); return; }
            HttpURLConnection connection = null;
            JSONObject result = null;
            try {
                connection = (HttpURLConnection) new URL(PcLiveView.hubUrl(app) + path).openConnection();
                connection.setRequestMethod(method);
                connection.setConnectTimeout(2_500);
                connection.setReadTimeout(4_000);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    try (OutputStream out = connection.getOutputStream()) { out.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
                }
                int status = connection.getResponseCode();
                if (status == 200) {
                    try (InputStream in = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[4096];
                        int read;
                        while ((read = in.read(buffer)) != -1) bytes.write(buffer, 0, read);
                        result = new JSONObject(bytes.toString("UTF-8"));
                    }
                } else if (status == 401 && token.equals(PcLiveView.token(app))) { // a late answer to an old link must not end a new one
                    result = new JSONObject().put("unlinked", true);
                }
            } catch (Exception ignored) {
                // Parent's phone out of reach: this phone keeps its last known rules.
            } finally {
                if (connection != null) connection.disconnect();
            }
            post(callback, result);
        });
    }
}
