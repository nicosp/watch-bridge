package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.services.FeatureExchange;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Wi-Fi Direct for file transfers (docs/re/WIFI-DIRECT.md), off unless the user turns it on. The link
 * exists only around a transfer: the watch asks for it before sending pictures, the phone before
 * sending photos or music; it is torn down when both are done, and after a quiet minute anyway.
 * Watch Bridge says it can do Wi-Fi Direct only while the setting is on, the phone's Wi-Fi is on,
 * the phone has Wi-Fi Direct and the nearby-devices permission is granted. All state changes run
 * on the main thread, where WifiP2pGroup's callbacks come too.
 */
final class WifiDirect implements FeatureExchange.P2pListener {
    private static final String TAG = "WifiDirect", PREF = "wifi_direct";
    /** As Samsung's phone (WPH:381-386): the whole setup, from request to a working SAP link. */
    static final long SETUP_TIMEOUT_MS = 40_000;
    /** Below this a batch goes over Bluetooth: setting the link up takes longer than it saves. */
    static final long MIN_BATCH_BYTES = 2L * 1024 * 1024;
    private static final long ASK_IP_AFTER_MS = 3_000, IDLE_CHECK_MS = 30_000;

    /** The Bluetooth side: feature-exchange records to the watch, and SAP on a new stream pair. */
    interface Control {
        /** Send one of our 6/x records on /system/bcmservice; false if the watch isn't connected. */
        boolean sendRecord(byte[] record);
        WifiDirectLink.SapOpener sapOpener();
    }

    private final Context ctx;
    private final Control control;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile String watchMac;              // read on the SAP reader thread (available())
    private String watchIp;
    private WifiP2pGroup group;
    private boolean groupFormed, opening;
    private WifiDirectLink link;
    private volatile int phoneUsers;               // read on the SAP reader thread (idle())
    private CompletableFuture<Boolean> ready = new CompletableFuture<>();
    private long setupStartMs;
    private String since() { return " (+" + (System.currentTimeMillis() - setupStartMs) + " ms)"; }

    WifiDirect(Context ctx, Control control) { this.ctx = ctx.getApplicationContext(); this.control = control; }

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    static boolean enabled(Context c) { return p(c).getBoolean("on", false); }
    static void setEnabled(Context c, boolean on) { p(c).edit().putBoolean("on", on).apply(); }
    static String permission() { return Manifest.permission.NEARBY_WIFI_DEVICES; }

    /** Why Wi-Fi Direct can't be used now, or null if it can. */
    String unavailableReason() {
        if (!enabled(ctx)) return "turned off in Settings";
        if (!ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) return "this phone has no Wi-Fi Direct";
        if (ctx.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) return "no permission for nearby Wi-Fi devices";
        WifiManager w = ctx.getSystemService(WifiManager.class);
        if (w == null || !w.isWifiEnabled()) return "the phone's Wi-Fi is off";
        if (watchMac == null) return "the watch hasn't sent its Wi-Fi Direct address";
        return null;
    }
    boolean available() { return unavailableReason() == null; }

    /** The phone's Wi-Fi Direct MAC for the watch: the real one if Android tells us (it gives most
     *  apps an anonymised value), else the placeholder; the watch only needs a fixed value. */
    private volatile String phoneMac = FeatureExchange.P2P_MAC_PLACEHOLDER;
    String phoneMac() { return phoneMac; }
    @SuppressLint("MissingPermission")
    private void learnPhoneMac() {
        if (ctx.checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) return;
        WifiP2pManager m = ctx.getSystemService(WifiP2pManager.class);
        if (m == null) return;
        WifiP2pManager.Channel ch = m.initialize(ctx, Looper.getMainLooper(), null);
        try {
            m.requestDeviceInfo(ch, d -> {
                if (d != null && d.deviceAddress != null && d.deviceAddress.length() == 17 && !d.deviceAddress.equals(FeatureExchange.P2P_MAC_PLACEHOLDER)) phoneMac = d.deviceAddress;
                Log.i(TAG, "the phone's Wi-Fi Direct address: " + (phoneMac.equals(FeatureExchange.P2P_MAC_PLACEHOLDER) ? "not given to apps, placeholder used" : phoneMac));
                ch.close();
            });
        } catch (SecurityException e) { ch.close(); }
    }
    /** For the status in reports: off, or on and usable now, or why not; the link if up. */
    String describe() {
        if (!enabled(ctx)) return "off";
        String why = unavailableReason();
        return "on, " + (why == null ? "usable" : "not usable: " + why) + (link != null ? "; link up" : group != null ? "; setting up" : "");
    }
    /** Nothing on the phone uses the link: the watch may end it. */
    boolean idle() { return phoneUsers == 0; }

    // ---- the phone's side: around a batch of photos or music

    /** Bring the link up for a batch (blocks up to the setup timeout; not on the main thread). False: send over Bluetooth. */
    boolean acquire() {
        if (watchMac == null && enabled(ctx) && control.sendRecord(FeatureExchange.p2pRequest(FeatureExchange.P2P_MAC)))
            for (int i = 0; i < 30 && watchMac == null; i++) {                 // the answer (6/2/2) comes within a second or so
                try { Thread.sleep(100); } catch (InterruptedException e) { return false; }
            }
        String why = unavailableReason();
        if (why != null) { Log.i(TAG, "not used: " + why); return false; }
        CompletableFuture<Boolean> r = callOnMain(() -> {
            phoneUsers++;
            if (link == null && group == null && !(control.sendRecord(FeatureExchange.p2pMac(phoneMac()))      // first: see FeatureExchange.p2pMac
                    && control.sendRecord(FeatureExchange.p2pRequest(FeatureExchange.P2P_CONNECT)))) return null;
            begin();
            return ready;
        });
        boolean up;
        try { up = r != null && r.get(SETUP_TIMEOUT_MS + 5_000, TimeUnit.MILLISECONDS); } catch (Exception e) { up = false; }
        if (!up) release();
        return up;
    }

