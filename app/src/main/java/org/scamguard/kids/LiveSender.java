package org.scamguard.kids;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/**
 * Sends the live screen over one open connection, in order. Only the newest picture waits to be sent, and it is
 * never dropped, so the parent always ends up seeing what is on the screen now.
 */
final class LiveSender {
    private static final int MAX_IN_FLIGHT = 3, BEST_QUALITY = 65, LOWEST_QUALITY = 40;
    private static final long RESEND_MS = 1_000, SILENCE_MS = 4_000;

    private static final Object LOCK = new Object();
    private static Bitmap waiting;
    private static long waitingSince;
    private static Thread sender;

    private LiveSender() { }

    /** Takes ownership of the picture. */
    static void offer(Context context, Bitmap picture) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (waiting != null) waiting.recycle();
            waiting = picture;
            waitingSince = SystemClock.elapsedRealtime();
            if (sender == null) {
                sender = new Thread(() -> run(app), "ScamGuard-Live");
                sender.start();
            }
            LOCK.notifyAll();
        }
    }

    private static void run(Context app) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        PowerManager power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        WifiManager.WifiLock awake = wifi == null ? null : wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "scamguard:live");
        if (awake != null) awake.acquire();
        Link link = null;
        byte[] last = null;
        int quality = BEST_QUALITY;
        try {
            while (true) {
                String url = PcLiveView.hubUrl(app), token = PcLiveView.token(app);
                if (link != null && !link.usable(url, token)) { link.close(); link = null; }
                Bitmap picture = null;
                long since = 0;
                synchronized (LOCK) {
                    if (!PcLiveView.isSharing(app)) { stopped(); return; }
                    long until = SystemClock.elapsedRealtime() + RESEND_MS;
                    for (long left; (waiting == null || (link != null && link.full())) && (link == null || !link.broken)
                            && (left = until - SystemClock.elapsedRealtime()) > 0; ) LOCK.wait(left);
                    if (link != null && (link.broken || link.full())) continue;
                    if (waiting != null) { picture = waiting; since = waitingSince; waiting = null; }
                }
                long start = SystemClock.elapsedRealtime();
                if (picture != null) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream(96 * 1024);
                    boolean made = picture.compress(Bitmap.CompressFormat.JPEG, quality, bytes);
                    picture.recycle();
                    if (!made) continue;
                    last = bytes.toByteArray();
                } else {
                    // A still screen: repeat the picture so the parent sees the view is alive.
                    if (last == null || (power != null && !power.isInteractive())) continue;
                    since = start;
                }
                if (!PcLiveView.isSharing(app)) continue;
                try {
                    if (link == null) link = new Link(app, url, token);
                    link.send(last, since, SystemClock.elapsedRealtime() - start);
                    if (link.delay > 220) quality = Math.max(LOWEST_QUALITY, quality - 3);
                    else if (link.delay < 120) quality = Math.min(BEST_QUALITY, quality + 1);
                } catch (IOException outOfReach) {
                    if (link != null) { link.close(); link = null; }
                    synchronized (LOCK) { LOCK.wait(300); }
                }
            }
        } catch (InterruptedException ending) {
            synchronized (LOCK) { stopped(); }
        } catch (RuntimeException | OutOfMemoryError failed) {
            android.util.Log.w("ScamGuardPerf", "live sender restarts", failed);
            synchronized (LOCK) { stopped(); }
        } finally {
            if (link != null) link.close();
            if (awake != null) awake.release();
        }
    }

    private static void stopped() {
        sender = null;
        if (waiting != null) { waiting.recycle(); waiting = null; }
    }

    /** One HTTP connection: several pictures may be on their way while a second thread reads the answers. */
    private static final class Link {
        private final String url, token, head;
        private final Socket socket = new Socket();
        private final OutputStream out;
        private final ArrayDeque<long[]> inFlight = new ArrayDeque<>(); // picture taken, sent, encode time, size
        volatile boolean broken;
        volatile long delay;

        Link(Context app, String url, String token) throws IOException {
            this.url = url;
            this.token = token;
            URL address = new URL(url);
            int port = address.getPort() < 0 ? 80 : address.getPort();
            head = "POST /api/frame HTTP/1.1\r\nHost: " + address.getHost() + ":" + port + "\r\nAuthorization: Bearer " + token
                    + "\r\nContent-Type: image/jpeg\r\nContent-Length: ";
            try {
                socket.setTcpNoDelay(true);
                socket.setSendBufferSize(256 * 1024);
                socket.connect(new InetSocketAddress(address.getHost(), port), 1_500);
                socket.setSoTimeout((int) SILENCE_MS);
                out = socket.getOutputStream();
                InputStream in = new BufferedInputStream(socket.getInputStream());
                Thread reader = new Thread(() -> answers(app, in), "ScamGuard-Live-answers");
                reader.setDaemon(true);
                reader.start();
            } catch (IOException | RuntimeException failed) { close(); throw failed; }
        }

        boolean usable(String nowUrl, String nowToken) { return !broken && url.equals(nowUrl) && token.equals(nowToken); }
        boolean full() { synchronized (LOCK) { return inFlight.size() >= MAX_IN_FLIGHT; } }

        void send(byte[] jpeg, long taken, long encode) throws IOException {
            synchronized (LOCK) { inFlight.add(new long[]{taken, SystemClock.elapsedRealtime(), encode, jpeg.length}); }
            byte[] top = (head + jpeg.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            byte[] all = java.util.Arrays.copyOf(top, top.length + jpeg.length);
            System.arraycopy(jpeg, 0, all, top.length, jpeg.length);
            out.write(all);
        }

        private void answers(Context app, InputStream in) {
            try {
                while (!broken) {
                    String status;
                    try { status = line(in); }
                    catch (SocketTimeoutException quiet) {
                        synchronized (LOCK) { if (inFlight.isEmpty()) continue; }
                        break;
                    }
                    int length = 0;
                    for (String h; !(h = line(in)).isEmpty(); )
                        if (h.regionMatches(true, 0, "Content-Length:", 0, 15)) length = Integer.parseInt(h.substring(15).trim());
                    while (length-- > 0) if (in.read() < 0) throw new IOException("closed");
                    long[] sent;
                    synchronized (LOCK) { sent = inFlight.poll(); LOCK.notifyAll(); }
                    if (sent == null) break;
                    if (status.contains(" 401 ")) { if (token.equals(PcLiveView.token(app))) PcLiveView.setSharing(app, false); break; }
                    long now = SystemClock.elapsedRealtime();
                    delay = delay == 0 ? now - sent[1] : (delay * 3 + now - sent[1]) / 4;
                    android.util.Log.i("ScamGuardPerf", "live encode " + sent[2] + " ms, upload " + (now - sent[1]) + " ms, " + sent[3] / 1024 + " KB, age " + (now - sent[0]) + " ms");
                }
            } catch (IOException | RuntimeException gone) { /* the sender opens a new connection */ }
            close();
        }

        private static String line(InputStream in) throws IOException {
            StringBuilder s = new StringBuilder();
            for (int b; (b = in.read()) != '\n'; ) {
                if (b < 0 || s.length() > 2_000) throw new IOException("closed");
                if (b != '\r') s.append((char) b);
            }
            return s.toString();
        }

        void close() {
            broken = true;
            try { socket.close(); } catch (IOException ignored) { }
            synchronized (LOCK) { LOCK.notifyAll(); }
        }
    }
}
