package org.scamguard.parent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Seven days of positions, the stops found in them, and the live listening session. Mirrors pc-dashboard/places.py. */
final class PlaceStore {
    private static final long KEEP_S = 7 * 86_400, ROUTE_S = 86_400;
    private static final int MAX_POINTS = 5_000, STOP_RADIUS_M = 120, STOP_MIN_S = 300, MAX_GAP_S = 45 * 60;

    private final File file;
    private final TreeMap<Long, JSONObject> points = new TreeMap<>();
    private Object sharing = JSONObject.NULL, listenOk = JSONObject.NULL;
    private String blocked = "";
    private boolean dirty;

    PlaceStore(File folder) {
        file = new File(folder, "places.json");
        try {
            JSONArray saved = new JSONArray(new String(FamilyStore.read(file), StandardCharsets.UTF_8));
            for (int i = 0; i < saved.length(); i++) points.put(saved.getJSONObject(i).getLong("at"), saved.getJSONObject(i));
        } catch (IOException | JSONException nothingYet) { /* start empty */ }
    }

    synchronized void save() {
        if (!dirty) return;
        try { FamilyStore.write(file, new JSONArray(points.values()).toString().getBytes(StandardCharsets.UTF_8)); dirty = false; } catch (IOException later) { /* stays dirty */ }
    }

    synchronized void clear() { points.clear(); dirty = true; save(); }

    private static JSONObject clean(Object raw, long now) throws JSONException {
        if (!(raw instanceof JSONObject)) return null;
        double[] v = new double[4];
        String[] keys = {"lat", "lng", "acc", "at"};
        for (int i = 0; i < 4; i++) {
            Object value = ((JSONObject) raw).opt(keys[i]);
            if (!(value instanceof Number)) return null;
            v[i] = ((Number) value).doubleValue();
            if (Double.isNaN(v[i]) || Double.isInfinite(v[i])) return null;
        }
        double at = v[3] / 1000;
        if (Math.abs(v[0]) > 90 || Math.abs(v[1]) > 180 || v[2] < 0 || v[2] > 5000 || at < now - KEEP_S || at > now + 120) return null;
        return new JSONObject().put("lat", Math.round(v[0] * 1e6) / 1e6).put("lng", Math.round(v[1] * 1e6) / 1e6).put("acc", Math.round(v[2])).put("at", (long) Math.min(at, now));
    }

