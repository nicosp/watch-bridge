package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.nicosp.watchbridge.transport.PeerHandshake;
import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapListener;
import io.github.nicosp.watchbridge.transport.SapService;
import android.bluetooth.BluetoothSocket;
import io.github.nicosp.watchbridge.app.secure.RemoteWsmCrypto;
import io.github.nicosp.watchbridge.services.SaCallCodec;
import io.github.nicosp.watchbridge.services.FmpCodec;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import io.github.nicosp.watchbridge.services.WeatherCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * Foreground service that owns the watch connection and SILENTLY keeps a
 * remembered watch connected — no tapping after the first pair:
 *   - started on boot (BootReceiver) and on app launch;
 *   - keeps a per-watch reconnect loop with backoff;
 *   - a runtime ACL receiver kicks reconnect when the watch comes in range and
 *     drops the session when it disconnects;
 *   - fast RE-AUTH from the stored session key (no re-pair) on each reconnect.
 */
public class WatchService extends Service {
    private static final String TAG = "WatchSvc";
    private static final String FGS_CHANNEL = "watchbridge.fgs";
    private static final String REMEMBERED_PREF = "remembered_watches";
    private static final long BACKOFF_MIN_MS = 3_000, BACKOFF_MAX_MS = 60_000, POLL_MS = 15_000;
    private static final long UNSUPPORTED_RETRY_MS = 30 * 60_000;   // a permanent rejection: try again rarely

    private static WatchService sInstance;
    private final Set<String> workers = ConcurrentHashMap.newKeySet();   // addrs with a running loop
    private volatile String connectedAddr;
    private volatile boolean running = true;

    private SapConnection conn;
    private ServiceChannel notificationCh, callCh, fmpCh, alarmCh, musicCh, weatherCh, calendarCh, healthCh, lbsCh, messagesCh;
    private volatile io.github.nicosp.watchbridge.services.HostManagerSession hmSession;
    private volatile io.github.nicosp.watchbridge.services.HmFraming.Reader hmReader;
    static io.github.nicosp.watchbridge.services.HostManagerSession hostManagerSession() { return sInstance != null ? sInstance.hmSession : null; }
    static io.github.nicosp.watchbridge.services.HmFraming.Reader hostManagerReader() { return sInstance != null ? sInstance.hmReader : null; }
    private BroadcastReceiver aclReceiver;
    private final SapListener listener = new SapListener();

