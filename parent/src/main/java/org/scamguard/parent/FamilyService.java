package org.scamguard.parent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Keeps the link to the child's phone open while the parent app is closed, and shows its alerts at once. */
public final class FamilyService extends Service {
    private static final int NOTE_RUNNING = 1;
    private static FamilyServer server;   // survives screen rotations; lives as long as the service
    private HandlerThread background;
    private Handler handler;
    private PowerManager.WakeLock awake;
    private WifiManager.WifiLock wifi;
    private NsdManager nsd;
    private NsdManager.RegistrationListener announced;
    private int noteId = 100;

    /** Starts at boot and after an app update, so alerts keep arriving without opening the app. */
    public static final class Starter extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) { start(context); }
    }

    static void start(Context context) {
        Intent intent = new Intent(context, FamilyService.class);
        try { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent); }
        catch (RuntimeException notNow) { /* the next app start tries again */ }
    }

    /** This app's own key to the server; never leaves the phone. */
    static synchronized String ownToken(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("family", MODE_PRIVATE);
        String token = prefs.getString("own_token", "");
        if (token.isEmpty()) { token = FamilyStore.randomToken(new SecureRandom(), 32); prefs.edit().putString("own_token", token).commit(); }
        return token;
    }

    /** Wi-Fi and hotspot addresses the child's phone can reach; mobile data and VPN addresses are left out. */
    static List<String> addresses() {
        List<String> found = new ArrayList<>();
        try {
            for (NetworkInterface net : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!net.isUp() || net.isLoopback() || net.isPointToPoint() || net.getName().matches("(rmnet|ccmni|tun|dummy|v4-).*")) continue;
                for (InetAddress a : Collections.list(net.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress()) found.add(a.getHostAddress());
            }
        } catch (IOException noNetwork) { /* none */ }
        return found;
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager notes = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            notes.createNotificationChannel(new NotificationChannel("link", "Link to your child's phone", NotificationManager.IMPORTANCE_MIN));
            notes.createNotificationChannel(new NotificationChannel("parent", "Child safety alerts", NotificationManager.IMPORTANCE_HIGH));
        }
        Notification note = builder("link").setSmallIcon(android.R.drawable.ic_lock_idle_lock).setContentTitle("ScamGuard is on")
                .setContentText("Ready for alerts from your child's phone.").setOngoing(true).setContentIntent(open()).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_RUNNING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); else startForeground(NOTE_RUNNING, note);

        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "scamguard:family");
        awake.acquire();
        WifiManager manager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (manager != null) { wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "scamguard:family"); wifi.acquire(); }

        background = new HandlerThread("family-storage");
        background.start();
        handler = new Handler(background.getLooper());
        handler.post(this::openLink);
    }

    private void openLink() {
        FamilyStore store = new FamilyStore(new File(getFilesDir(), "family"), ownToken(this));
        store.watcher = this::alert;
        FamilyServer made = new FamilyServer(store, new PlaceStore(new File(getFilesDir(), "family")));
        try { made.start(FamilyServer.PORT); }
        catch (IOException portBusy) { handler.postDelayed(this::openLink, 2_000); return; }
        server = made;
        announce(store.id());
        handler.post(new Runnable() { @Override public void run() { made.save(); handler.postDelayed(this, 2_000); } });
    }

    /** Lets the child's phone find this one by itself, also after its address changed. */
    private void announce(String id) {
        try {
            nsd = (NsdManager) getSystemService(NSD_SERVICE);
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("ScamGuard-" + id);
            info.setServiceType("_scamguard._tcp");
            info.setPort(FamilyServer.PORT);
            announced = new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo i, int error) { announced = null; }
                @Override public void onUnregistrationFailed(NsdServiceInfo i, int error) { }
                @Override public void onServiceRegistered(NsdServiceInfo i) { }
                @Override public void onServiceUnregistered(NsdServiceInfo i) { }
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, announced);
        } catch (RuntimeException unavailable) { announced = null; /* typing the address still works */ }
    }

    private void alert(boolean request, String title, String text) {
        Notification note = builder("parent").setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open()).build();
        getSystemService(NotificationManager.class).notify(request ? 99 : 100 + noteId++ % 5, note);
    }

    private Notification.Builder builder(String channel) { return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, channel) : new Notification.Builder(this); }
    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT); }

    @Override public int onStartCommand(Intent intent, int flags, int id) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        if (announced != null) try { nsd.unregisterService(announced); } catch (RuntimeException ignored) { }
        FamilyServer running = server;
        server = null;
        if (running != null) { running.stop(); running.save(); }
        background.quitSafely();
        if (awake.isHeld()) awake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }
}