    /** The batch is done. When nothing else uses the link, end it. */
    void release() {
        main.post(() -> {
            if (phoneUsers > 0) phoneUsers--;
            if (phoneUsers == 0) end("the phone is done", true);
        });
    }

    // ---- the watch's records (FeatureExchange.dispatchP2p, on the SAP reader thread)

    @Override public void watchMac(String mac) { main.post(() -> { if (!mac.equals(watchMac)) { Log.i(TAG, "the watch's Wi-Fi Direct address: " + mac); learnPhoneMac(); } watchMac = mac; }); }
    @Override public void watchWantsLink() { main.post(this::begin); }
    @Override public void watchIp(String ip) { main.post(() -> { Log.i(TAG, "the watch's IP: " + ip + since()); watchIp = ip; openLink(); }); }
    @Override public void connectAnswered(boolean accepted) { if (!accepted) main.post(() -> end("the watch can't use Wi-Fi Direct now", false)); }
    @Override public void watchEndsLink() { main.post(() -> end("the watch is done", false)); }

    /** The Bluetooth link to the watch is gone: so is everything here. */
    void watchDisconnected() { main.post(() -> { end("the watch disconnected", false); watchMac = null; }); }

    // ---- the link

    private void begin() {
        if (group != null || link != null) return;
        if (ready.isDone()) ready = new CompletableFuture<>();
        setupStartMs = System.currentTimeMillis();
        Log.i(TAG, "setting up with the watch at " + watchMac + " (phone users " + phoneUsers + ")");
        groupFormed = false; watchIp = null;
        group = new WifiP2pGroup(ctx, watchMac, new WifiP2pGroup.Listener() {
            @Override public void formed() { groupFormed = true; Log.i(TAG, "group formed" + since()); openLink(); main.postDelayed(askIp, ASK_IP_AFTER_MS); }
            @Override public void failed(String why) { end(why, true); }
            @Override public void lost() { end("the Wi-Fi Direct group ended", false); }
        });
        group.start();
        main.postDelayed(setupTimeout, SETUP_TIMEOUT_MS);
    }

    /** The watch tells its IP unasked once the group is up (6/20/4); ask (6/3/1) if it hasn't. */
    private final Runnable askIp = this::askIpIfUnknown;
    private void askIpIfUnknown() { if (groupFormed && watchIp == null) control.sendRecord(FeatureExchange.p2pRequest(FeatureExchange.P2P_IP)); }
    private final Runnable setupTimeout = () -> { if (link == null) end("no link within " + SETUP_TIMEOUT_MS / 1000 + " s", true); };

    private void openLink() {
        if (!groupFormed || watchIp == null || link != null || opening) return;
        opening = true;
        String ip = watchIp;
        WifiP2pGroup g = group;
        new Thread(() -> {
            try {
                WifiDirectLink l = WifiDirectLink.open(ip, control.sapOpener(), () -> main.post(() -> end("the link dropped", false)));
                main.post(() -> {
                    opening = false;
                    if (group != g) { l.close(); return; }                          // ended meanwhile
                    link = l;
                    main.removeCallbacks(setupTimeout);
                    SaftHub.linkUp(l);
                    Log.i(TAG, "up: files go over Wi-Fi Direct" + since());
                    ready.complete(true);
                    main.postDelayed(idleCheck, IDLE_CHECK_MS);
                });
            } catch (Exception e) {
                main.post(() -> { opening = false; end("could not reach the watch: " + e.getMessage(), true); });
            }
        }, "wifi-direct-link").start();
    }

    /** A safety net: a link nobody has used for a while goes, whoever forgot to end it. */
    private final Runnable idleCheck = new Runnable() { @Override public void run() {
        if (link == null) return;
        if (phoneUsers == 0 && !Transfers.active() && !WatchLogs.holdsWifi()) { end("unused", true); return; }
        main.postDelayed(this, IDLE_CHECK_MS);
    } };

    /** Tear everything down; tell the watch (6/18/1) when it may still be waiting on us. */
    private void end(String why, boolean tellWatch) {
        if (group == null && link == null) return;
        Log.i(TAG, "ending: " + why + (setupStartMs > 0 ? since() : ""));
        main.removeCallbacks(setupTimeout); main.removeCallbacks(askIp); main.removeCallbacks(idleCheck);
        if (tellWatch) control.sendRecord(FeatureExchange.p2pRequest(FeatureExchange.P2P_DISCONNECT));
        if (link != null) { SaftHub.linkDown(link.sap()); link.close(); link = null; WatchLogs.wifiLinkEnded(); }
        if (group != null) { group.close(); group = null; }
        groupFormed = false; watchIp = null; phoneUsers = 0;
        ready.complete(false);
    }

    private interface MainCall<T> { T call(); }
    /** Run on the main thread and hand back what it returns (null on failure). */
    private <T> T callOnMain(MainCall<T> c) {
        CompletableFuture<T> f = new CompletableFuture<>();
        main.post(() -> { try { f.complete(c.call()); } catch (Exception e) { f.complete(null); } });
        try { return f.get(5, TimeUnit.SECONDS); } catch (Exception e) { return null; }
    }
}
