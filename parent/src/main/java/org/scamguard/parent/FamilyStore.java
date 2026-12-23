package org.scamguard.parent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Everything the parent's phone remembers: the linked child phone, rules, alerts with pictures, and requests.
 * Kept in this app's private folder. Mirrors pc-dashboard/hub.py and policy.py; keep the JSON shapes in step.
 */
final class FamilyStore {
    /** Told about things the parent should look at; called on a server thread. */
    interface Watcher { void needsParent(boolean request, String title, String text); }

    private static final int MAX_EVENTS = 200, MAX_SNAPSHOT = 400_000, MAX_SNAPSHOT_TOTAL = 40_000_000;
    private static final long REPLY_TTL_MS = 15 * 60_000, CODE_MS = 10 * 60_000;
    private static final Set<String> CATEGORIES = new HashSet<>(Arrays.asList("PII", "TRADING_SCAM", "SCAM_SIGNAL", "GROOMING_SIGNAL",
            "SENSITIVE_CONTENT", "WEB_THREAT", "ADULT_WEBSITE", "HELP_REQUEST"));
    private static final Set<String> KINDS = new HashSet<>(Arrays.asList("message", "web", "image"));

    private final SecureRandom random = new SecureRandom();
    private final File folder, stateFile;
    private final String ownToken;
    private final List<String> viewers = new ArrayList<>();
    private String childToken = "", serverId = "";
    private JSONObject policy = defaults();
    private String usageDay = today(), bonusDay = today();
    private int usedMin, nextId = 1;
    private Boolean watching;
    private long childSeenAt;
    private final List<JSONObject> events = new ArrayList<>(), replies = new ArrayList<>(), timeRequests = new ArrayList<>();
    private String childCode = "", viewerCode = "";
    private long codesUntil;
    private final List<Long> failures = new ArrayList<>();
    private boolean dirty;
    Watcher watcher;

    FamilyStore(File folder, String ownToken) {
        this.folder = folder;
        this.ownToken = ownToken;
        folder.mkdirs();
        stateFile = new File(folder, "family.json");
        load();
        if (serverId.isEmpty()) { serverId = randomToken(9); dirty = true; save(); }
    }

    // ---- storage --------------------------------------------------------------------------
    private void load() {
        try {
            JSONObject saved = new JSONObject(new String(read(stateFile), StandardCharsets.UTF_8));
            serverId = saved.optString("id");
            childToken = saved.optString("child");
            strings(saved.optJSONArray("viewers"), viewers);
            policy = sanitize(saved.getJSONObject("policy"), defaults());
            policy.put("bonusMin", saved.getJSONObject("policy").optInt("bonusMin"));
            usageDay = saved.optString("usageDay", usageDay);
            bonusDay = saved.optString("bonusDay", bonusDay);
            usedMin = saved.optInt("usedMin");
            nextId = saved.optInt("nextId", 1);
            objects(saved.optJSONArray("events"), events);
            objects(saved.optJSONArray("replies"), replies);
            objects(saved.optJSONArray("timeRequests"), timeRequests);
        } catch (IOException | JSONException firstStart) { /* nothing saved yet, or damaged: start clean */ }
    }

    /** Called often by the service; writes only when something changed. */
    synchronized void save() {
        if (!dirty) return;
        try {
            JSONObject all = new JSONObject().put("id", serverId).put("child", childToken).put("viewers", new JSONArray(viewers)).put("policy", policy)
                    .put("usageDay", usageDay).put("bonusDay", bonusDay).put("usedMin", usedMin).put("nextId", nextId)
                    .put("events", new JSONArray(events)).put("replies", new JSONArray(replies)).put("timeRequests", new JSONArray(timeRequests));
            write(stateFile, all.toString().getBytes(StandardCharsets.UTF_8));
            dirty = false;
        } catch (IOException | JSONException tryAgainLater) { /* stays dirty */ }
    }

    static byte[] read(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        int got = 0;
        try (InputStream in = new FileInputStream(file)) {
            for (int n; got < data.length && (n = in.read(data, got, data.length - got)) > 0; ) got += n;
        }
        if (got != data.length) throw new IOException("short read");
        return data;
    }

