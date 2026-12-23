package org.scamguard.parent;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Parent-side client for the hub. The parent token is created by pairing with a one-use code. */
final class HubApi {
    interface Json { void done(int status, JSONObject body); }
    interface Image { void done(Bitmap bitmap); }

    static final String DEFAULT_URL = "http://127.0.0.1:8766";
    private static final ExecutorService IO = Executors.newFixedThreadPool(3);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;

    HubApi(Context context) { prefs = context.getSharedPreferences("hub_link", Context.MODE_PRIVATE); }

    String url() { return prefs.getString("url", DEFAULT_URL); }
    String token() { return prefs.getString("token", ""); }
    boolean linked() { return !token().isEmpty(); }
    void unlink() { prefs.edit().remove("token").apply(); }

    static boolean validUrl(String value) { return value != null && value.matches("https?://[A-Za-z0-9.\\-]+(:\\d{2,5})?"); }

    void pair(String address, String code, Json callback) {
        String base = address.trim().replaceAll("/+$", "");
        if (!validUrl(base)) { MAIN.post(() -> callback.done(0, null)); return; }
        IO.execute(() -> {
            try {
                Raw raw = call(base, "POST", "/api/parent/pair", new JSONObject().put("code", code.trim()), null);
                JSONObject body = raw.json();
                if (raw.status == 200 && body != null && !body.optString("token").isEmpty())
                    prefs.edit().putString("url", base).putString("token", body.getString("token")).apply();
                MAIN.post(() -> callback.done(raw.status, body));
            } catch (Exception failed) { MAIN.post(() -> callback.done(0, null)); }
        });
    }

    void get(String path, Json callback) { json("GET", path, null, callback); }
    void post(String path, JSONObject body, Json callback) { json("POST", path, body, callback); }

    private void json(String method, String path, JSONObject body, Json callback) {
        String base = url(), token = token();
        IO.execute(() -> {
            try {
                Raw raw = call(base, method, path, body, token);
                JSONObject parsed = raw.json();
                if (raw.status == 403) unlink();   // the hub no longer knows this parent token
                MAIN.post(() -> callback.done(raw.status, parsed));
            } catch (Exception failed) { MAIN.post(() -> callback.done(0, null)); }
        });
    }

    /** Snapshots never change once stored, so each is downloaded once. */
    private static final LruCache<Integer, Bitmap> SNAPSHOTS = new LruCache<Integer, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(Integer key, Bitmap value) { return value.getByteCount(); }
    };

    void snapshot(int eventId, Image callback) {
        Bitmap cached = SNAPSHOTS.get(eventId);
        if (cached != null) { callback.done(cached); return; }
        String base = url(), token = token();
        IO.execute(() -> {
            Bitmap bitmap = null;
            try {
                Raw raw = call(base, "GET", "/api/parent/events/" + eventId + "/snapshot", null, token);
                if (raw.status == 200) bitmap = BitmapFactory.decodeByteArray(raw.bytes, 0, raw.bytes.length);
            } catch (Exception ignored) { }
            Bitmap result = bitmap;
            if (result != null) SNAPSHOTS.put(eventId, result);
            MAIN.post(() -> callback.done(result));
        });
    }

    private static final class Raw {
        int status; byte[] bytes = new byte[0];
        JSONObject json() { try { return new JSONObject(new String(bytes, StandardCharsets.UTF_8)); } catch (Exception e) { return null; } }
    }

    private static Raw call(String base, String method, String path, JSONObject body, String token) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(2_500);
            c.setReadTimeout(5_000);
            if (token != null && !token.isEmpty()) c.setRequestProperty("X-Parent-Key", token);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = c.getOutputStream()) { out.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            }
            Raw raw = new Raw();
            raw.status = c.getResponseCode();
            InputStream in = raw.status >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) try (InputStream stream = in; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = stream.read(buffer)) != -1) bytes.write(buffer, 0, read);
                raw.bytes = bytes.toByteArray();
            }
            return raw;
        } finally { c.disconnect(); }
    }
}