    synchronized JSONObject report(JSONObject body) throws JSONException {
        JSONArray raw = body.has("points") ? body.optJSONArray("points") : new JSONArray();
        if (raw == null || raw.length() > 200) return null;
        if (body.opt("sharing") instanceof Boolean) sharing = body.get("sharing");
        if (body.opt("listenOk") instanceof Boolean) listenOk = body.get("listenOk");
        if (body.opt("blocked") instanceof String && body.getString("blocked").matches("|off|saver")) blocked = body.getString("blocked");
        long now = System.currentTimeMillis() / 1000;
        int accepted = 0;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject point = clean(raw.opt(i), now);
            if (point != null) { points.put(point.getLong("at"), point); accepted++; dirty = true; }
        }
        points.headMap(now - KEEP_S).clear();
        while (points.size() > MAX_POINTS) points.pollFirstEntry();
        return new JSONObject().put("accepted", accepted);
    }

    static double distance(JSONObject a, JSONObject b) {
        double x = Math.toRadians(b.optDouble("lng") - a.optDouble("lng")) * Math.cos(Math.toRadians((a.optDouble("lat") + b.optDouble("lat")) / 2));
        return 6_371_000 * Math.hypot(x, Math.toRadians(b.optDouble("lat") - a.optDouble("lat")));
    }

    /** Consecutive points that stay in one spot for a while. A long silence ends a stop: nobody knows where the phone was. */
    static List<JSONObject> stops(Iterable<JSONObject> points) throws JSONException {
        List<JSONObject> stops = new ArrayList<>(), group = new ArrayList<>();
        for (JSONObject p : points) {
            if (!group.isEmpty() && (p.getLong("at") - group.get(group.size() - 1).getLong("at") > MAX_GAP_S
                    || distance(group.get(0), p) > STOP_RADIUS_M + Math.min(p.optDouble("acc"), 300))) { close(group, stops); group.clear(); }
            group.add(p);
        }
        close(group, stops);
        return stops;
    }

    private static void close(List<JSONObject> group, List<JSONObject> stops) throws JSONException {
        if (group.isEmpty()) return;
        long from = group.get(0).getLong("at"), to = group.get(group.size() - 1).getLong("at");
        if (to - from < STOP_MIN_S) return;
        JSONObject best = group.get(0);
        for (JSONObject p : group) if (p.optDouble("acc") < best.optDouble("acc")) best = p;
        stops.add(new JSONObject().put("lat", best.getDouble("lat")).put("lng", best.getDouble("lng")).put("from", from).put("to", to));
    }

    synchronized JSONObject view(boolean hasChild) throws JSONException {
        JSONArray phones = new JSONArray();
        if (hasChild || !points.isEmpty()) {
            long now = System.currentTimeMillis() / 1000;
            List<JSONObject> day = new ArrayList<>(points.tailMap(now - ROUTE_S).values());
            JSONArray route = new JSONArray(), places = new JSONArray();
            int step = Math.max(1, (day.size() + 399) / 400);
            for (int i = (day.size() - 1) % step; i >= 0 && i < day.size(); i += step) route.put(day.get(i));
            List<JSONObject> stops = stops(points.tailMap(now - KEEP_S).values());
            for (int i = stops.size() - 1; i >= Math.max(0, stops.size() - 40); i--) places.put(stops.get(i));
            phones.put(new JSONObject().put("id", "child").put("label", "Child phone").put("sharing", hasChild ? sharing : false).put("listenOk", hasChild ? listenOk : false)
                    .put("blocked", blocked).put("latest", points.isEmpty() ? JSONObject.NULL : points.lastEntry().getValue()).put("route", route).put("stops", places));
        }
        return new JSONObject().put("phones", phones);
    }

    /** One time-limited session. Sound waits only in a few seconds of memory until it is played. */
    static final class Listening {
        static final int RATE = 16_000, MAX_CHUNK = 32_000;
        private long until, lastSound;
        private int session, sent;
        private final ArrayDeque<Object[]> chunks = new ArrayDeque<>();

        synchronized int left() { return (int) Math.max(0, (until - now() + 999) / 1000); }
        synchronized int start(int seconds) { until = now() + seconds * 1000L; chunks.clear(); lastSound = 0; notifyAll(); return ++session; }
        synchronized void stop(int mine) { if (mine == session) { until = 0; session++; chunks.clear(); notifyAll(); } }
        synchronized boolean hearing() { return left() > 0 && lastSound != 0 && now() - lastSound < 3_000; }

        /** Seconds left; 0 tells the child's phone to close its microphone. */
        synchronized int add(byte[] chunk) {
            if (left() == 0 || chunk.length == 0 || chunk.length > MAX_CHUNK || chunk.length % 2 != 0) return 0;
            chunks.add(new Object[]{++sent, chunk});
            while (chunks.size() > 24) chunks.poll();
            lastSound = now();
            notifyAll();
            return left();
        }

        /** Chunks newer than {@code after}, an empty list if none came for a second, or null once the session is over. */
        synchronized List<Object[]> next(int mine, int after) throws InterruptedException {
            long end = now() + 1_000;
            while (true) {
                if (mine != session || left() == 0) return null;
                List<Object[]> fresh = new ArrayList<>();
                for (Object[] c : chunks) if ((Integer) c[0] > after) fresh.add(c);
                long wait = end - now();
                if (!fresh.isEmpty() || wait <= 0) return fresh;
                wait(wait);
            }
        }

        private static long now() { return System.nanoTime() / 1_000_000; }
    }
}