    @Override public void onCreate() {
        super.onCreate();
        sInstance = this;
        MediaSaver.register(this);                                     // where files from the watch go
        CallLogBridge.registerSink(this);
        if (!startForegroundNotice()) { refused = true; return; }  // stopping: see startForegroundNotice
        registerAclReceiver();
        listener.start(this::onIncomingSocket);   // watch may connect in
    }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (refused) { stopSelf(); return START_NOT_STICKY; }
        // explicit pick from MainActivity -> remember it so future connects are silent
        String picked = intent != null ? intent.getStringExtra("watch_addr") : null;
        if (picked != null) rememberWatch(picked);
        // (re)start a connect loop for every remembered watch
        for (String addr : rememberedWatches()) startWorker(addr);
        return START_STICKY;   // revived by the OS if killed; BootReceiver also restarts it
    }

    // ---- silent reconnect loop (one per remembered watch) ----
    private void startWorker(String addr) {
        if (!workers.add(addr)) return;   // already running
        new Thread(() -> {
            long backoff = BACKOFF_MIN_MS;
            while (running) {
                if (!addr.equals(connectedAddr)) {
                    try {
                        doConnect(addr);
                        connectedAddr = addr;
                        backoff = BACKOFF_MIN_MS;
                        Log.i(TAG, "silent-connected " + addr);
                    } catch (PeerHandshake.Rejected r) {
                        Log.w(TAG, "watch " + addr + " handshake rejected (" + (r.permanent ? "permanent" : "transient") + "): " + r.getMessage());
                        if (r.permanent) { notifyUnsupported(addr, r.getMessage()); sleep(UNSUPPORTED_RETRY_MS); }
                        else { sleep(backoff); backoff = Math.min(backoff * 2, BACKOFF_MAX_MS); }
                        continue;
                    } catch (Exception e) {
                        Log.w(TAG, "connect " + addr + " failed, retry in " + backoff + "ms: " + e);
                        sleep(backoff);
                        backoff = Math.min(backoff * 2, BACKOFF_MAX_MS);
                        continue;
                    }
                }
                sleep(POLL_MS);   // stay connected; ACL receiver flips connectedAddr on drop
            }
            workers.remove(addr);
        }, "watch-" + addr).start();
    }

    /** Phone-initiated connect (nudge UUID). */
    private void doConnect(String watchAddr) throws Exception {
        BluetoothDevice dev = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(watchAddr);
        SapConnection c = newConnection(watchAddr);
        c.connect(dev);
        try { runSession(c, watchAddr); }
        catch (Exception e) { try { c.close(); } catch (Exception ignored) {} throw e; }
    }

    /** Watch-initiated connect (it opened our SAP_DATA_UUID listener). */
    private void onIncomingSocket(BluetoothSocket s) {
        String addr = s.getRemoteDevice().getAddress();
        if (!rememberedWatches().contains(addr)) {
            Log.w(TAG, "ignoring SAP connection from unknown device " + addr);
            try { s.close(); } catch (Exception ignored) {}
            return;
        }
        new Thread(() -> {
            try {
                SapConnection c = newConnection(addr);
                c.attach(s, false);
                try { runSession(c, addr); }
                catch (Exception e) { try { c.close(); } catch (Exception ignored) {} throw e; }
                connectedAddr = addr;
                Log.i(TAG, "watch connected in " + addr);
            } catch (PeerHandshake.Rejected r) {
                Log.w(TAG, "incoming watch " + addr + " rejected: " + r.getMessage());
                if (r.permanent) notifyUnsupported(addr, r.getMessage());
                try { s.close(); } catch (Exception ignored) {}
            } catch (Exception e) { Log.w(TAG, "incoming session failed: " + e); }
        }, "incoming-" + addr).start();
    }

    private SapConnection newConnection(String watchAddr) {
        String phoneAddr = BluetoothAdapter.getDefaultAdapter().getAddress();
        SapConnection c = new SapConnection(watchAddr, phoneAddr, SapService.defaults());
        if (Compat.frameCapture(this)) c.setFrameTap(FrameRecorder.start(this));   // before the first byte (handshake + auth)
        c.setGated(CaptureConfig.FORCE_AUTH_MODE, CaptureConfig.PEER_VERSION_OFFSET, CaptureConfig.PEER_AUTHMODE_OFFSET);
        c.setLengthSizeOverride(CaptureConfig.LENGTH_SIZE_OVERRIDE);
        c.setListener(new SapConnection.Listener() {
            @Override public void onServiceConnected(SapService svc, SapConnection.Session s) {
                Log.i(TAG, "watch connected service " + svc.profile + " (session " + s.sessionId + ", ch " + s.channelId + ")");
                if (!Features.enabled(WatchService.this, svc.profile)) return;
                router.execute(() -> {                                     // host manager: the phone speaks first
                    try { routerFor(c).onServiceConnected(svc.profile); } catch (Exception e) { Log.w(TAG, "connected " + svc.profile + ": " + e); }
                });
            }
            @Override public void onData(SapService svc, SapConnection.Session s, byte[] payload) {
                if (svc.profile.equals("/system/filetransfer")) { SaftHub.onData(svc, payload); return; }   // SAFT engines, not the router
                if (!Features.enabled(WatchService.this, svc.profile)) { Log.d(TAG, "feature off, dropped " + svc.profile); return; }
                // off the reader thread; one at a time, in order
                router.execute(() -> {
                    try { routerFor(c).route(svc.profile, payload); }
                    // StackOverflowError: Android's org.json parses recursively, so a deeply nested
                    // message from the watch would otherwise kill this executor (and all routing).
                    catch (Exception | StackOverflowError e) { Log.w(TAG, "routing " + svc.profile + ": " + e); }
                });
            }
            @Override public void onDisconnected(Exception cause) { WatchService.this.onDisconnected(watchAddr); }
            @Override public void onServiceDisconnected(SapService svc, SapConnection.Session s) {
                Log.i(TAG, "watch closed " + svc.profile);
                if (svc.profile.equals("/system/filetransfer")) SaftHub.onServiceClosed(svc);
            }
        });
        return c;
    }

    /** RAW phase (peer description + auth), then framed phase. */
    private void runSession(SapConnection c, String watchAddr) throws Exception {
        String phoneAddr = BluetoothAdapter.getDefaultAdapter().getAddress();
        c.exchangePeerDescription();
        if (c.needsAuth()) {
            if (!WsmLibrary.available(this)) {                             // blob-free build, library not added yet
                libraryMissing = true;
                try { c.close(); } catch (Exception ignored) {}
                throw new java.io.IOException("the watch needs Samsung's security library, which hasn't been added");
            }
            libraryMissing = false;
            int v = c.authProtocolVersion();
            byte[] stored = loadSessionKey(watchAddr);
            String remoteId = Compat.wsmUseMac(this) ? watchAddr : c.wsmRemoteIdentity();   // watch peer id (v>=770), as Samsung; option: BT address
            Log.i(TAG, "WSM identities: remote=" + remoteId + " local=" + phoneAddr);
            // Samsung's library runs in an isolated process for this connection (secure/WsmService);
            // c.close() at disconnect releases it, which unloads the library.
            RemoteWsmCrypto crypto = new RemoteWsmCrypto(this, WsmLibrary.engineFile(this), remoteId, phoneAddr, stored, v);
            try {
                if (stored != null) c.reauthenticate(crypto); else c.authenticate(crypto);
            } catch (Exception e) { crypto.close(); throw e; }
            if (stored == null) {
                byte[] key = c.exportSessionKey();
                if (key != null) saveSessionKey(watchAddr, key);
            }
        }
        boolean setup = watchAddr.equalsIgnoreCase(newWatchAddress(this));            // only the watch the user chose to set up
        hmSession = new io.github.nicosp.watchbridge.services.HostManagerSession(watchAddr, new AndroidHost(this, phoneAddr), setup, Compat.oobeAllowUnknownLock(this));
        if (setup) { Log.i(TAG, "connecting " + watchAddr + " in NEW-WATCH SETUP mode"); scheduleOobeIconTimeout(); }
        hmReader = new io.github.nicosp.watchbridge.services.HmFraming.Reader();
        c.start();
        conn = c;
        NotificationForwarder.onConnected();                           // nothing is sent before the watch's INIT
        SaftHub.onConnected(c);
        notificationCh = new ServiceChannel(c, service(CaptureConfig.NOTIFICATION_PROFILE_ID), CaptureConfig.NOTIFICATION_CHANNEL_ID);
        callCh         = new ServiceChannel(c, service(CaptureConfig.CALL_PROFILE_ID), SaCallCodec.CHANNEL_ID);
        fmpCh          = new ServiceChannel(c, service(CaptureConfig.FINDPHONE_PROFILE_ID), FmpCodec.CHANNEL_ID);
        alarmCh        = new ServiceChannel(c, service("/system/alarm"), AlarmCodec.CHANNEL_ID);
        musicCh        = new ServiceChannel(c, service("/system/music"), 100);
        weatherCh      = new ServiceChannel(c, service("/system/weather2"), WeatherCodec.CHANNEL_ID);
        calendarCh     = new ServiceChannel(c, service("/system/calendar"), 101);
        lbsCh          = new ServiceChannel(c, service("/system/lbs-server"), 169);
        messagesCh     = new ServiceChannel(c, service("/app/minimessage"), 674);
        final SapService wpSvc = service("/system/webproxy");
        if (webProxy != null) webProxy.closeAll();
        webProxy = new io.github.nicosp.watchbridge.services.WebProxy(
            frame -> c.send(wpSvc, 502, frame),                        // direct + blocking = back-pressure
            localNetworkGuard(io.github.nicosp.watchbridge.services.WebProxy.publicOnly()), m -> Log.i("WebProxy", m));
        startWeatherPush();
        healthCh       = new ServiceChannel(c, service("/system/watch_pedometer"), 999);
        if (Features.available(this, Features.HEALTH)) startHealthPoll();   // no Health Connect: no health sync at all
    }

    private final java.util.concurrent.ExecutorService router = java.util.concurrent.Executors.newSingleThreadExecutor();
    private WatchRouter routerFor(SapConnection c) {
        return new WatchRouter(new WatchActions(this), new WatchRouter.Replier() {
            @Override public void reply(String profile, byte[] reply) throws Exception { SapService d = c.service(profile); reply(profile, reply, d != null && d.secure); }
            @Override public void reply(String profile, byte[] reply, boolean secure) throws Exception {
                SapService svc = c.service(profile);
                if (svc == null) throw new IllegalStateException("no service " + profile);
                c.send(svc, svc.channelId, reply, secure);             // reply on the service it came in on
            }
        });
    }

    /** Hourly weather push while connected; opens the service itself if needed (as the stock phone after each refresh). */
    private java.util.concurrent.ScheduledFuture<?> weatherPush;
    private final java.util.concurrent.ScheduledExecutorService weatherTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private void startWeatherPush() {
        if (weatherPush != null) weatherPush.cancel(false);
        weatherPush = weatherTimer.scheduleWithFixedDelay(() -> {
            ServiceChannel ch = weatherCh;
            if (ch == null || connectedAddr == null) return;
            byte[] d = WeatherSource.data(this, true);
            if (d != null) ch.send(d);                                  // opens /system/weather2 if the watch hasn't
        }, 60, 60, java.util.concurrent.TimeUnit.MINUTES);
    }

    /** Every 30 min while connected: today's summary (fallback) and, as Samsung Health, a history sync. */
    private java.util.concurrent.ScheduledFuture<?> healthPoll;
    private void startHealthPoll() {
        if (healthPoll != null) healthPoll.cancel(false);
        healthPoll = weatherTimer.scheduleWithFixedDelay(() -> {
            ServiceChannel ch = healthCh;
            if (ch == null || connectedAddr == null) return;
            ch.send(io.github.nicosp.watchbridge.services.HealthWireCodec.tileRequest().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            io.github.nicosp.watchbridge.services.ShealthSync sh = HealthBridge.SYNC;
            if (Features.healthFull(this) && sh.capabilityReceived)   // ask for history, as Samsung Health's periodic job
                ch.send(sh.request(sh.requestDataBody(android.os.Build.MODEL)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }, 1, 30, java.util.concurrent.TimeUnit.MINUTES);
    }

    private static SapService service(String profile) {
        for (SapService s : SapService.defaults()) if (s.profile.equals(profile)) return s;
        throw new IllegalArgumentException("unknown profile " + profile);
    }

    private void onDisconnected(String addr) {
        LocationBridge.stopAll(this);                                  // as Samsung: link lost -> stop tracking
        NotificationForwarder.onDisconnected();
        SaftHub.linkLost();
        CameraBridge.linkLost();                                       // as Samsung: SAP lost -> close the camera
        ContactsBridge.disconnected();
        CallLogBridge.disconnected();
        if (webProxy != null) { webProxy.closeAll(); webProxy = null; }   // as Samsung: close every socket
        if (addr.equals(connectedAddr)) {
            Log.i(TAG, "watch disconnected " + addr + " — will reconnect");
            connectedAddr = null;
            try { if (conn != null) conn.close(); } catch (Exception ignored) {}
        }
    }


    // ---- ACL connect/disconnect -> kick/drop the loop ----
    private void registerAclReceiver() {
        aclReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !rememberedWatches().contains(d.getAddress())) return;
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction())) startWorker(d.getAddress());
                else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(i.getAction())) onDisconnected(d.getAddress());
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        registerReceiver(aclReceiver, f);
        // Phone time zone / time / locale changed while connected: tell the watch, as Samsung's HostManager does.
        settingsReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                io.github.nicosp.watchbridge.services.HostManagerSession hm = hmSession; SapConnection sc = conn;
                if (hm == null || sc == null || i.getAction() == null) return;
                java.util.List<io.github.nicosp.watchbridge.services.HostManagerSession.Out> outs;
                switch (i.getAction()) {
                    case Intent.ACTION_TIMEZONE_CHANGED: outs = hm.phoneTimeZoneChanged(); break;
                    case Intent.ACTION_TIME_CHANGED: case Intent.ACTION_DATE_CHANGED: outs = hm.phoneDateTimeChanged(); break;
                    case Intent.ACTION_LOCALE_CHANGED: outs = hm.phoneLocaleChanged(); break;
                    default: return;
                }
                if (!outs.isEmpty()) router.execute(() -> { try { routerFor(sc).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "settings push: " + e); } });
            }
        };
        IntentFilter sf = new IntentFilter();
        sf.addAction(Intent.ACTION_TIMEZONE_CHANGED); sf.addAction(Intent.ACTION_TIME_CHANGED);
        sf.addAction(Intent.ACTION_DATE_CHANGED); sf.addAction(Intent.ACTION_LOCALE_CHANGED);
        registerReceiver(settingsReceiver, sf);
    }
    private BroadcastReceiver settingsReceiver;

    private boolean refused;                                           // Android refused the foreground start
    /** Shows the ongoing notice; false (and stops the service) when Android refuses it. */
    private boolean startForegroundNotice() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(FGS_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(FGS_CHANNEL, "Watch connection", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, FGS_CHANNEL)
            .setContentTitle("Watch Bridge")
            .setContentText(locationFgs ? "Sharing phone location with your watch" : "Keeping your watch connected")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .build();
        int type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (locationFgs && checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            type |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        try { startForeground(1, n, type); return true; }
        catch (Exception e) { Log.w(TAG, "foreground type " + type + ": " + e.getMessage()); }
        try { startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); return true; }
        catch (Exception e) {
            // Android refuses a "connected device" service without Bluetooth permission or a companion
            // association (e.g. before setup, or after the user revoked them): stop instead of crashing.
            Log.w(TAG, "can't run as a foreground service (" + e.getMessage() + "); stopping until the app is set up");
            stopSelf();
            return false;
        }
    }

    /** Tell the user, once per reason, that this watch can't be served (instead of silent retries). */
    private final java.util.Set<String> notifiedUnsupported = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private void notifyUnsupported(String addr, String reason) {
        if (!notifiedUnsupported.add(addr + "|" + reason)) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(ALERT_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(ALERT_CHANNEL, "Watch compatibility", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(this, ALERT_CHANNEL)
            .setContentTitle("Watch not supported")
            .setContentText(reason)
            .setStyle(new Notification.BigTextStyle().bigText("Watch " + addr + ": " + reason
                    + "\nWatch Bridge will try again occasionally."))
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .build();
        nm.notify(("unsupported:" + addr).hashCode(), n);
    }
    private static final String ALERT_CHANNEL = "watch_compat";

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    // ---- remembered watches ----
    private void rememberWatch(String addr) {
        Set<String> s = new HashSet<>(rememberedWatches()); s.add(addr);
        getSharedPreferences(REMEMBERED_PREF, MODE_PRIVATE).edit().putStringSet("addrs", s).apply();
    }
    private Set<String> rememberedWatches() { return rememberedWatches(this); }
    private static Set<String> rememberedWatches(android.content.Context ctx) {
        return ctx.getSharedPreferences(REMEMBERED_PREF, MODE_PRIVATE).getStringSet("addrs", new HashSet<>());
    }
    /** Whether a watch has been set up, so there is something to reconnect to (BootReceiver). */
    static boolean hasRememberedWatch(android.content.Context ctx) {
        try { return !rememberedWatches(ctx).isEmpty(); }
        catch (IllegalStateException locked) { return false; }               // storage still locked after boot
    }

    // ---- stored session keys (fast re-auth), encrypted at rest via KeyVault ----
    // The ESAP key re-establishes the secure session, so it is wrapped with a
    // hardware-backed AndroidKeyStore key (AES-256-GCM) before touching disk.
    private static final String KEYS_PREF = "wsm_session_keys";
    private void saveSessionKey(String addr, byte[] key) {
        try {
            byte[] enc = KeyVault.encrypt(key);
            getSharedPreferences(KEYS_PREF, MODE_PRIVATE).edit()
                .putString(addr, android.util.Base64.encodeToString(enc, android.util.Base64.NO_WRAP)).apply();
        } catch (Exception e) { Log.e(TAG, "saveSessionKey (not stored)", e); }
    }
    private byte[] loadSessionKey(String addr) {
        String s = getSharedPreferences(KEYS_PREF, MODE_PRIVATE).getString(addr, null);
        if (s == null) return null;
        try {
            return KeyVault.decrypt(android.util.Base64.decode(s, android.util.Base64.NO_WRAP));
        } catch (Exception e) {
            Log.w(TAG, "stored key unreadable (will re-pair): " + e);
            getSharedPreferences(KEYS_PREF, MODE_PRIVATE).edit().remove(addr).apply();
            return null;
        }
    }
    public void forgetWatch(String addr) {
        Set<String> s = new HashSet<>(rememberedWatches()); s.remove(addr);
        getSharedPreferences(REMEMBERED_PREF, MODE_PRIVATE).edit().putStringSet("addrs", s).apply();
        getSharedPreferences(KEYS_PREF, MODE_PRIVATE).edit().remove(addr).apply();
    }


    public static ServiceChannel notificationChannel() { return sInstance != null ? sInstance.notificationCh : null; }
    public static ServiceChannel callChannel()         { return sInstance != null ? sInstance.callCh : null; }
    public static ServiceChannel fmpChannel()          { return sInstance != null ? sInstance.fmpCh : null; }
    public static ServiceChannel alarmChannel()        { return sInstance != null ? sInstance.alarmCh : null; }
    public static ServiceChannel musicChannel()        { return sInstance != null ? sInstance.musicCh : null; }
    public static ServiceChannel calendarChannel()     { return sInstance != null ? sInstance.calendarCh : null; }
    private volatile io.github.nicosp.watchbridge.services.WebProxy webProxy;
    /** Also refuse anything on the phone's own networks: on-link routes (e.g. IPv6 home LAN) and the phone's addresses. */
    private io.github.nicosp.watchbridge.services.WebProxy.Policy localNetworkGuard(io.github.nicosp.watchbridge.services.WebProxy.Policy base) {
        android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
        return (a, port) -> {
            if (!base.allowed(a, port)) return false;
            try {
                for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.LinkProperties lp = cm.getLinkProperties(n); if (lp == null) continue;
                    for (android.net.RouteInfo r : lp.getRoutes()) if (!r.hasGateway() && r.matches(a)) return false;
                    for (android.net.LinkAddress la : lp.getLinkAddresses()) if (la.getAddress().equals(a)) return false;
                }
            } catch (Exception e) { return false; }                               // unsure: refuse
            return true;
        };
    }
    private static final java.util.concurrent.ExecutorService WEBPROXY_RX = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "webproxy-rx"); t.setDaemon(true); return t; });
    static void webProxy(byte[] frame) {
        WatchService w = sInstance; io.github.nicosp.watchbridge.services.WebProxy p = w == null ? null : w.webProxy;
        if (p != null) WEBPROXY_RX.execute(() -> p.onMessage(frame));
    }
    /** A channel on any registered service (main channel), e.g. gallery transfer / music transfer. */
    static ServiceChannel channelFor(String profile) {
        WatchService w = sInstance; if (w == null || w.conn == null) return null;
        SapService svc = w.conn.service(profile); return svc == null ? null : new ServiceChannel(w.conn, svc, svc.channelId);
    }
    // ---------------------------------------------------------------- new-watch setup (OOBE.md)
    private static final String NEW_WATCH_PREF = "new_watch";
    /** The one watch address the user chose "Set up a new watch" for (null = none). */
    static String newWatchAddress(android.content.Context c) { return c.getSharedPreferences(NEW_WATCH_PREF, MODE_PRIVATE).getString("addr", null); }
    static void setNewWatch(android.content.Context c, String addr) {
        android.content.SharedPreferences.Editor e = c.getSharedPreferences(NEW_WATCH_PREF, MODE_PRIVATE).edit();
        if (addr == null) e.remove("addr"); else e.putString("addr", addr.toUpperCase(java.util.Locale.ROOT)); e.apply();
    }
    /** Host-manager messages from outside the router (they still pass its never-send guard). */
    static boolean sendHostManager(java.util.List<io.github.nicosp.watchbridge.services.HostManagerSession.Out> outs) {
        WatchService w = sInstance; if (w == null || w.conn == null || w.hmSession == null) return false;
        SapConnection c = w.conn;
        w.router.execute(() -> { try { w.routerFor(c).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "host manager send: " + e); } });
        return true;
    }
    /** The watch is ready: the user confirmed on the phone -> the two messages that end its setup. */
    static boolean finishNewWatchSetup() {
        WatchService w = sInstance; if (w == null || w.conn == null || w.hmSession == null) return false;
        java.util.List<io.github.nicosp.watchbridge.services.HostManagerSession.Out> outs = w.hmSession.oobeFinish();
        if (outs.isEmpty()) return false;
        SapConnection c = w.conn;
        w.router.execute(() -> { try { w.routerFor(c).hostManagerSend(outs); Log.i(TAG, "new-watch setup: end-of-setup messages sent"); } catch (Exception e) { Log.w(TAG, "finish setup: " + e); } });
        return true;
    }
    /** OOBE.md §2.2: if the watch's icons never come, move on after 120 s. */
    void scheduleOobeIconTimeout() {
        SapConnection c = conn;
        new Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            io.github.nicosp.watchbridge.services.HostManagerSession hm = hmSession;
            if (hm == null || c != conn) return;
            java.util.List<io.github.nicosp.watchbridge.services.HostManagerSession.Out> outs = hm.oobeIconTimeout();
            if (!outs.isEmpty()) router.execute(() -> { try { routerFor(c).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "icon timeout: " + e); } });
        }, 120_000);
    }
    static void onSetupState(io.github.nicosp.watchbridge.services.HostManagerSession.State st) {
        WatchService w = sInstance; if (w == null) return;
        if (st == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_DONE) setNewWatch(w, null);   // done: normal mode from now on
    }

    static String connectedAddress() { WatchService w = sInstance; return w == null ? null : w.connectedAddr; }

    /** "Transfer now": ask the watch to send its voice memos. */
    static void voiceMemosNow() {
        ServiceChannel ch = channelFor(io.github.nicosp.watchbridge.services.WatchRouter.P_VOICEMEMO);
        if (ch != null) ch.send(io.github.nicosp.watchbridge.services.VoiceMemoCodec.transferNow());
    }
    public static ServiceChannel messagesChannel()     { return sInstance != null ? sInstance.messagesCh : null; }
    public static ServiceChannel lbsChannel()          { return sInstance != null ? sInstance.lbsCh : null; }

    /** Add/remove the location FGS type while the watch tracks (Android requires it for background fixes). */
    static void locationInUse(boolean on) {
        WatchService w = sInstance; if (w == null) return;
        w.locationFgs = on;
        new Handler(android.os.Looper.getMainLooper()).post(w::startForegroundNotice);
    }
    private volatile boolean locationFgs;
    static android.content.Context appContext()        { return sInstance != null ? sInstance.getApplicationContext() : null; }

    /** Human-readable connection state for the status screen and diagnostics. */
    static boolean isRunning() { return sInstance != null; }
    private volatile boolean libraryMissing;
    /** A watch asked to authenticate and Samsung's library isn't there (see WsmLibrary). */
    static boolean needsLibrary() { WatchService w = sInstance; return w != null && w.libraryMissing; }
    static String statusText() {
        WatchService w = sInstance;
        if (w == null) return "Service not running";
        StringBuilder b = new StringBuilder();
        b.append("Watch: ").append(w.connectedAddr != null ? "connected " + w.connectedAddr : "not connected").append('\n');
        Context ctx = w.getApplicationContext();
        b.append("Samsung library: ").append(WsmLibrary.bundled(ctx) ? "bundled" : WsmLibrary.added(ctx) ? "added by the user" : "missing")
         .append(w.libraryMissing ? " (a watch asked for it)" : "").append('\n');
        SapConnection c = w.conn;
        if (c != null) b.append("Link: flavour ").append(c.peerFlavour()).append(", protocol ").append(c.negotiatedVersion())
                        .append(", compression ").append(c.compressionEnabled() ? "on" : "off").append('\n');
        io.github.nicosp.watchbridge.services.HostManagerSession hm = w.hmSession;
        if (hm != null) {
            b.append("Setup handshake: ").append(hm.state).append(hm.watchModel != null ? " (" + hm.watchModel + (hm.watchSw != null ? " " + hm.watchSw : "") + ")" : "").append('\n');
            if (hm.stopReason != null) b.append("STOPPED: ").append(hm.stopReason).append('\n');
            if (hm.setupMode) b.append("New-watch setup: ").append(hm.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_WAIT_USER ? "ready - tap Finish setting up"
                : hm.state == io.github.nicosp.watchbridge.services.HostManagerSession.State.OOBE_DONE ? "finished" : hm.oobe ? "exchanging data with the watch..." : "waiting for the watch").append('\n');
        }
        io.github.nicosp.watchbridge.services.ShealthSync sh = HealthBridge.SYNC;
        b.append("Health: ").append(sh.capabilityReceived ? "watch capability received, last watch sync " + sh.watchLastSyncTime : "no capability from the watch yet").append('\n');
        b.append("Remembered watches: ").append(w.rememberedWatches()).append('\n');
        return b.toString();
    }

    @Override public void onDestroy() {
        running = false;
        listener.stop();
        router.shutdownNow();
        weatherTimer.shutdownNow();
        try { if (aclReceiver != null) unregisterReceiver(aclReceiver); } catch (Exception ignored) {}
        try { if (settingsReceiver != null) unregisterReceiver(settingsReceiver); } catch (Exception ignored) {}
        try { if (conn != null) conn.close(); } catch (Exception ignored) {}
        sInstance = null;
        super.onDestroy();
    }
}
