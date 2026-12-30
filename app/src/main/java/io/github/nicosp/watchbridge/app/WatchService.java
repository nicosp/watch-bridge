package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.LocationManager;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.ContactsCodec;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.FeatureExchange;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.nicosp.watchbridge.services.HmFraming;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.services.VoiceMemoCodec;
import io.github.nicosp.watchbridge.services.WebProxy;
import io.github.nicosp.watchbridge.transport.PeerHandshake;
import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapListener;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapService;
import android.bluetooth.BluetoothSocket;
import android.widget.Toast;
import io.github.nicosp.watchbridge.services.SaCallCodec;
import io.github.nicosp.watchbridge.services.FmpCodec;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import io.github.nicosp.watchbridge.services.WeatherCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;
import io.github.nicosp.watchbridge.transport.secure.JavaWsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

/**
 * Foreground service that owns the watch connection and SILENTLY keeps a
 * remembered watch connected — no tapping after the first pair:
 *   - started on boot (BootReceiver) and on app launch;
 *   - keeps a per-watch reconnect loop driven by signals: a drop, the
 *     watch's Bluetooth link coming up (ACL) and the companion-device presence reporting it in
 *     range each start a short burst (an attempt, then retries after 3, 6, 12, 24 and 48 s);
 *     the service starting (app opened, boot, presence) and the screen turning on start one
 *     attempt. The watch coming back often gives no signal, so while it is away an alarm also
 *     starts an attempt every 3 minutes, and every 15 after half an hour. A burst is needed because a drop can leave the Bluetooth
 *     link up, with no further signal to come (FINDINGS §72);
 *   - the runtime ACL receiver also drops the session when the link goes down;
 *   - fast RE-AUTH from the stored session key (no re-pair) on each reconnect.
 */
public class WatchService extends Service {
    private static final String TAG = "WatchSvc";
    private static final String FGS_CHANNEL = "watchbridge.fgs";
    private static final long BACKOFF_MIN_MS = 3_000, BACKOFF_MAX_MS = 60_000, POLL_MS = 15_000;
    private static final int BURST = 5;                                  // retries after a likely-present signal
    private static final long UNSUPPORTED_RETRY_MS = 30 * 60_000;   // a permanent rejection: try again rarely
    private static final long DROP_AWAKE_MS = 30_000;               // after a drop, keep the CPU up for the first retries

    private static WatchService sInstance;
    private final Set<String> workers = ConcurrentHashMap.newKeySet();   // addrs with a running loop
    private volatile String connectedAddr;
    private volatile boolean running = true;
    private final Object wake = new Object();
    private long kicks;                                                  // guarded by wake; each loop sees every kick
    private int kickRetries;                                             // guarded by wake: retries the latest kicks asked for
    private volatile boolean attempting;                                 // a connect is under way
    private static final TryNow ASKED = new TryNow();                    // the user tapped Try now
    private volatile long attemptEnded = -10_000;                        // uptime of the last failed attempt
    private PowerManager.WakeLock dropAwake;                             // guarded by wake

