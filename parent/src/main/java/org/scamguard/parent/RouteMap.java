package org.scamguard.parent;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.LruCache;
import android.view.View;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Draws the day's route, the stops and the current position. Street pictures come from OpenStreetMap, and only
 * after the parent agreed, because asking for them tells that server which area is being looked at.
 */
final class RouteMap extends View {
    private static final int TILE = 256;
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> TILES = new LruCache<>(48);

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Set<String> loading = new HashSet<>();
    private final float density;
    private final Path clip = new Path();
    private final List<double[]> route = new ArrayList<>(), stops = new ArrayList<>(); // map units 0..1
    private double[] now;
    private float accuracyM;
    private double nowLat;
    private boolean streets;

    RouteMap(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
    }

    void setStreets(boolean on) { streets = on; invalidate(); }

    void show(JSONObject phone) {
        route.clear();
        stops.clear();
        JSONArray points = phone.optJSONArray("route"), places = phone.optJSONArray("stops");
        for (int i = 0; points != null && i < points.length(); i++) route.add(world(points.optJSONObject(i)));
        long dayAgo = System.currentTimeMillis() / 1000 - 86_400;
        for (int i = 0; places != null && i < places.length(); i++) if (places.optJSONObject(i).optLong("to") >= dayAgo) stops.add(world(places.optJSONObject(i)));
        JSONObject latest = phone.optJSONObject("latest");
        now = latest == null ? null : world(latest);
        accuracyM = latest == null ? 0 : (float) latest.optDouble("acc");
        nowLat = latest == null ? 0 : latest.optDouble("lat");
        invalidate();
    }

    /** Web Mercator, the projection the street pictures use. */
    private static double[] world(JSONObject p) {
        double lat = Math.toRadians(Math.max(-85, Math.min(85, p.optDouble("lat"))));
        return new double[]{(p.optDouble("lng") + 180) / 360, (1 - Math.log(Math.tan(lat) + 1 / Math.cos(lat)) / Math.PI) / 2};
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        clip.reset();
        clip.addRoundRect(new RectF(0, 0, w, h), 16 * density, 16 * density, Path.Direction.CW);
        canvas.clipPath(clip);
        canvas.drawColor(0xFFE4EFEC);
        List<double[]> all = new ArrayList<>(route);
        if (now != null) all.add(now);
        if (all.isEmpty()) return;
        double minX = 1, maxX = 0, minY = 1, maxY = 0;
        for (double[] p : all) { minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]); minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]); }
        float unit = TILE * density / 1.6f; // drawn size of one street picture
        int zoom = 17;
        while (zoom > 2 && ((maxX - minX) * unit * (1 << zoom) > w * 0.75 || (maxY - minY) * unit * (1 << zoom) > h * 0.68)) zoom--;
        double scale = unit * (1 << zoom), left = (minX + maxX) / 2 * scale - w / 2f, top = (minY + maxY) / 2 * scale - h / 2f;

        if (streets) drawStreets(canvas, zoom, unit, left, top);
        else {
            line.setColor(0xFFD3E3DF); line.setStrokeWidth(density);
            for (float x = 0; x < w; x += 32 * density) canvas.drawLine(x, 0, x, h, line);
            for (float y = 0; y < h; y += 32 * density) canvas.drawLine(0, y, w, y, line);
        }
        line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(4 * density); line.setStrokeJoin(Paint.Join.ROUND); line.setColor(0xFF5B43D6);
        Path path = new Path();
        for (int i = 0; i < route.size(); i++) {
            float x = (float) (route.get(i)[0] * scale - left), y = (float) (route.get(i)[1] * scale - top);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        canvas.drawPath(path, line);
        text.setColor(0xFFFFFFFF); text.setTextSize(12 * density);
        for (int i = stops.size() - 1; i >= 0; i--) { // the newest stop is number 1 and drawn last
            float x = (float) (stops.get(i)[0] * scale - left), y = (float) (stops.get(i)[1] * scale - top);
            fill.setColor(0xFF5B43D6);
            canvas.drawCircle(x, y, 11 * density, fill);
            canvas.drawText(String.valueOf(i + 1), x, y + 4.5f * density, text);
        }
        if (now != null) {
            float x = (float) (now[0] * scale - left), y = (float) (now[1] * scale - top);
            double metre = scale / (40_075_017 * Math.cos(Math.toRadians(nowLat)));
            fill.setColor(0x332D7FF9);
            canvas.drawCircle(x, y, (float) Math.max(16 * density, Math.min(w, accuracyM * metre)), fill);
            fill.setColor(0xFFFFFFFF); canvas.drawCircle(x, y, 9 * density, fill);
            fill.setColor(0xFF2D7FF9); canvas.drawCircle(x, y, 6.5f * density, fill);
        }
        if (streets) {
            String credit = "© OpenStreetMap contributors";
            text.setTextSize(10 * density); text.setColor(0xFF33424A);
            float width = text.measureText(credit) + 10 * density;
            fill.setColor(0xCCFFFFFF); canvas.drawRect(w - width, h - 16 * density, w, h, fill);
            canvas.drawText(credit, w - width / 2, h - 4.5f * density, text);
        }
    }

    private void drawStreets(Canvas canvas, int zoom, float unit, double left, double top) {
        int count = 1 << zoom;
        for (int tx = (int) Math.floor(left / unit); tx * (double) unit < left + getWidth(); tx++)
            for (int ty = (int) Math.floor(top / unit); ty * (double) unit < top + getHeight(); ty++) {
                if (ty < 0 || ty >= count) continue;
                String key = zoom + "/" + Math.floorMod(tx, count) + "/" + ty;
                Bitmap tile = TILES.get(key);
                float x = (float) (tx * (double) unit - left), y = (float) (ty * (double) unit - top);
                if (tile != null) canvas.drawBitmap(tile, null, new RectF(x, y, x + unit + 0.5f, y + unit + 0.5f), null);
                else load(key);
            }
    }

    private void load(String key) {
        if (!loading.add(key)) return;
        IO.execute(() -> {
            Bitmap tile = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://tile.openstreetmap.org/" + key + ".png").openConnection();
                c.setConnectTimeout(5_000);
                c.setReadTimeout(8_000);
                c.setRequestProperty("User-Agent", "ScamGuardParent/0.1 (Android)");
                if (c.getResponseCode() == 200) try (InputStream in = c.getInputStream()) { tile = BitmapFactory.decodeStream(in); }
                c.disconnect();
            } catch (Exception offline) { /* the route still shows without streets */ }
            Bitmap done = tile;
            postDelayed(() -> { loading.remove(key); if (done != null) { TILES.put(key, done); invalidate(); } }, done == null ? 15_000 : 0);
        });
    }
}
