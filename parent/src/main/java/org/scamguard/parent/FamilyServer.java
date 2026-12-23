package org.scamguard.parent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The link between the two phones, running inside the parent app: the child's phone connects straight to it over
 * Wi-Fi, so no computer or internet service sits in between. Same protocol as pc-dashboard/server.py.
 */
final class FamilyServer {
    static final int PORT = 8777;
    private static final int MAX_BODY = 2_000_000, FRESH_MS = 6_000;

    private final FamilyStore store;
    private final PlaceStore places;
    private final PlaceStore.Listening listening = new PlaceStore.Listening();
    private final ExecutorService workers = new ThreadPoolExecutor(2, 48, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private volatile ServerSocket socket;

    private final Object frameLock = new Object();
    private byte[] frame;
    private long frameAt;
    private int frameVersion;

    FamilyServer(FamilyStore store, PlaceStore places) { this.store = store; this.places = places; }

    void start(int port) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port));
        socket = s;
        Thread thread = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    Socket client = s.accept();
                    try { workers.execute(() -> serve(client)); } catch (RuntimeException tooMany) { client.close(); }
                } catch (IOException closedOrBroken) { /* the loop ends when the socket is closed */ }
            }
        }, "family-server");
        thread.setDaemon(true);
        thread.start();
    }

    int port() { return socket.getLocalPort(); }
    void stop() { try { if (socket != null) socket.close(); } catch (IOException ignored) { } workers.shutdownNow(); }

    // ---- HTTP -----------------------------------------------------------------------------
    private static final class Request {
        String method, path;
        final Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
        String header(String name) { String v = headers.get(name); return v == null ? "" : v; }
        String bearer() { String v = header("authorization"); return v.startsWith("Bearer ") ? v.substring(7) : ""; }
        JSONObject json() throws JSONException { return body.length == 0 ? null : new JSONObject(new String(body, StandardCharsets.UTF_8)); }
    }

    private void serve(Socket client) {
        try (Socket c = client) {
            c.setSoTimeout(20_000);
            c.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(c.getInputStream(), 1 << 14);
            OutputStream out = new BufferedOutputStream(c.getOutputStream(), 1 << 14);
            for (Request r; (r = read(in, out)) != null; ) {
                try { if (!answer(r, out)) return; }
                catch (JSONException | NumberFormatException bad) { json(out, 400, new JSONObject().put("error", "bad request")); }
                out.flush();
                if (r.header("connection").equalsIgnoreCase("close")) return;
            }
        } catch (IOException | JSONException | InterruptedException gone) { /* the other phone hung up */ }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        for (int b; (b = in.read()) >= 0; ) {
            if (b == '\n') return s.toString().trim();
            if (s.length() > 8_000) throw new IOException("line too long");
            s.append((char) b);
        }
        return null;
    }

    private static Request read(InputStream in, OutputStream out) throws IOException {
        String first = line(in);
        if (first == null) return null;
        String[] parts = first.split(" ");
        if (parts.length != 3) return null;
        Request r = new Request();
        r.method = parts[0];
        r.path = parts[1].split("\\?", 2)[0];
        for (String h; (h = line(in)) != null && !h.isEmpty(); ) {
            int colon = h.indexOf(':');
            if (colon > 0 && r.headers.size() < 60) r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
        }
        int length = 0;
        try { length = Integer.parseInt(r.headers.containsKey("content-length") ? r.header("content-length") : "0"); } catch (NumberFormatException bad) { return null; }
        if (length < 0 || length > MAX_BODY || !r.header("transfer-encoding").isEmpty()) return null;
        if (r.header("expect").equalsIgnoreCase("100-continue")) { out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); out.flush(); }
        r.body = new byte[length];
        for (int got = 0; got < length; ) { int n = in.read(r.body, got, length - got); if (n < 0) return null; got += n; }
        return r;
    }

    private static void send(OutputStream out, int status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + " " + (status < 300 ? "OK" : "Error") + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
    }

    private boolean json(OutputStream out, int status, JSONObject body) throws IOException {
        String text;
        synchronized (store) { text = body.toString(); } // answers may share live objects with the store
        send(out, status, "application/json; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
        return true;
    }
    private boolean fail(OutputStream out, int status) throws IOException, JSONException { return json(out, status, new JSONObject().put("error", status == 401 ? "pair this phone first" : status == 403 ? "no access" : "not accepted")); }
    private boolean result(OutputStream out, JSONObject body, int otherwise) throws IOException, JSONException { return body != null ? json(out, 200, body) : fail(out, otherwise); }
    private static boolean empty(OutputStream out) throws IOException { out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); return true; }

    // ---- routes; false closes the connection ------------------------------------------------
    private boolean answer(Request r, OutputStream out) throws IOException, JSONException, InterruptedException {
        String path = r.path;
        boolean post = r.method.equals("POST");
        if (!post && !r.method.equals("GET")) return fail(out, 405);
        if (path.equals("/api/ping-hub")) return json(out, 200, new JSONObject().put("service", "scamguard-parent").put("version", 3).put("id", store.id()));
        if (!post && path.matches("/api/prove/[0-9a-f]{8,40}")) return result(out, store.prove(path.substring(11)), 404);
        if (post && (path.equals("/api/pair") || path.equals("/api/parent/pair"))) {
            JSONObject body = r.json();
            String token = body == null ? null : store.pair(path.equals("/api/pair"), body.optString("code"));
            return token == null ? fail(out, 403) : json(out, 200, new JSONObject().put("token", token).put("id", store.id()));
        }
        if (!post && path.startsWith("/api/parent/stream/")) return store.isParent(path.substring(19)) ? liveStream(out) : fail(out, 403);
        if (path.startsWith("/api/parent/") || path.equals("/api/status")) {
            String key = r.header("x-parent-key").isEmpty() ? r.header("x-dashboard-key") : r.header("x-parent-key");
            return store.isParent(key) ? parent(r, post, out) : fail(out, 403);
        }
        boolean childPath = path.startsWith("/api/child/") || path.equals("/api/frame") || path.equals("/api/ping") || path.equals("/api/stop");
        if (!childPath) return fail(out, 404);
        if (!store.isChild(r.bearer())) return fail(out, 401);
        store.childSeen();
        return child(r, post, out);
    }

    private boolean child(Request r, boolean post, OutputStream out) throws IOException, JSONException {
        String path = r.path;
        if (!post) {
            if (path.equals("/api/child/sync")) return json(out, 200, forChild());
            if (path.matches("/api/child/replies/\\d{1,9}")) return result(out, store.reply(number(path, 4)), 404);
            return fail(out, 404);
        }
        switch (path) {
            case "/api/frame":
                if (!FamilyStore.isJpeg(r.body)) return fail(out, 400);
                synchronized (frameLock) { frame = r.body; frameAt = System.nanoTime(); frameVersion++; frameLock.notifyAll(); }
                return empty(out);
            case "/api/ping": synchronized (frameLock) { if (frame != null) frameAt = System.nanoTime(); } return empty(out);
            case "/api/stop": synchronized (frameLock) { frame = null; } return empty(out);
            case "/api/child/audio": return json(out, 200, new JSONObject().put("secondsLeft", listening.add(r.body)));
            default:
        }
        JSONObject body = r.json();
        if (body == null) return fail(out, 400);
        switch (path) {
            case "/api/child/events": return result(out, store.addEvent(body), 400);
            case "/api/child/usage": store.reportUsage(body.opt("minutes"), body.opt("watching")); return json(out, 200, forChild());
            case "/api/child/replies": return result(out, store.addReply(body), 400);
            case "/api/child/time-requests": return result(out, store.addTimeRequest(body), 400);
            case "/api/child/places": return result(out, places.report(body), 400);
            default: return fail(out, 404);
        }
    }

    private JSONObject forChild() throws JSONException { return store.forChild().put("listenSeconds", listening.left()); }

    private boolean parent(Request r, boolean post, OutputStream out) throws IOException, JSONException, InterruptedException {
        String path = r.path;
        if (!post) {
            if (path.equals("/api/parent/overview")) return json(out, 200, store.overview().put("live", liveInfo()).put("listening", listening.hearing()));
            if (path.equals("/api/status")) return json(out, 200, liveInfo().put("paired", store.hasChild()).put("hasFrame", frame != null).put("frameVersion", frameVersion));
            if (path.equals("/api/parent/places")) return json(out, 200, places.view(store.hasChild()));
            if (path.matches("/api/parent/events/\\d{1,9}/snapshot")) {
                byte[] picture = store.snapshot(number(path, 4));
                if (picture == null) return fail(out, 404);
                send(out, 200, "image/jpeg", picture);
                return true;
            }
            if (path.matches("/api/parent/listen/\\d{1,3}")) return listen(number(path, 4), out);
            return fail(out, 404);
        }
        if (path.equals("/api/parent/codes")) return json(out, 200, store.newCodes());
        JSONObject body = r.json();
        if (body == null) return fail(out, 400);
        JSONObject ok = new JSONObject().put("ok", true);
        switch (path) {
            case "/api/parent/policy": return json(out, 200, store.setPolicy(body));
            case "/api/parent/usage-reset": store.resetUsage(); return json(out, 200, ok);
            case "/api/parent/places/clear": places.clear(); return json(out, 200, ok);
            case "/api/parent/unlink": store.unlinkChild(); synchronized (frameLock) { frame = null; } return json(out, 200, ok);
            default:
        }
        if (path.matches("/api/parent/events/\\d{1,9}/ack")) return result(out, store.answerEvent(number(path, 4), null) ? ok : null, 404);
        if (path.matches("/api/parent/events/\\d{1,9}/verdict")) return result(out, store.answerEvent(number(path, 4), body.optString("verdict")) ? ok : null, 404);
        if (path.matches("/api/parent/replies/\\d{1,9}")) return result(out, store.decideReply(number(path, 4), body.optString("decision"), body.opt("note")), 409);
        if (path.matches("/api/parent/time-requests/\\d{1,9}")) return result(out, store.decideTime(number(path, 4), body.optString("decision")), 409);
        return fail(out, 404);
    }

    private static int number(String path, int part) { return Integer.parseInt(path.split("/")[part]); }

    // ---- live screen and sound --------------------------------------------------------------
    private boolean fresh() { return frame != null && System.nanoTime() - frameAt < FRESH_MS * 1_000_000L; }

    private JSONObject liveInfo() throws JSONException {
        synchronized (frameLock) { return new JSONObject().put("live", fresh()).put("frameAge", frame == null ? JSONObject.NULL : (System.nanoTime() - frameAt) / 1e9); }
    }

    private static void streamHead(OutputStream out, String type) throws IOException {
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    /** MJPEG push: every picture goes out the moment the child's phone delivers it; a slow viewer skips some. */
    private boolean liveStream(OutputStream out) throws IOException, InterruptedException {
        streamHead(out, "multipart/x-mixed-replace; boundary=frame");
        int sent = -1;
        long lastWrite = System.nanoTime();
        while (!Thread.currentThread().isInterrupted()) {
            byte[] picture;
            synchronized (frameLock) {
                if (frameVersion == sent || !fresh()) frameLock.wait(1_000);
                picture = fresh() ? frame : null;
                if (picture != null) sent = frameVersion;
            }
            if (picture == null) { if (System.nanoTime() - lastWrite > 20_000_000_000L) return false; continue; }
            out.write(("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + picture.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(picture);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            lastWrite = System.nanoTime();
        }
        return false;
    }

    /** Raw 16-bit mono sound. The session, and with it the child's microphone, ends with this connection. */
    private boolean listen(int seconds, OutputStream out) throws IOException, JSONException, InterruptedException {
        if (seconds < 1 || seconds > 300) return fail(out, 400);
        int session = listening.start(seconds), sent = 0;
        try {
            streamHead(out, "application/octet-stream");
            for (List<Object[]> chunks; (chunks = listening.next(session, sent)) != null; ) {
                for (Object[] chunk : chunks) { out.write((byte[]) chunk[1]); sent = (Integer) chunk[0]; }
                if (chunks.isEmpty()) out.write(new byte[320]); // 10 ms of silence: notices at once if the parent hung up
                out.flush();
            }
        } finally { listening.stop(session); }
        return false;
    }

    void save() { store.save(); places.save(); }
}
