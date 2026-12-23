package org.scamguard.parent;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Plays the sound around the child's phone while connected. Hanging up closes the microphone there; nothing is saved. */
final class SoundStream {
    interface Listener { void level(float loudness, boolean hearing); void ended(boolean reached); }

    private static final int RATE = 16_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HubApi api;
    private final Listener listener;
    private volatile boolean running = true;
    private volatile HttpURLConnection connection;

    SoundStream(HubApi api, int seconds, Listener listener) {
        this.api = api;
        this.listener = listener;
        new Thread(() -> run(seconds), "sound-stream").start();
    }

    void stop() {
        running = false;
        HttpURLConnection c = connection;
        if (c != null) new Thread(c::disconnect).start();
    }

    private void run(int seconds) {
        AudioTrack track = null;
        boolean reached = false, heard = false;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(api.url() + "/api/parent/listen/" + seconds).openConnection();
            connection = c;
            c.setConnectTimeout(2_500);
            c.setReadTimeout(6_000);
            c.setRequestProperty("X-Parent-Key", api.token());
            if (c.getResponseCode() != 200) return;
            reached = true;
            int size = Math.max(RATE, AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT));
            track = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                    new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                    size, AudioTrack.MODE_STREAM, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
            track.play();
            InputStream in = c.getInputStream();
            byte[] buffer = new byte[3_200]; // 100 ms
            int kept = 0, n;
            while (running && (n = in.read(buffer, kept, buffer.length - kept)) >= 0) {
                kept += n;
                int whole = kept & ~1; // a sample is two bytes; a read may end in the middle of one
                if (whole == 0) continue;
                double sum = 0;
                for (int i = 0; i < whole; i += 2) { int s = (short) ((buffer[i] & 0xFF) | buffer[i + 1] << 8); sum += (double) s * s; }
                double loudness = Math.sqrt(sum / (whole / 2));
                heard |= loudness > 0;
                float level = (float) Math.min(1, Math.max(0, (Math.log10(Math.max(1, loudness)) - 1.7) / 2.5));
                boolean hearing = heard;
                main.post(() -> { if (running) listener.level(level, hearing); });
                track.write(buffer, 0, whole);
                if (kept > whole) buffer[0] = buffer[whole];
                kept -= whole;
            }
        } catch (Exception closed) {
            // Hung up, timed out or out of reach.
        } finally {
            if (track != null) track.release();
            HttpURLConnection c = connection;
            if (c != null) c.disconnect();
            boolean wasReached = reached;
            main.post(() -> listener.ended(wasReached));
        }
    }
}
