package org.scamguard.kids;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.net.Inet4Address;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/** Looks for the parent app on the same Wi-Fi or hotspot, so nobody has to type an address. Use on the main thread. */
final class ParentFinder {
    interface Callback { void found(Map<String, String> addressById); }

    private static final String TYPE = "_scamguard._tcp", PREFIX = "ScamGuard-";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean searching;

    private ParentFinder() { }

    /** Calls back once with everything found; with an id, as soon as that one parent phone answers. */
    static void find(Context context, String wantedId, Callback callback) {
        NsdManager nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        Map<String, String> found = new LinkedHashMap<>();
        if (nsd == null || searching) { callback.found(found); return; }
        searching = true;
        ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
        boolean[] state = new boolean[2]; // resolving, finished
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo info) {
                String name = info.getServiceName();
                if (name.startsWith(PREFIX) && (wantedId.isEmpty() || name.equals(PREFIX + wantedId))) MAIN.post(() -> { waiting.add(info); next(); });
            }
            /** Older Android versions resolve only one service at a time. */
            private void next() {
                if (state[0] || state[1] || waiting.isEmpty()) return;
                state[0] = true;
                nsd.resolveService(waiting.poll(), new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo info, int error) { MAIN.post(() -> { state[0] = false; next(); }); }
                    @Override public void onServiceResolved(NsdServiceInfo info) {
                        MAIN.post(() -> {
                            state[0] = false;
                            if (info.getHost() instanceof Inet4Address)
                                found.put(info.getServiceName().substring(PREFIX.length()), "http://" + info.getHost().getHostAddress() + ":" + info.getPort());
                            if (!wantedId.isEmpty() && !found.isEmpty()) finish(); else next();
                        });
                    }
                });
            }
            private void finish() {
                if (state[1]) return;
                state[1] = true;
                searching = false;
                try { nsd.stopServiceDiscovery(this); } catch (RuntimeException alreadyStopped) { /* fine */ }
                callback.found(found);
            }
            @Override public void onDiscoveryStarted(String type) { MAIN.postDelayed(this::finish, 4_000); }
            @Override public void onStartDiscoveryFailed(String type, int error) { MAIN.post(this::finish); }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }
            @Override public void onDiscoveryStopped(String type) { }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener); }
        catch (RuntimeException unavailable) { searching = false; callback.found(found); }
    }
}