    /** Keeps the CPU running for at most DROP_AWAKE_MS after the link drops. The retry waits use
     *  a clock that stops while the phone sleeps, so without this "3 s" became minutes. */
    private void stayAwakeAfterDrop() {
        synchronized (wake) {
            try {
                if (dropAwake == null) {
                    PowerManager pm = getSystemService(PowerManager.class);
                    if (pm == null) return;
                    dropAwake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "watchbridge:reconnect");
                    dropAwake.setReferenceCounted(false);
                }
                dropAwake.acquire(DROP_AWAKE_MS);
            } catch (RuntimeException e) { Log.w(TAG, "wake lock: " + e); }
        }
    }
    // ---- while the watch is away: one attempt now and then ----
    // The watch coming back gives no signal: it doesn't call the phone, and Android's companion-device
    // presence doesn't notice it (FINDINGS "Reconnect speed", 2026-12-21). The alarm wakes the phone; Android may delay it.
    private static final String ACTION_AWAY = "io.github.nicosp.watchbridge.TRY_AWAY_WATCH";
    private volatile long awaySince;                                     // elapsed time the attempts first ran out; 0: not away
    private BroadcastReceiver awayReceiver;

    /** How long to wait for the next attempt: often at first, since most absences are short. */
    static long awayDelay(long awayMs) { return awayMs < 30 * 60_000L ? 3 * 60_000L : 15 * 60_000L; }

    private void tryAgainLater() {
        long now = SystemClock.elapsedRealtime();
        if (awaySince == 0) awaySince = now;
        try { getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + awayDelay(now - awaySince), awayIntent()); }
        catch (RuntimeException e) { Log.w(TAG, "retry alarm: " + e); }
    }
    private PendingIntent awayIntent() {
        return PendingIntent.getBroadcast(this, 0, new Intent(ACTION_AWAY).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private void registerAwayReceiver() {
        awayReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (connectedAddr != null) return;                       // a failed attempt sets the next alarm
                stayAwakeAfterDrop();
                kick("trying an away watch again", 0);
            }
        };
        registerReceiver(awayReceiver, new IntentFilter(ACTION_AWAY), Context.RECEIVER_NOT_EXPORTED);
    }

    private void letSleep() {
        synchronized (wake) { if (dropAwake != null && dropAwake.isHeld()) dropAwake.release(); }
    }

    private SapConnection conn;
    private ServiceChannel notificationCh, callCh, fmpCh, alarmCh, musicCh, weatherCh, calendarCh, healthCh, lbsCh, messagesCh;
    private volatile HostManagerSession hmSession;
    private volatile HmFraming.Reader hmReader;
    static HostManagerSession hostManagerSession() { return sInstance != null ? sInstance.hmSession : null; }
    static HmFraming.Reader hostManagerReader() { return sInstance != null ? sInstance.hmReader : null; }
    private BroadcastReceiver aclReceiver, screenReceiver;
    private final SapListener listener = new SapListener();

    @Override public void onCreate() {
        super.onCreate();
        sInstance = this;
        MediaSaver.register(this);                                     // where files from the watch go
        CallLogBridge.registerSink(this);
        if (!startForegroundNotice()) { refused = true; return; }  // stopping: see startForegroundNotice
        registerAclReceiver();
        registerAwayReceiver();
        listener.start(this::onIncomingSocket);   // watch may connect in
    }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (refused) { stopSelf(); return START_NOT_STICKY; }
        // explicit pick from MainActivity -> remember it so future connects are silent
        String picked = intent != null ? intent.getStringExtra("watch_addr") : null;
        if (picked != null) WatchStore.remember(this, picked);
        if (!WatchStore.hasRemembered(this)) {                          // forgotten since this start was asked for
            Log.i(TAG, "no watch set up: stopping"); stopSelf(); return START_NOT_STICKY;
        }
        // (re)start a connect loop for every remembered watch
        for (String addr : WatchStore.remembered(this)) startWorker(addr);
        kick("service start", 0);                                    // one attempt (presence kicks a burst itself)
        return START_STICKY;   // revived by the OS if killed; BootReceiver also restarts it
    }

    // ---- silent reconnect loop (one per remembered watch) ----
    private void startWorker(String addr) {
        if (!workers.add(addr)) return;   // already running
        new Thread(() -> {
            long backoff = BACKOFF_MIN_MS;
            int retriesLeft = BURST;
            while (running) {
                if (!WatchStore.remembered(this).contains(addr)) { Log.i(TAG, "watch " + addr + " was forgotten: not reconnecting"); break; }
                if (!addr.equals(connectedAddr)) {
                    // Never open RFCOMM to an unbonded watch: Android would try a temporary pairing,
                    // which the watch refuses, and every retry gets in the way of the real pairing.
                    // Wait for the bond instead (bond changes wake this up).
                    if (!bonded(addr)) { ASKED.clear(); waitForBond(); continue; }
                    try {
                        attempting = true;
                        doConnect(addr);
                        attempting = false;
                        if (!wanted(addr)) { closeUnwanted(addr); continue; }
                        connectedAddr = addr;
                        ExtraChecks.up(this, "phone connected");
                        WatchStore.setLastUsed(this, addr);
                        backoff = BACKOFF_MIN_MS; retriesLeft = BURST;               // the next drop gets a full burst
                        letSleep();
                        awaySince = 0; ASKED.clear();
                        Log.i(TAG, "silent-connected " + addr);
                    } catch (PeerHandshake.Rejected r) {
                        attempting = false; attemptEnded = SystemClock.uptimeMillis();
                        Log.w(TAG, "watch " + addr + " handshake rejected (" + (r.permanent ? "permanent" : "transient") + "): " + r.getMessage());
                        if (r.permanent) { ASKED.clear(); Notify.watchUnsupported(this, addr, r.getMessage()); sleep(UNSUPPORTED_RETRY_MS); }
                        else { sleep(backoff); backoff = Math.min(backoff * 2, BACKOFF_MAX_MS); }
                        continue;
                    } catch (Exception e) {
                        attempting = false; attemptEnded = SystemClock.uptimeMillis();
                        if (!wanted(addr)) continue;                                 // the loop ends; no alarm for another try
                        ExtraChecks.failed(this, String.valueOf(e));
                        tryAgainLater();                                             // also cuts short a wait that stalled while the phone slept
                        long soon = ASKED.afterFailure(SystemClock.elapsedRealtime());
                        boolean woken;
                        if (soon >= 0) {
                            Log.w(TAG, "connect " + addr + " failed, asked to try now: again in " + soon + "ms: " + e);
                            woken = nap(soon);
                        } else if (retriesLeft > 0) {
                            Log.w(TAG, "connect " + addr + " failed, retry in " + backoff + "ms: " + e);
                            retriesLeft--;
                            woken = nap(backoff);
                            backoff = Math.min(backoff * 2, BACKOFF_MAX_MS);
                        } else {
                            Log.w(TAG, "connect " + addr + " failed, waiting for the watch to come back: " + e);
                            letSleep();
                            woken = nap(-1);
                        }
                        if (woken) { backoff = BACKOFF_MIN_MS; retriesLeft = Math.max(retriesLeft, takeKickRetries()); }
                        continue;
                    }
                }
                if (nap(POLL_MS)) { backoff = BACKOFF_MIN_MS; retriesLeft = Math.max(retriesLeft, takeKickRetries()); }   // a drop wakes this at once
            }
            workers.remove(addr);
        }, "watch-" + addr).start();
    }

    /** Whether to stay connected to this watch: false once it is forgotten or the service stops. */
    private boolean wanted(String addr) { return running && WatchStore.remembered(this).contains(addr); }
    /** The watch was forgotten while a connection to it was being made: drop that connection. */
    private void closeUnwanted(String addr) {
        Log.i(TAG, "watch " + addr + " was forgotten while connecting: closing");
        SapConnection c = conn;
        try { if (c != null) c.close(); } catch (Exception ignored) {}
    }
    /** The user forgot this watch (it is out of WatchStore already): drop its connection, and with no
     *  other watch set up stop the service, with its notice, listener and retry alarm. */
    static void forgotten(String addr) {
        WatchService w = sInstance; if (w == null) return;
        new Thread(() -> {                                               // closing a socket isn't for the main thread
            if (addr.equalsIgnoreCase(w.connectedAddr)) w.onDisconnected(w.connectedAddr);   // another watch's session stays up
            synchronized (w.bondLock) { w.bondLock.notifyAll(); }
            w.ui.post(() -> {
                if (WatchStore.hasRemembered(w)) return;
                Log.i(TAG, "the last watch was forgotten: stopping"); w.stopSelf();
            });
        }, "forget-watch").start();
    }

    private final Object bondLock = new Object();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean bonded(String addr) {
        try { return BluetoothAdapter.getDefaultAdapter().getRemoteDevice(addr).getBondState() == BluetoothDevice.BOND_BONDED; }
        catch (SecurityException e) { return true; }                   // no permission to ask: let the connect report it
    }
    private void waitForBond() {
        synchronized (bondLock) { try { bondLock.wait(BACKOFF_MAX_MS); } catch (InterruptedException ignored) {} }
    }
    /** A remembered watch's bond changed (BluetoothDevice.ACTION_BOND_STATE_CHANGED). */
    private void onBondChanged(String addr, int state, int previous) {
        if (state == BluetoothDevice.BOND_BONDED) {
            Log.i(TAG, "bonded with " + addr + ": connecting");
            ui.post(() -> Toast.makeText(this, io.github.nicosp.watchbridge.R.string.pair_paired, Toast.LENGTH_SHORT).show());
        } else if (state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING) {
            Log.w(TAG, "pairing with " + addr + " failed or was cancelled");
            ui.post(() -> Toast.makeText(this, io.github.nicosp.watchbridge.R.string.pair_failed, Toast.LENGTH_LONG).show());
        }
        synchronized (bondLock) { bondLock.notifyAll(); }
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
        if (!WatchStore.remembered(this).contains(addr)) {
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
                if (!wanted(addr)) { closeUnwanted(addr); return; }
                connectedAddr = addr; ASKED.clear();
                WatchStore.setLastUsed(this, addr);
                ExtraChecks.up(this, "watch connected");
                Log.i(TAG, "watch connected in " + addr);
            } catch (PeerHandshake.Rejected r) {
                Log.w(TAG, "incoming watch " + addr + " rejected: " + r.getMessage());
                if (r.permanent) Notify.watchUnsupported(this, addr, r.getMessage());
                try { s.close(); } catch (Exception ignored) {}
            } catch (Exception e) { Log.w(TAG, "incoming session failed: " + e); }
        }, "incoming-" + addr).start();
    }

    private SapConnection newConnection(String watchAddr) {
        // The ECG service is advertised only while ECG is on (after consent): with it off the watch's
        // ECG app sees no phone app, as without Samsung Health Monitor (docs/services/ECG.md).
        List<SapService> services = new ArrayList<>(SapService.defaults());
        if (!Consent.ECG.active(this)) services.removeIf(sv -> sv.profile.equals(EcgProtocol.PROFILE));
        if (!Consent.BP.active(this)) services.removeIf(sv -> sv.profile.equals(BpProtocol.PROFILE));   // likewise (docs/services/BP.md)
        SapConnection c = sapConnection(watchAddr, services, cause -> { ExtraChecks.down(WatchService.this, cause); WatchService.this.onDisconnected(watchAddr); });
        if (Compat.frameCapture(this)) c.setFrameTap(FrameRecorder.start(this));   // before the first byte (handshake + auth)
        c.setForceAuthMode(CaptureConfig.FORCE_AUTH_MODE);
        c.setLengthSizeOverride(CaptureConfig.LENGTH_SIZE_OVERRIDE);
        return c;
    }

    /** A SAP connection to the watch with these services, on any link: what comes in is routed the
     *  same way whichever link it arrived on, and replies go back on that link. */
    private SapConnection sapConnection(String watchAddr, List<SapService> services, Consumer<Exception> onDown) {
        String phoneAddr = BluetoothAdapter.getDefaultAdapter().getAddress();
        SapConnection c = new SapConnection(watchAddr, phoneAddr, services);
        c.setManufacturer(Compat.hostVendor(this));                     // the same vendor as the host manager's (null: this phone's)
        c.setMessageTap(Diag::message);                                 // health check: counts and errors per feature, no contents
        c.setListener(new SapConnection.Listener() {
            @Override public void onServiceConnected(SapService svc, SapConnection.Session s) {
                Log.i(TAG, "watch connected service " + svc.profile + " (session " + s.sessionId + ", ch " + s.channelId + ")");
                if (svc.profile.equals(FeatureExchange.PROFILE)) { startFeatureExchange(c, svc); return; }
                if (fileLinks.contains(c) && svc.profile.equals(WatchRouter.P_HOSTMANAGER)) { Log.i(TAG, "file link: the watch connected host manager (for a file only)"); return; }
                if (!Features.enabled(WatchService.this, svc.profile)) return;
                router.execute(() -> {                                     // host manager: the phone speaks first
                    try { routerFor(c).onServiceConnected(svc.profile); } catch (Exception e) { Log.w(TAG, "connected " + svc.profile + ": " + e); }
                });
            }
            @Override public void onData(SapService svc, SapConnection.Session s, byte[] payload) {
                if (svc.profile.equals("/system/filetransfer")) { SaftHub.onData(c, svc, payload); return; }   // SAFT engines, not the router
                if (svc.profile.equals(FeatureExchange.PROFILE)) { onFeatureExchange(c, svc, payload); return; }
                if (fileLinks.contains(c) && svc.profile.equals(WatchRouter.P_HOSTMANAGER)) { Log.w(TAG, "file link: host-manager message dropped (" + payload.length + " bytes)"); return; }
                logFromWatch(svc.profile, payload);
                if (!Features.enabled(WatchService.this, svc.profile)) { Log.d(TAG, "feature off, dropped " + svc.profile); return; }
                // off the reader thread; one at a time, in order
                router.execute(() -> {
                    try { routerFor(c).route(svc.profile, payload); }
                    // StackOverflowError: Android's org.json parses recursively, so a deeply nested
                    // message from the watch would otherwise kill this executor (and all routing).
                    catch (Exception | StackOverflowError e) { Log.w(TAG, "routing " + svc.profile + ": " + e); Diag.error(svc.profile, "routing: " + e); }
                });
            }
            @Override public void onDisconnected(Exception cause) { onDown.accept(cause); }
            @Override public void onServiceDisconnected(SapService svc, SapConnection.Session s) {
                Log.i(TAG, "watch closed " + svc.profile);
                if (svc.profile.equals("/system/filetransfer")) SaftHub.onServiceClosed(c, svc);
                if (svc.profile.equals(WatchRouter.P_CONTACTS)) ContactsBridge.closed();
            }
        });
        return c;
    }

    /** RAW phase (peer description + auth), then framed phase. */
    private void runSession(SapConnection c, String watchAddr) throws Exception {
        String phoneAddr = BluetoothAdapter.getDefaultAdapter().getAddress();
        wsmUsed = null;
        c.exchangePeerDescription();
        if (c.needsAuth()) wsmUsed = login(c, watchAddr);
        boolean setup = watchAddr.equalsIgnoreCase(WatchStore.newWatchAddress(this));            // only the watch the user chose to set up
        hmSession = new HostManagerSession(watchAddr, new AndroidHost(this, phoneAddr), setup, Compat.oobeAllowUnknownLock(this));
        if (setup) { Log.i(TAG, "connecting " + watchAddr + " in NEW-WATCH SETUP mode"); scheduleOobeIconTimeout(); }
        final HostManagerSession hm0 = hmSession;
        hm0.facesChanged = () -> {                                     // keep the last list (FaceCache), then tell the screen
            FaceCache.saveLater(this, watchAddr, hm0.faces);
            WatchEvents.send(WatchListener::facesChanged);
        };
        hm0.orderAnswered = took -> WatchEvents.send(l -> l.faceOrderAnswered(took));
        hm0.faceRemoved = (pkg, ok) -> WatchEvents.send(l -> l.faceRemoved(pkg, ok));
        hm0.facePreviewed = (pkg, jpeg) -> WatchEvents.send(l -> l.facePreviewed(pkg, jpeg));
        hm0.faceModified = pkg -> WatchEvents.send(l -> l.faceModified(pkg));
        hm0.appsChanged = () -> {                                      // keep the icons (AppIconCache), then tell the screen
            AppIconCache.saveLater(this, watchAddr, hm0.apps); AppIconCache.saveListLater(this, watchAddr, hm0.apps);
            WatchEvents.send(WatchListener::appsChanged);
        };
        hm0.phoneAppsWanted = () -> CompanionApps.send(this, hm0);
        hm0.sortAnswered = took -> WatchEvents.send(l -> l.appSortAnswered(took));
        hm0.appsOrderAnswered = (tiles, took) -> WatchEvents.send(l -> l.appOrderAnswered(tiles, took));
        hm0.hideAnswered = (cls, took) -> WatchEvents.send(l -> l.appHideAnswered(cls, took));
        hm0.syncDnd = DndSync.on(this);
        hm0.settingsChanged = cat -> {
            ExtraChecks.onSettings(hm0, cat);
            if ("advancedfeatures".equals(cat)) DndSync.watchChanged(this, hm0);
            WatchEvents.send(WatchListener::settingsChanged);
        };
        hm0.appRemoved = (pkg, ok) -> WatchEvents.send(l -> l.appRemoved(pkg, ok));
        hm0.appLaunched = r -> WatchEvents.send(l -> l.appLaunched(r));
        hm0.statusChanged = () -> WatchEvents.send(WatchListener::statusChanged);
        hm0.gallery = new HostManagerSession.GalleryListener() {        // the phone's copy of the photo faces' photos (GalleryStore)
            @Override public boolean addedOnWatch(String clock, String name, byte[] file) {
                boolean ok = GalleryStore.save(WatchService.this, watchAddr, clock, name, file);
                WatchEvents.send(WatchListener::galleryChanged);
                return ok;
            }
            @Override public void deletedOnWatch(String clock, List<String> names) {
                GalleryStore.delete(WatchService.this, watchAddr, clock, names);
                WatchEvents.send(WatchListener::galleryChanged);
            }
            @Override public void answered(boolean add, boolean ok) { WatchEvents.send(l -> l.galleryAnswered(add, ok)); }
        };
        hm0.careAnswered = (id, o) -> {
            if ("mgr_wearable_location_res".equals(id)) WatchEvents.send(WatchListener::located);
            else WatchEvents.send(l -> l.careAnswered(id));
        };
        hm0.requestNote = note -> Diag.error("/system/hostmanager", note);
        Handler requestCheck = new Handler(Looper.getMainLooper());     // unanswered requests, every 30 s while this session lasts
        requestCheck.postDelayed(new Runnable() { @Override public void run() {
            if (hmSession != hm0) return;
            Diag.checkRequests(hm0); requestCheck.postDelayed(this, 30_000);
        } }, 30_000);
        hmReader = new HmFraming.Reader();
        c.start();
        conn = c;
        NotificationForwarder.onConnected();                           // nothing is sent before the watch's INIT
        SaftHub.linkUp(new BluetoothLink(c));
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
        webProxy = new WebProxy(
            frame -> c.send(wpSvc, 502, frame),                        // direct + blocking = back-pressure
            LocalNetworkGuard.wrap(this, WebProxy.publicOnly()), m -> Log.i("WebProxy", m));
        healthCh       = new ServiceChannel(c, service("/system/watch_pedometer"), 999);
        ReminderBridge.onConnected(this, new ServiceChannel(c, service(ReminderBridge.PROFILE), 103));   // the phone opens reminders (REMINDER.md)
        pushes.start(weatherCh, healthCh, Features.available(this, Features.HEALTH));
    }

    /** WSM login on a link (Bluetooth, or Wi-Fi Direct for files): what it used, for the report. */
    private String login(SapConnection c, String watchAddr) throws Exception {
        int v = c.authProtocolVersion();
        // Every login is fresh, as Samsung's phone does (SASecurityClientFsm sends its commitment on
        // every connection and never resumes from a stored key; a real Watch3 never starts a
        // re-authentication). So either implementation can serve any connection: the switch
        // applies at the next one. Keys stored by older versions are not needed: delete them.
        WatchStore.forgetSessionKey(this, watchAddr);
        boolean useJava = Compat.wsmJava(this) && v >= 2;
        if (!useJava && !SamsungWsm.available(this)) {               // not added yet, or a build without it (Play)
            libraryMissing = true;
            try { c.close(); } catch (Exception ignored) {}
            throw new IOException("the watch needs Samsung's security library, which hasn't been added");
        }
        libraryMissing = false;
        String remoteId = c.wsmRemoteIdentity();                    // watch peer id (v>=770), as Samsung
        String localId = c.wsmLocalIdentity();                                          // our peer id (v>=770), as Samsung
        Log.i(TAG, "WSM identities: remote=" + remoteId + " local=" + localId + (useJava ? " (open-source WSM)" : ""));
        // Samsung's library (SamsungWsm) runs in an isolated process for this connection
        // (secure/WsmService); c.close() at disconnect releases it. JavaWsmCrypto runs in-process.
        WsmCrypto crypto = useJava
            ? new JavaWsmCrypto(remoteId, localId, null)
            : SamsungWsm.crypto(this, remoteId, localId, v);
        try { c.authenticate(crypto); }
        catch (Exception e) { crypto.close(); throw e; }
        return "v" + c.authProtocolVersion() + " " + (useJava ? "open-source" : "Samsung's library");
    }

    private final ExecutorService router = Executors.newSingleThreadExecutor();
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

    /** Weather and health on a schedule while connected. */
    private final PeriodicPushes pushes = new PeriodicPushes(this, () -> connectedAddr != null);

    // ---- /system/bcmservice feature exchange (docs/services/BCMSERVICE.md); system plumbing, no feature switch
    private static boolean bcmV2(SapConnection c) {
        Integer v = c.remoteProviderVersion(FeatureExchange.PROFILE);
        return v != null && v == SapProtocol.aspVersion(2, 0);
    }
    private void startFeatureExchange(SapConnection c, SapService svc) {
        byte[] req = FeatureExchange.openingRequests(bcmV2(c));
        try { c.send(svc, svc.channelId, req, false); Log.i(TAG, "feature exchange: sent " + FeatureExchange.parse(req)); }
        catch (Exception e) { Log.w(TAG, "feature exchange: " + e); }
    }
    private void onFeatureExchange(SapConnection c, SapService svc, byte[] payload) {
        List<FeatureExchange.Record> in = FeatureExchange.parse(payload);
        Log.i(TAG, "feature exchange: watch sent " + in + (FeatureExchange.succeeded(in, bcmV2(c)) ? " (complete)" : ""));
        FeatureExchange.PhoneInfo me = new FeatureExchange.PhoneInfo();
        me.platformVersion = String.valueOf(Build.VERSION.SDK_INT);
        me.manufacturer = FeatureExchange.MAKER;       // not the host manager's vendor: the watch then opens call audio itself
        WifiDirect wd = wifiDirect();
        // The watch's logs go over Wi-Fi Direct to a host-manager agent on that link (openFileLink offers one while they're
        // on their way). If that failed last time, say no: the watch falls back to Bluetooth only when the link is refused
        // (HOSTMANAGER.md §5.5).
        boolean logs = WatchLogs.pending() && WatchLogs.useBluetooth;
        me.wifiDirect = wd.available() && !logs;
        me.wifiDirectIdle = wd.idle();
        me.p2pMac = wd.phoneMac();
        if (FeatureExchange.p2p(in, FeatureExchange.P2P_CONNECT, FeatureExchange.TYPE_REQUEST) != null)
            Log.i(TAG, "the watch asks for Wi-Fi Direct: " + (me.wifiDirect ? "yes" : "no, " + (logs ? "its logs go over Bluetooth" : wd.unavailableReason())));
        byte[] rep = FeatureExchange.replies(in, me);
        if (rep != null) {
            try { c.send(svc, svc.channelId, rep, false); Log.i(TAG, "feature exchange: answered " + FeatureExchange.parse(rep)); }
            catch (Exception e) { Log.w(TAG, "feature exchange answer: " + e); }
        }
        FeatureExchange.dispatchP2p(in, me, wd);
    }

    // ---- Wi-Fi Direct for file transfers (docs/re/WIFI-DIRECT.md): a second SAP link, only around a transfer
    private WifiDirect wifiDirect;
    synchronized WifiDirect wifiDirect() {
        if (wifiDirect == null) wifiDirect = new WifiDirect(this, new WifiDirect.Control() {
            @Override public boolean sendRecord(byte[] record) {
                SapConnection c = conn; SapService svc = c == null ? null : c.service(FeatureExchange.PROFILE);
                if (svc == null) return false;
                try { c.send(svc, svc.channelId, record, false); Log.i(TAG, "feature exchange: sent " + FeatureExchange.parse(record)); return true; }
                catch (Exception e) { Log.w(TAG, "feature exchange: " + e); return false; }
            }
            @Override public WifiDirectLink.SapOpener sapOpener() { return WatchService.this::openFileLink; }
        });
        return wifiDirect;
    }
    static WifiDirect wifiDirectOrNull() { WatchService w = sInstance; return w == null ? null : w.wifiDirect(); }

    /** The services a file link offers: file transfer and the apps that send files, nothing else. While the watch's
     *  logs are on their way, host manager too: the watch sends them only to a host-manager agent on the Wi-Fi link
     *  (HOSTMANAGER.md §5.5). It carries no host-manager messages there (see sapConnection). */
    private static final Set<String> FILE_LINK_PROFILES = new HashSet<>(Arrays.asList(
        "/system/filetransfer", WatchRouter.P_GALLERY_TX, WatchRouter.P_GALLERY_RX, WatchRouter.P_MUSIC));

    /** SAP on a new stream pair to the connected watch, for files: the phone speaks first. */
    /** Wi-Fi Direct file links (weakly held): host manager on one carries files only. */
    private final Set<SapConnection> fileLinks = Collections.synchronizedSet(Collections.newSetFromMap(new java.util.WeakHashMap<>()));
    private SapConnection openFileLink(InputStream in, OutputStream out, Runnable onLost) throws Exception {
        String watchAddr = connectedAddr;
        if (watchAddr == null) throw new IOException("the watch is not connected");
        List<SapService> services = new ArrayList<>();
        boolean logs = WatchLogs.pending();
        for (SapService sv : SapService.defaults())
            if (FILE_LINK_PROFILES.contains(sv.profile) || (logs && sv.profile.equals(WatchRouter.P_HOSTMANAGER))) services.add(sv);
        if (logs) { WatchLogs.wifiOffered = true; Log.i(TAG, "file link: offering host manager too, for the watch's logs"); }
        SapConnection c = sapConnection(watchAddr, services, cause -> onLost.run());
        fileLinks.add(c);
        c.attachStreams(in, out, true);
        c.exchangePeerDescription();
        if (c.needsAuth()) login(c, watchAddr);
        c.start();
        if (!c.awaitDiscovery(15_000)) { c.close(); throw new IOException("no service discovery on the file link"); }
        return c;
    }

    private static SapService service(String profile) {
        for (SapService s : SapService.defaults()) if (s.profile.equals(profile)) return s;
        throw new IllegalArgumentException("unknown profile " + profile);
    }

    private void onDisconnected(String addr) {
        HostManagerSession hm = hmSession;
        if (hm != null) hm.requests.disconnected();                     // what was still waiting is lost, not ignored
        Diag.save(this);
        LocationBridge.stopAll(this);                                  // as Samsung: link lost -> stop tracking
        NotificationForwarder.onDisconnected();
        SaftHub.allDown();
        wifiDirect().watchDisconnected();
        CameraBridge.linkLost();                                       // as Samsung: SAP lost -> close the camera
        ContactsBridge.disconnected();
        SmsHistory.disconnected();
        ReminderBridge.onDisconnected(this);
        if (webProxy != null) { webProxy.closeAll(); webProxy = null; }   // as Samsung: close every socket
        if (addr.equals(connectedAddr)) {
            boolean again = wanted(addr);
            Log.i(TAG, "watch disconnected " + addr + (again ? " — will reconnect" : ""));
            connectedAddr = null;
            try { if (conn != null) conn.close(); } catch (Exception ignored) {}
            if (again) stayAwakeAfterDrop();
            kick("link dropped", BURST);
        }
    }


    // ---- ACL connect/disconnect -> kick/drop the loop ----
    private void registerAclReceiver() {
        aclReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(i.getAction())) {
                    if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) {
                        synchronized (bondLock) { bondLock.notifyAll(); }   // bonds read as "none" while Bluetooth is off
                        kick("Bluetooth turned on", BURST);
                    }
                    return;
                }
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || !WatchStore.remembered(c).contains(d.getAddress())) return;
                if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(i.getAction()))
                    onBondChanged(d.getAddress(), i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1), i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1));
                else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction())) { startWorker(d.getAddress()); kick("watch's Bluetooth link up", BURST); }
                else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(i.getAction())) onDisconnected(d.getAddress());
                else if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(i.getAction()))
                    Diag.callAudioChanged(i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1), i.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1));
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);   // call audio: logged for the health check
        registerReceiver(aclReceiver, f);
        // The screen turning on: one attempt if the watch isn't connected (the phone is awake anyway).
        screenReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { if (connectedAddr == null) kick("screen on", 0); }
        };
        registerReceiver(screenReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
        Diag.callAudio(this);                                              // asks Android for the hands-free profile early
        // Phone time zone / time / locale changed while connected: tell the watch, as Samsung's HostManager does.
        settingsReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                HostManagerSession hm = hmSession; SapConnection sc = conn;
                if (hm == null || sc == null || i.getAction() == null) return;
                List<HostManagerSession.Out> outs;
                switch (i.getAction()) {
                    case Intent.ACTION_TIMEZONE_CHANGED: outs = hm.phoneTimeZoneChanged(); break;
                    case Intent.ACTION_TIME_CHANGED: case Intent.ACTION_DATE_CHANGED: outs = hm.phoneDateTimeChanged(); break;
                    case Intent.ACTION_LOCALE_CHANGED: outs = hm.phoneLocaleChanged(); break;
                    case LocationManager.PROVIDERS_CHANGED_ACTION: {              // as HostManager: only what changed
                        LocationManager lm = getSystemService(LocationManager.class);
                        boolean gps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER), wps = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
                        outs = new ArrayList<>();
                        if (gps != lastGps) { lastGps = gps; outs.addAll(hm.phoneGpsChanged(gps)); }
                        if (wps != lastWps) { lastWps = wps; outs.addAll(hm.phoneWpsChanged(wps)); }
                        break;
                    }
                    default: return;
                }
                if (!outs.isEmpty()) router.execute(() -> { try { routerFor(sc).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "settings push: " + e); } });
            }
        };
        IntentFilter sf = new IntentFilter();
        sf.addAction(Intent.ACTION_TIMEZONE_CHANGED); sf.addAction(Intent.ACTION_TIME_CHANGED);
        sf.addAction(Intent.ACTION_DATE_CHANGED); sf.addAction(Intent.ACTION_LOCALE_CHANGED);
        sf.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        LocationManager lm = getSystemService(LocationManager.class);
        lastGps = lm.isProviderEnabled(LocationManager.GPS_PROVIDER); lastWps = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        registerReceiver(settingsReceiver, sf);
        companionReceiver = CompanionApps.listen(this);
        // "Automatic date and time" has no broadcast: watch the setting, and send only a real change (as Samsung's observer).
        lastAutoTime = Settings.Global.getInt(getContentResolver(), Settings.Global.AUTO_TIME, 1);
        autoTimeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) {
                int now = Settings.Global.getInt(getContentResolver(), Settings.Global.AUTO_TIME, 1);
                if (now == lastAutoTime) return;
                lastAutoTime = now;
                HostManagerSession hm = hmSession; SapConnection sc = conn;
                if (hm == null || sc == null) return;
                List<HostManagerSession.Out> outs = hm.phoneAutoTimeChanged();
                if (!outs.isEmpty()) router.execute(() -> { try { routerFor(sc).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "auto time push: " + e); } });
            }
        };
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(Settings.Global.AUTO_TIME), false, autoTimeObserver);
    }
    private ContentObserver autoTimeObserver;
    private int lastAutoTime;
    private BroadcastReceiver settingsReceiver, companionReceiver;
    /** The phone's GPS and network location switches, as last seen (HostManager's isGPSEnabled / isWPSEnabled). */
    private boolean lastGps, lastWps;

    /** The smart relay switch changed: tell a connected watch (mgr-smartrelay-req). */
    static void smartRelayChanged() {
        WatchService w = sInstance; if (w == null) return;
        HostManagerSession hm = w.hmSession; SapConnection sc = w.conn;
        if (hm == null || sc == null) return;
        List<HostManagerSession.Out> outs = hm.smartRelayChanged();
        if (!outs.isEmpty()) w.router.execute(() -> { try { w.routerFor(sc).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "smart relay: " + e); } });
    }

    private boolean refused;                                           // Android refused the foreground start
    /** Shows the ongoing notice; false (and stops the service) when Android refuses it. */
    private boolean startForegroundNotice() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(FGS_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(FGS_CHANNEL, getString(io.github.nicosp.watchbridge.R.string.channel_connection), NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, FGS_CHANNEL)
            .setContentTitle(getString(io.github.nicosp.watchbridge.R.string.fgs_title))
            .setContentText(getString(locationFgs ? io.github.nicosp.watchbridge.R.string.fgs_location : io.github.nicosp.watchbridge.R.string.fgs_connected))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE))                             // tap: open the app
            .build();
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (locationFgs && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        try { startForeground(1, n, type); return true; }
        catch (Exception e) { Log.w(TAG, "foreground type " + type + ": " + e.getMessage()); }
        try { startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); return true; }
        catch (Exception e) {
            // Android refuses a "connected device" service without Bluetooth permission or a companion
            // association (e.g. before setup, or after the user revoked them): stop instead of crashing.
            Log.w(TAG, "can't run as a foreground service (" + e.getMessage() + "); stopping until the app is set up");
            stopSelf();
            return false;
        }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }
    /** Wait up to ms, or until a kick if ms < 0 (the clock stops while the phone sleeps, so a waiting
     *  loop costs nothing then); true if kick() woke it. */
    private boolean nap(long ms) {
        synchronized (wake) {
            long seen = kicks, end = SystemClock.uptimeMillis() + ms;
            for (long left = ms; kicks == seen && running && (ms < 0 || left > 0); left = end - SystemClock.uptimeMillis()) {
                try { wake.wait(ms < 0 ? 0 : left); } catch (InterruptedException ignored) { break; }
            }
            return kicks != seen;
        }
    }
    /** The retries the kicks since the last take asked for (the most of them). */
    private int takeKickRetries() { synchronized (wake) { int r = kickRetries; kickRetries = 0; return r; } }
    /** Wake the reconnect loop now (link dropped, the watch's Bluetooth link came up, presence). A
     *  connect attempt brings the Bluetooth link up itself (and with it presence): those signals are
     *  ignored during an attempt and for 2 s after a failed one, so they can't spin the loop. */
    void kick(String why, int retries) {
        if (!"link dropped".equals(why) && (attempting || SystemClock.uptimeMillis() - attemptEnded < 2_000)) return;
        synchronized (wake) { kicks++; kickRetries = Math.max(kickRetries, retries); wake.notifyAll(); }
        if (connectedAddr == null) Log.i(TAG, "reconnect now: " + why);
    }
    /** The user says the watch is there (Try now): attempts close together for a minute (TryNow), also
     *  during or right after an attempt, and the attempts after it come often again (awayDelay). */
    static void tryNow(Context c) {
        ASKED.tapped(SystemClock.elapsedRealtime());
        WatchService w = sInstance;
        if (w == null) { c.startForegroundService(new Intent(c, WatchService.class)); return; }   // its loops start with an attempt
        for (String addr : WatchStore.remembered(c)) w.startWorker(addr);
        Log.i(TAG, "reconnect now: asked by the user");
        w.awaySince = 0;
        synchronized (w.wake) { w.kicks++; w.wake.notifyAll(); }
        synchronized (w.bondLock) { w.bondLock.notifyAll(); }               // not paired: nothing to try, and trying() ends at once
    }
    /** The attempts the user asked for aren't over yet. */
    static boolean tryingNow() { return ASKED.trying(SystemClock.elapsedRealtime()); }
    /** They are over, and the watch wasn't reached. */
    static boolean missed() { return ASKED.missed(SystemClock.elapsedRealtime()); }
    /** An attempt is under way, asked for or automatic. */
    static boolean trying() { WatchService w = sInstance; return tryingNow() || w != null && w.connectedAddr == null && w.attempting; }
    /** The companion-device presence reported the watch in range. */
    static void watchInRange() { WatchService w = sInstance; if (w != null) w.kick("watch in range", BURST); }

    public static ServiceChannel notificationChannel() { return sInstance != null ? sInstance.notificationCh : null; }
    public static ServiceChannel callChannel()         { return sInstance != null ? sInstance.callCh : null; }
    public static ServiceChannel fmpChannel()          { return sInstance != null ? sInstance.fmpCh : null; }
    public static ServiceChannel alarmChannel()        { return sInstance != null ? sInstance.alarmCh : null; }
    public static ServiceChannel musicChannel()        { return sInstance != null ? sInstance.musicCh : null; }
    public static ServiceChannel calendarChannel()     { return sInstance != null ? sInstance.calendarCh : null; }
    private volatile WebProxy webProxy;
    private static final ExecutorService WEBPROXY_RX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "webproxy-rx"); t.setDaemon(true); return t; });
    static void webProxy(byte[] frame) {
        WatchService w = sInstance; WebProxy p = w == null ? null : w.webProxy;
        if (p != null) WEBPROXY_RX.execute(() -> p.onMessage(frame));
    }
    /** The weather locations changed: send the watch fresh weather now, not at the next hourly push. */
    static void weatherChanged() {
        WatchService w = sInstance; ServiceChannel ch = w == null ? null : w.weatherCh;
        if (ch == null || w.connectedAddr == null || !Features.enabled(w, "/system/weather2")) return;
        Context ctx = w.getApplicationContext();
        w.router.execute(() -> { byte[] d = WeatherSource.data(ctx, true); if (d != null) ch.send(d); });
    }
    /** Open the contacts connection from the phone, as Samsung's does before sending files (no-op if open). */
    static void openContacts() {
        WatchService w = sInstance; SapConnection c = w == null ? null : w.conn;
        SapService svc = c == null ? null : c.service(WatchRouter.P_CONTACTS);
        if (svc == null || c.isServiceConnected(svc)) return;
        Log.i(TAG, "opening contacts to the watch");
        try { c.openService(svc, 15_000); } catch (Exception e) { Log.w(TAG, "open contacts: " + e); }
    }
    /** Send the contacts key again on the open connection. */
    static void contactsKeyAgain() {
        WatchService w = sInstance; SapConnection c = w == null ? null : w.conn;
        if (c == null) return;
        w.router.execute(() -> { try { w.routerFor(c).contactsKey(); } catch (Exception e) { Log.w(TAG, "contacts key: " + e); } });
    }
    /** Push the watch's changed buddy list (favourites) on the open connection. */
    static void contactsBuddiesChanged(ContactsCodec.Buddies b) {
        WatchService w = sInstance; SapConnection c = w == null ? null : w.conn;
        if (c == null) return;
        w.router.execute(() -> { try { w.routerFor(c).contactsBuddiesChanged(b); } catch (Exception e) { Log.w(TAG, "buddy list: " + e); } });
    }
    /** A channel on any registered service (main channel), e.g. gallery transfer / music transfer. */
    static ServiceChannel channelFor(String profile) {
        WatchService w = sInstance; if (w == null || w.conn == null) return null;
        SapService svc = w.conn.service(profile); return svc == null ? null : new ServiceChannel(w.conn, svc, svc.channelId);
    }
    // ---------------------------------------------------------------- new-watch setup (OOBE.md)
    /** Change one of the watch's own settings (WatchSettings); with Extra checks on, it is read back. */
    static boolean changeWatchSetting(HostManagerSession hm, String id, String value) {
        List<HostManagerSession.Out> outs = hm.changeSetting(id, value);
        if (outs.isEmpty() || !sendHostManager(outs)) return false;
        ExtraChecks.expect(appContext(), id, value);
        return true;
    }
    /** Host-manager messages from outside the router (they still pass its never-send guard). */
    static boolean sendHostManager(List<HostManagerSession.Out> outs) {
        WatchService w = sInstance; if (w == null || w.conn == null || w.hmSession == null) return false;
        SapConnection c = w.conn;
        w.router.execute(() -> { try { w.routerFor(c).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "host manager send: " + e); } });
        return true;
    }
    private static final Object ORDER_TICK = new Object();    // marks the ticks among ui's messages
    /** Each shows a new order and gets it to the watch once the user pauses (HostManagerSession's OrderSync). */
    static boolean sendAppOrder(HostManagerSession hm, List<String> keys) { return current(hm) && hm.setAppOrder(keys) && startOrderTicks(hm); }
    static boolean sendTileOrder(HostManagerSession hm, List<String> keys) { return current(hm) && hm.setTileOrder(keys) && startOrderTicks(hm); }
    static boolean sendFaceOrder(HostManagerSession hm, List<String> packages) { return current(hm) && hm.setFaceOrder(packages) && startOrderTicks(hm); }
    /** Adds or removes tiles (HostManagerSession.setTiles). */
    static boolean sendTiles(HostManagerSession hm, List<String> keys) {
        List<HostManagerSession.Out> outs = current(hm) ? hm.setTiles(keys) : List.of();
        return !outs.isEmpty() && sendHostManager(outs) && startOrderTicks(hm);
    }
    private static boolean current(HostManagerSession hm) { return hm != null && sInstance != null && hm == hostManagerSession(); }
    private static boolean startOrderTicks(HostManagerSession hm) {
        WatchService w = sInstance; if (w == null) return false;
        w.ui.removeCallbacksAndMessages(ORDER_TICK); w.orderTick(hm);
        return true;
    }
    private void orderTick(HostManagerSession hm) {
        if (hm != hostManagerSession() || !hm.ordersPending()) return;
        List<HostManagerSession.Out> outs = hm.orderTick(SystemClock.elapsedRealtime());
        for (HostManagerSession.Out o : outs) Log.i(TAG, "order: " + o.json.replaceFirst("(?s).*\"msgId\":\"(\\w+)\".*", "$1"));
        if (!outs.isEmpty()) sendHostManager(outs);
        ui.postDelayed(() -> orderTick(hm), ORDER_TICK, hm.ordersSent() ? 3_000 : 500);
    }
    /** The watch is ready: the user confirmed on the phone -> the two messages that end its setup. */
    static boolean finishNewWatchSetup() {
        WatchService w = sInstance; if (w == null || w.conn == null || w.hmSession == null) return false;
        List<HostManagerSession.Out> outs = w.hmSession.oobeFinish();
        if (outs.isEmpty()) return false;
        SapConnection c = w.conn;
        w.router.execute(() -> { try { w.routerFor(c).hostManagerSend(outs); Log.i(TAG, "new-watch setup: end-of-setup messages sent"); } catch (Exception e) { Log.w(TAG, "finish setup: " + e); } });
        return true;
    }
    /** OOBE.md §2.2: if the watch's icons never come, move on after 120 s. */
    void scheduleOobeIconTimeout() {
        SapConnection c = conn;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            HostManagerSession hm = hmSession;
            if (hm == null || c != conn) return;
            List<HostManagerSession.Out> outs = hm.oobeIconTimeout();
            if (!outs.isEmpty()) router.execute(() -> { try { routerFor(c).hostManagerSend(outs); } catch (Exception e) { Log.w(TAG, "icon timeout: " + e); } });
        }, 120_000);
    }
    static void onSetupState(HostManagerSession.State st) {
        WatchService w = sInstance; if (w == null) return;
        if (st != HostManagerSession.State.OOBE_DONE) return;
        WatchStore.setNewWatch(w, null);                                 // done: normal mode from now on
        WatchStore.watchReset(w);
    }

    /** Services whose requests from the watch are logged by msgId (FINDINGS 71), and the one whose
     *  short control messages are logged whole (photo sends to the watch, still failing). */
    private static final Set<String> LOG_MSG_ID = Set.of("/system/calendar", "/system/fmp");
    private static final String LOG_WHOLE = "/app/gallery/transfer";
    private static final Pattern MSG_ID = Pattern.compile("\"msgId\"\\s*:\\s*\"([^\"]+)\"");
    private static void logFromWatch(String profile, byte[] payload) {
        boolean whole = profile.equals(LOG_WHOLE) && payload.length < 600;
        if (!whole && !LOG_MSG_ID.contains(profile)) return;
        String s = new String(payload, StandardCharsets.UTF_8), name = profile.substring(profile.lastIndexOf('/') + 1);
        if (whole) { Log.i(TAG, name + " from watch: " + s); return; }
        Matcher m = MSG_ID.matcher(s);
        Log.i(TAG, name + " from watch: " + (m.find() ? m.group(1) : "(no msgId)"));
    }

    static String connectedAddress() { WatchService w = sInstance; return w == null ? null : w.connectedAddr; }

    /** "Transfer now": ask the watch to send its voice memos. */
    static void voiceMemosNow() {
        ServiceChannel ch = channelFor(WatchRouter.P_VOICEMEMO);
        if (ch != null) ch.send(VoiceMemoCodec.transferNow());
    }
    public static ServiceChannel messagesChannel()     { return sInstance != null ? sInstance.messagesCh : null; }
    public static ServiceChannel lbsChannel()          { return sInstance != null ? sInstance.lbsCh : null; }

    /** Add/remove the location FGS type while the watch tracks (Android requires it for background fixes). */
    static void locationInUse(boolean on) {
        WatchService w = sInstance; if (w == null) return;
        w.locationFgs = on;
        new Handler(Looper.getMainLooper()).post(w::startForegroundNotice);
    }
    private volatile boolean locationFgs;
    static Context appContext()        { return sInstance != null ? sInstance.getApplicationContext() : null; }

    /** Human-readable connection state for the status screen and diagnostics. */
    static boolean isRunning() { return sInstance != null; }
    /** Drop the current connection; the reconnect loop opens a new one (e.g. ECG was turned on, so the
     *  services we advertise changed). */
    static void reconnect() {
        WatchService w = sInstance; SapConnection c = w == null ? null : w.conn;
        if (c != null) new Thread(() -> { try { c.close(); } catch (Exception ignored) {} }, "reconnect").start();
    }
    private volatile boolean libraryMissing;
    /** How the current connection authenticated, for the status text (Watch reports): null = no WSM. */
    private volatile String wsmUsed;
    /** A watch asked to authenticate and Samsung's library isn't there (see SamsungWsm). */
    static boolean needsLibrary() { WatchService w = sInstance; return w != null && w.libraryMissing; }
    static String statusText() {
        WatchService w = sInstance;
        if (w == null) return "Service not running";
        StringBuilder b = new StringBuilder();
        b.append("Watch: ").append(w.connectedAddr != null ? "connected " + w.connectedAddr : "not connected").append('\n');
        Context ctx = w.getApplicationContext();
        b.append("Samsung library: ").append(SamsungWsm.describe(ctx))
         .append(w.libraryMissing ? " (a watch asked for it)" : "").append('\n');
        SapConnection c = w.conn;
        if (c != null) b.append("Link: flavour ").append(c.peerFlavour()).append(", protocol ").append(c.negotiatedVersion())
                        .append(" (watch ").append(c.peerVersion()).append(")")
                        .append(", compression ").append(c.compressionEnabled() ? "on" : "off")
                        .append(", WSM ").append(c.needsAuth() ? (w.wsmUsed != null ? w.wsmUsed : "pending") : "not used").append('\n');
        HostManagerSession hm = w.hmSession;
        if (hm != null) {
            b.append("Setup handshake: ").append(hm.state).append(hm.watchModel != null ? " (" + hm.watchModel + (hm.watchSw != null ? " " + hm.watchSw : "") + ")" : "").append('\n');
            if (hm.stopReason != null) b.append("STOPPED: ").append(hm.stopReason).append('\n');
            if (hm.setupMode) b.append("New-watch setup: ").append(hm.state == HostManagerSession.State.OOBE_WAIT_USER ? "ready - tap Finish setting up"
                : hm.state == HostManagerSession.State.OOBE_DONE ? "finished" : hm.oobe ? "exchanging data with the watch..." : "waiting for the watch").append('\n');
        }
        ShealthSync sh = HealthBridge.SYNC;
        b.append("Health: ").append(sh.capabilityReceived ? "watch capability received, last watch sync " + sh.watchLastSyncTime : "no capability from the watch yet").append('\n');
        b.append("Wi-Fi Direct: ").append(w.wifiDirect().describe()).append('\n');
        b.append("Remembered watches: ").append(WatchStore.remembered(ctx)).append('\n');
        return b.toString();
    }

    @Override public void onDestroy() {
        running = false;
        letSleep();
        synchronized (wake) { wake.notifyAll(); }
        listener.stop();
        router.shutdownNow();
        pushes.shutdown();
        try { if (aclReceiver != null) unregisterReceiver(aclReceiver); } catch (Exception ignored) {}
        try { if (awayReceiver != null) { unregisterReceiver(awayReceiver); getSystemService(AlarmManager.class).cancel(awayIntent()); } } catch (Exception ignored) {}
        try { if (screenReceiver != null) unregisterReceiver(screenReceiver); } catch (Exception ignored) {}
        try { if (settingsReceiver != null) unregisterReceiver(settingsReceiver); } catch (Exception ignored) {}
        try { if (companionReceiver != null) unregisterReceiver(companionReceiver); } catch (Exception ignored) {}
        try { if (autoTimeObserver != null) getContentResolver().unregisterContentObserver(autoTimeObserver); } catch (Exception ignored) {}
        try { if (conn != null) conn.close(); } catch (Exception ignored) {}
        sInstance = null;
        super.onDestroy();
    }
}