    static void write(File file, byte[] data) throws IOException {
        File next = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(next)) { out.write(data); out.getFD().sync(); }
        if (!next.renameTo(file)) throw new IOException("rename failed");
    }

    // ---- who is who -----------------------------------------------------------------------
    String id() { return serverId; }

    synchronized JSONObject newCodes() throws JSONException {
        childCode = String.format(Locale.US, "%08d", random.nextInt(100_000_000));
        viewerCode = String.format(Locale.US, "%08d", random.nextInt(100_000_000));
        codesUntil = now() + CODE_MS;
        failures.clear();
        return new JSONObject().put("childCode", childCode).put("parentCode", viewerCode).put("expiresInSeconds", CODE_MS / 1000);
    }

    /** One-use code to a secret token. Five wrong guesses lock pairing for a minute. */
    synchronized String pair(boolean child, String code) {
        for (Iterator<Long> i = failures.iterator(); i.hasNext(); ) if (now() - i.next() > 60_000) i.remove();
        if (failures.size() >= 5) return null;
        String expected = child ? childCode : viewerCode;
        if (expected.isEmpty() || now() > codesUntil || !same(expected, code)) { failures.add(now()); return null; }
        String token = randomToken(32);
        if (child) { childToken = token; childCode = ""; watching = null; childSeenAt = now(); }
        else { viewers.add(token); viewerCode = ""; }
        dirty = true;
        save();
        return token;
    }

    synchronized void unlinkChild() { childToken = ""; watching = null; childSeenAt = 0; dirty = true; save(); }
    synchronized boolean isChild(String token) { return !childToken.isEmpty() && same(childToken, token); }
    /** Shows the child's phone that this is still its own parent, without sending the shared secret. */
    synchronized JSONObject prove(String question) throws JSONException {
        if (childToken.isEmpty()) return null;
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(childToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder hex = new StringBuilder();
            for (byte b : mac.doFinal(question.getBytes(StandardCharsets.UTF_8))) hex.append(String.format("%02x", b));
            return new JSONObject().put("proof", hex.toString());
        } catch (java.security.GeneralSecurityException impossible) { return null; }
    }
    synchronized boolean hasChild() { return !childToken.isEmpty(); }
    synchronized boolean isParent(String token) {
        if (same(ownToken, token)) return true;
        for (String viewer : viewers) if (same(viewer, token)) return true;
        return false;
    }
    synchronized void childSeen() { childSeenAt = now(); }

    // ---- rules and time -------------------------------------------------------------------
    private static JSONObject defaults() {
        try {
            return new JSONObject().put("dailyLimitMin", 120).put("bedtimeEnabled", false).put("bedStart", "21:00").put("bedEnd", "07:00")
                    .put("locked", false).put("lockReason", "").put("bonusMin", 0).put("childAge", 10).put("blurBadWords", true);
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static int minutesOf(String clock) {
        if (clock == null || !clock.matches("\\d{1,2}:\\d{1,2}")) return -1;
        int h = Integer.parseInt(clock.split(":")[0]), m = Integer.parseInt(clock.split(":")[1]);
        return h < 24 && m < 60 ? h * 60 + m : -1;
    }

    /** Unknown keys and bad values are ignored. */
    static JSONObject sanitize(JSONObject update, JSONObject current) throws JSONException {
        JSONObject out = new JSONObject(current.toString());
        if (update.opt("childAge") instanceof Integer && update.getInt("childAge") >= 5 && update.getInt("childAge") <= 17) {
            int age = update.getInt("childAge");
            out.put("childAge", age);
            if (Boolean.TRUE.equals(update.opt("applyAgeDefaults")))
                out.put("dailyLimitMin", age <= 8 ? 60 : age <= 12 ? 90 : 150).put("bedStart", age <= 8 ? "19:30" : age <= 12 ? "20:30" : "22:00")
                        .put("bedEnd", "07:00").put("bedtimeEnabled", true).put("blurBadWords", true);
        }
        if (update.opt("dailyLimitMin") instanceof Integer) out.put("dailyLimitMin", Math.min(1440, Math.max(0, update.getInt("dailyLimitMin"))));
        for (String key : new String[]{"blurBadWords", "bedtimeEnabled", "locked"}) if (update.opt(key) instanceof Boolean) out.put(key, update.getBoolean(key));
        for (String key : new String[]{"bedStart", "bedEnd"}) if (update.opt(key) instanceof String && minutesOf(update.getString(key)) >= 0) out.put(key, update.getString(key));
        if (update.opt("lockReason") instanceof String) out.put("lockReason", clip(update.opt("lockReason"), 120));
        return out;
    }

    synchronized JSONObject setPolicy(JSONObject update) throws JSONException {
        rollDay();
        policy = sanitize(update, policy);
        if (!policy.getBoolean("locked")) policy.put("lockReason", "");
        dirty = true;
        save();
        return new JSONObject().put("policy", policy).put("state", state());
    }

    static JSONObject evaluate(JSONObject policy, int used, int minuteOfDay) throws JSONException {
        int limit = Math.max(0, policy.optInt("dailyLimitMin")) + Math.max(0, policy.optInt("bonusMin")), left = Math.max(0, limit - Math.max(0, used));
        int start = minutesOf(policy.optString("bedStart")), end = minutesOf(policy.optString("bedEnd"));
        boolean night = policy.optBoolean("bedtimeEnabled") && start >= 0 && end >= 0 && start != end
                && (start < end ? minuteOfDay >= start && minuteOfDay < end : minuteOfDay >= start || minuteOfDay < end);
        String reason = policy.optBoolean("locked") ? "parent" : night ? "bedtime" : used >= limit ? "limit" : "";
        return new JSONObject().put("locked", !reason.isEmpty()).put("reason", reason).put("remainingMin", left);
    }

    private JSONObject state() throws JSONException {
        Calendar c = Calendar.getInstance();
        return evaluate(policy, usedMin, c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE));
    }

    private void rollDay() throws JSONException {
        String today = today();
        if (!usageDay.equals(today)) { usageDay = today; usedMin = 0; dirty = true; }
        if (!bonusDay.equals(today)) { bonusDay = today; policy.put("bonusMin", 0); dirty = true; }
    }

    synchronized void resetUsage() { usedMin = 0; dirty = true; }

    synchronized void reportUsage(Object minutes, Object watchingNow) throws JSONException {
        if (watchingNow instanceof Boolean) watching = (Boolean) watchingNow;
        if (!(minutes instanceof Integer) || (Integer) minutes < 0 || (Integer) minutes > 1440) return;
        rollDay();
        if ((Integer) minutes > usedMin) { usedMin = (Integer) minutes; dirty = true; }
    }

    synchronized JSONObject forChild() throws JSONException {
        rollDay();
        JSONArray decided = new JSONArray(), granted = new JSONArray();
        for (JSONObject r : last(replies, 20)) decided.put(new JSONObject().put("id", r.getInt("id")).put("status", replyStatus(r)).put("note", r.optString("note")));
        for (JSONObject t : last(timeRequests, 10)) granted.put(new JSONObject().put("id", t.getInt("id")).put("status", t.getString("status")).put("minutes", t.getInt("minutes")));
        return new JSONObject().put("policy", policy).put("state", state()).put("usedMin", usedMin).put("date", usageDay).put("replies", decided).put("timeRequests", granted);
    }

    // ---- alerts ---------------------------------------------------------------------------
    synchronized JSONObject addEvent(JSONObject body) throws JSONException {
        String category = body.optString("category"), kind = body.optString("kind");
        if (!CATEGORIES.contains(category) || !KINDS.contains(kind)) return null;
        boolean blurred = Boolean.TRUE.equals(body.opt("blurred"));
        // Possible adult pictures are only kept when the child's phone blurred them first.
        boolean pictureAllowed = blurred || !(category.equals("SENSITIVE_CONTENT") || category.equals("ADULT_WEBSITE"));
        byte[] picture = pictureAllowed ? picture(body.opt("snapshot")) : null;
        JSONArray terms = new JSONArray(), given = body.optJSONArray("terms");
        for (int i = 0; given != null && i < Math.min(8, given.length()); i++) { String t = clip(given.opt(i), 200); if (!t.isEmpty()) terms.put(t); }
        if (body.has("at")) for (JSONObject e : events) if (e.optLong("sentAt") == body.optLong("at") && e.optString("category").equals(category)) return e; // sent twice
        int id = nextId++;
        boolean stored = false;
        if (picture != null) try { write(snapshotFile(id), picture); stored = true; } catch (IOException full) { /* the alert matters more than its picture */ }
        long at = body.opt("at") instanceof Number ? body.getLong("at") : now(); // sent late if the parent was out of reach
        if (at > now() || at < now() - 7 * 86_400_000L) at = now();
        JSONObject event = new JSONObject().put("id", id).put("kind", kind).put("category", category).put("reason", clip(body.opt("reason"), 200))
                .put("excerpt", clip(body.opt("excerpt"), 160)).put("source", clip(body.opt("source"), 60)).put("device", "Child phone").put("time", iso(at))
                .put("blurred", blurred).put("ack", false).put("message", clip(body.opt("message"), 1500)).put("terms", terms).put("verdict", JSONObject.NULL)
                .put("hasSnapshot", stored).put("size", stored ? picture.length : 0).put("sentAt", body.optLong("at"));
        events.add(0, event);
        long total = 0;
        for (JSONObject e : events) total += e.optInt("size");
        while (events.size() > MAX_EVENTS || total > MAX_SNAPSHOT_TOTAL) {
            JSONObject dropped = events.remove(events.size() - 1);
            total -= dropped.optInt("size");
            snapshotFile(dropped.getInt("id")).delete();
        }
        dirty = true;
        if (watcher != null) watcher.needsParent(false, category.equals("HELP_REQUEST") ? "Your child asked for help" : "ScamGuard: something was flagged",
                category.equals("HELP_REQUEST") ? event.getString("excerpt") : event.getString("reason"));
        return event;
    }

    private static byte[] picture(Object encoded) {
        if (!(encoded instanceof String) || ((String) encoded).length() > MAX_SNAPSHOT * 4 / 3 + 8) return null;
        byte[] raw = base64((String) encoded);
        return raw != null && raw.length > 4 && raw.length <= MAX_SNAPSHOT && isJpeg(raw) ? raw : null;
    }

    static boolean isJpeg(byte[] b) {
        int n = b.length;
        return n > 4 && b[0] == (byte) 0xFF && b[1] == (byte) 0xD8 && b[n - 2] == (byte) 0xFF && b[n - 1] == (byte) 0xD9;
    }

    /** Plain decoder: java.util.Base64 needs Android 8, android.util.Base64 is missing in desktop tests. */
    static byte[] base64(String s) {
        int end = s.length();
        if (end % 4 != 0) return null;
        while (end > 0 && s.charAt(end - 1) == '=' && s.length() - end < 2) end--;
        byte[] out = new byte[end * 3 / 4];
        int bits = 0, have = 0, n = 0;
        for (int i = 0; i < end; i++) {
            char c = s.charAt(i);
            int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
            if (v < 0) return null;
            bits = bits << 6 | v;
            have += 6;
            if (have >= 8) { have -= 8; out[n++] = (byte) (bits >> have); }
        }
        return out;
    }

    private File snapshotFile(int id) { return new File(folder, "alert-" + id + ".jpg"); }

    synchronized byte[] snapshot(int id) {
        for (JSONObject e : events) if (e.optInt("id") == id && e.optBoolean("hasSnapshot")) try { return read(snapshotFile(id)); } catch (IOException gone) { return null; }
        return null;
    }

    /** verdict null only marks the alert as seen; judging it does that too. */
    synchronized boolean answerEvent(int id, String verdict) throws JSONException {
        if (verdict != null && !verdict.equals("correct") && !verdict.equals("wrong")) return false;
        for (JSONObject e : events) if (e.optInt("id") == id) {
            e.put("ack", true);
            if (verdict != null) e.put("verdict", verdict);
            return dirty = true;
        }
        return false;
    }

    // ---- replies and extra time -----------------------------------------------------------
    private String replyStatus(JSONObject reply) throws JSONException {
        // Fails closed: an unanswered reply is not approved.
        if (reply.getString("status").equals("pending") && now() - reply.getLong("createdAt") > REPLY_TTL_MS) { reply.put("status", "expired"); dirty = true; }
        return reply.getString("status");
    }

    synchronized JSONObject addReply(JSONObject body) throws JSONException {
        String draft = clip(body.opt("draft"), 500);
        if (draft.isEmpty()) return null;
        JSONObject reply = new JSONObject().put("id", nextId++).put("incoming", clip(body.opt("incoming"), 500)).put("draft", draft)
                .put("category", CATEGORIES.contains(body.optString("category")) ? body.getString("category") : "SCAM_SIGNAL")
                .put("reason", clip(body.opt("reason"), 200)).put("device", "Child phone").put("status", "pending").put("note", "")
                .put("time", iso(now())).put("createdAt", now());
        replies.add(reply);
        while (replies.size() > 100) replies.remove(0);
        dirty = true;
        if (watcher != null) watcher.needsParent(true, "Your child wants to send a reply", "It looks risky. Open to approve or refuse.");
        return reply;
    }

    synchronized JSONObject reply(int id) throws JSONException {
        for (JSONObject r : replies) if (r.getInt("id") == id) return new JSONObject().put("id", id).put("status", replyStatus(r)).put("note", r.optString("note"));
        return null;
    }

    synchronized JSONObject decideReply(int id, String decision, Object note) throws JSONException {
        if (!decision.equals("approved") && !decision.equals("denied")) return null;
        for (JSONObject r : replies) if (r.getInt("id") == id && replyStatus(r).equals("pending")) {
            dirty = true;
            return r.put("status", decision).put("note", clip(note, 200));
        }
        return null;
    }

    synchronized JSONObject addTimeRequest(JSONObject body) throws JSONException {
        Object minutes = body.opt("minutes");
        if (!(minutes instanceof Integer) || (Integer) minutes < 5 || (Integer) minutes > 120 || pending(timeRequests) >= 5) return null;
        JSONObject request = new JSONObject().put("id", nextId++).put("minutes", minutes).put("note", clip(body.opt("note"), 160)).put("device", "Child phone")
                .put("status", "pending").put("time", iso(now()));
        timeRequests.add(request);
        while (timeRequests.size() > 30) timeRequests.remove(0);
        dirty = true;
        if (watcher != null) watcher.needsParent(true, "Your child asks for more time", minutes + " more minutes. Open to approve or refuse.");
        return request;
    }

    synchronized JSONObject decideTime(int id, String decision) throws JSONException {
        if (!decision.equals("approved") && !decision.equals("denied")) return null;
        for (JSONObject t : timeRequests) if (t.getInt("id") == id && t.getString("status").equals("pending")) {
            t.put("status", decision);
            // Approving a request from a phone the parent locked also unlocks it.
            if (decision.equals("approved")) { rollDay(); policy.put("bonusMin", Math.min(600, policy.getInt("bonusMin") + t.getInt("minutes"))).put("locked", false); }
            dirty = true;
            return t;
        }
        return null;
    }

    private static int pending(List<JSONObject> list) { int n = 0; for (JSONObject o : list) if (o.optString("status").equals("pending")) n++; return n; }

    // ---- the parent's view ----------------------------------------------------------------
    synchronized JSONObject overview() throws JSONException {
        rollDay();
        for (JSONObject r : replies) replyStatus(r);
        double ago = (now() - childSeenAt) / 1000.0;
        int unread = 0;
        for (JSONObject e : events) if (!e.optBoolean("ack")) unread++;
        return new JSONObject()
                .put("child", new JSONObject().put("devices", hasChild() ? new JSONArray().put("Child phone") : new JSONArray())
                        .put("lastSeenSeconds", childSeenAt == 0 ? JSONObject.NULL : ago).put("online", hasChild() && childSeenAt != 0 && ago < 45)
                        .put("watching", watching == null ? JSONObject.NULL : watching))
                .put("policy", policy).put("state", state()).put("usedMin", usedMin)
                .put("usageByDevice", hasChild() ? new JSONObject().put("Child phone", usedMin) : new JSONObject())
                .put("events", new JSONArray(events.subList(0, Math.min(60, events.size())))).put("replies", newestFirst(last(replies, 30)))
                .put("timeRequests", newestFirst(last(timeRequests, 15)))
                .put("counts", new JSONObject().put("unread", unread).put("pendingReplies", pending(replies)).put("pendingTime", pending(timeRequests)))
                .put("linkOpen", !childCode.isEmpty()).put("demo", false);
    }

    // ---- small helpers --------------------------------------------------------------------
    private static List<JSONObject> last(List<JSONObject> list, int n) { return list.subList(Math.max(0, list.size() - n), list.size()); }
    private static JSONArray newestFirst(List<JSONObject> list) { JSONArray out = new JSONArray(); for (int i = list.size() - 1; i >= 0; i--) out.put(list.get(i)); return out; }
    private static void strings(JSONArray from, List<String> to) { for (int i = 0; from != null && i < from.length(); i++) to.add(from.optString(i)); }
    private static void objects(JSONArray from, List<JSONObject> to) { for (int i = 0; from != null && i < from.length(); i++) if (from.optJSONObject(i) != null) to.add(from.optJSONObject(i)); }
    private static String clip(Object value, int limit) { if (!(value instanceof String)) return ""; String s = ((String) value).trim(); return s.length() > limit ? s.substring(0, limit) : s; }
    private static long now() { return System.currentTimeMillis(); }
    private static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    private static String iso(long at) { return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date(at)); }
    private static boolean same(String a, String b) { return b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)); }
    private String randomToken(int bytes) { return randomToken(random, bytes); }
    static String randomToken(SecureRandom random, int bytes) {
        String letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        byte[] raw = new byte[bytes * 4 / 3];
        random.nextBytes(raw);
        StringBuilder out = new StringBuilder();
        for (byte b : raw) out.append(letters.charAt(b & 63));
        return out.toString();
    }
}
