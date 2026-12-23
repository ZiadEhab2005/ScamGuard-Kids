package org.scamguard.kids;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Alerts wait here, in the app's private folder, until the parent's phone has them. Pictures are already blurred if they must be. */
final class AlertOutbox {
    private static final int MAX_WAITING = 40;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static int counter;

    private AlertOutbox() { }

    private static File folder(Context context) { return new File(context.getFilesDir(), "waiting_alerts"); }

    private static File[] waiting(Context context) {
        File[] files = folder(context).listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) return new File[0];
        Arrays.sort(files);
        return files;
    }

    static void add(Context context, JSONObject alert) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            try {
                long now = System.currentTimeMillis();
                byte[] data = alert.put("at", now).toString().getBytes("UTF-8");
                folder(app).mkdirs();
                File file = new File(folder(app), String.format(java.util.Locale.US, "%015d-%04d.json", now, counter++ % 10_000)), part = new File(file.getPath() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(part)) { out.write(data); }
                if (!part.renameTo(file)) throw new IOException("rename failed");
                File[] all = waiting(app);
                for (int i = 0; i < all.length - MAX_WAITING; i++) all[i].delete();
            } catch (Exception fullOrBroken) { return; }
            deliver(app);
        });
    }

    /** Called whenever the parent's phone answers. */
    static void flush(Context context) {
        Context app = context.getApplicationContext();
        IO.execute(() -> deliver(app));
    }

    private static void deliver(Context context) {
        for (File file : waiting(context)) {
            byte[] data = new byte[(int) file.length()];
            try (FileInputStream in = new FileInputStream(file)) {
                for (int got = 0, n; got < data.length && (n = in.read(data, got, data.length - got)) > 0; ) got += n;
            } catch (IOException unreadable) { file.delete(); continue; }
            int status = HubClient.sendNow(context, "/api/child/events", data);
            if (status != 200 && status != 400) return; // out of reach: keep it for later
            file.delete();
        }
    }

    static void clear(Context context) {
        Context app = context.getApplicationContext();
        IO.execute(() -> { for (File file : waiting(app)) file.delete(); });
    }
}
