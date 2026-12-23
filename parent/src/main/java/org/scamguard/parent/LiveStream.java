package org.scamguard.parent;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicReference;

/** Reads the hub's MJPEG push stream and hands the newest frame to the UI; older frames are dropped, never queued. */
final class LiveStream {
    interface Listener { void frame(Bitmap bitmap); void expired(); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final HubApi api;
    private final Listener listener;
    private final AtomicReference<Bitmap> pending = new AtomicReference<>();
    private volatile boolean running;
    private volatile HttpURLConnection connection;

    LiveStream(HubApi api, Listener listener) { this.api = api; this.listener = listener; }

    boolean isRunning() { return running; }

    void start() {
        if (running) return;
        running = true;
        Thread thread = new Thread(this::loop, "live-stream");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        HttpURLConnection c = connection;
        if (c != null) new Thread(c::disconnect).start();
    }

    private void loop() {
        while (running) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(api.url() + "/api/parent/stream/" + api.token()).openConnection();
                connection = c;
                c.setConnectTimeout(2_500);
                c.setReadTimeout(8_000);
                int status = c.getResponseCode();
                if (status == 403) { running = false; MAIN.post(listener::expired); return; }
                if (status != 200) throw new IOException("status " + status);
                readParts(new BufferedInputStream(c.getInputStream(), 1 << 16));
            } catch (Exception ignored) {
            } finally {
                HttpURLConnection c = connection;
                if (c != null) c.disconnect();
            }
            if (running) try { Thread.sleep(700); } catch (InterruptedException e) { return; }
        }
    }

    private void readParts(InputStream in) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;   // half the memory and faster to draw
        while (running) {
            int length = -1;
            String line;
            while ((line = readLine(in)) != null) {
                if (line.isEmpty()) { if (length >= 0) break; else continue; }   // blank line ends the part headers
                if (line.regionMatches(true, 0, "Content-Length:", 0, 15)) length = Integer.parseInt(line.substring(15).trim());
            }
            if (line == null) return;
            if (length <= 0 || length > 4_000_000) throw new IOException("bad part");
            byte[] jpeg = new byte[length];
            for (int got = 0; got < length; ) {
                int n = in.read(jpeg, got, length - got);
                if (n < 0) return;
                got += n;
            }
            Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, length, options);
            if (bitmap == null) continue;
            if (pending.getAndSet(bitmap) == null) MAIN.post(() -> {
                Bitmap latest = pending.getAndSet(null);
                if (latest != null && running) listener.frame(latest);
            });
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') out.write(b);
            if (out.size() > 512) throw new IOException("line too long");
        }
        return b == -1 && out.size() == 0 ? null : out.toString("ISO-8859-1");
    }
}
