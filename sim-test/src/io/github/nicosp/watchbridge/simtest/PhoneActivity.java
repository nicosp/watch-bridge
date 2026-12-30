package io.github.nicosp.watchbridge.simtest;

import android.app.Activity;
import android.content.Intent;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Bundle;

import io.github.nicosp.watchbridge.app.secure.RemoteWsmCrypto;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import io.github.nicosp.watchbridge.services.CameraRemote;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.FeatureExchange;
import io.github.nicosp.watchbridge.services.HmFraming;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.NotificationCodec;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.services.WatchFaces;
import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapService;
import io.github.nicosp.watchbridge.services.WatchRouter;
import io.github.nicosp.watchbridge.transport.secure.JavaWsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Phone side: the REAL SapConnection + real libwsm2 client, talking to SimWatch. */
public class PhoneActivity extends Activity {
    static final String T = "WBSIM";
    static volatile boolean JAVA_WSM;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String mode = getIntent().getStringExtra("mode");
        if ("bench".equals(mode)) { new Thread(() -> Bench.run(this), "bench").start(); return; }   // sim-test/bench.sh
        String run = getIntent().getStringExtra("run"); Log.open(getExternalFilesDir(null), run, "phone");
        HM = new HostManagerSession(SimWatch.WATCH, HOST, "oobe".equals(mode), false);   // oobe: the user chose "set up a new watch"
        JAVA_WSM = "java".equals(getIntent().getStringExtra("wsm"));   // SIM_WSM=java: no Samsung library on either side
        startService(new Intent(this, SimWatchService.class).putExtra("mode", mode).putExtra("profile", getIntent().getStringExtra("profile"))
            .putExtra("wsm", getIntent().getStringExtra("wsm")).putExtra("run", run));
        new Thread(this::run, "phone").start();
    }

    static final ShealthSync SH = new ShealthSync();
    static final HmFraming.Reader HMR = new HmFraming.Reader();
    static volatile HostManagerSession HM;
    static final HostManagerSession.Host HOST =
        new HostManagerSession.Host() {
            public String phoneBtMac() { return SimWatch.PHONE; } public String phoneBtName() { return "Phone"; } public String model() { return "emu"; }
            public String release() { return "17"; } public String display() { return "x"; } public int sdk() { return 37; } public String resolution() { return "1x1"; }
            public String manufacturer() { return "Google"; } public String locale() { return "en_US"; } public TimeZone zone() { return TimeZone.getDefault(); }
            public boolean is24h() { return true; } public String dateFormat() { return "dd-MM-yyyy"; } public int autoTime() { return 1; }
            public int batteryPercent() { return 50; } public int dataNetwork() { return 2; } public long[] ntp() { return null; } public String hmVersion() { return "2.2.09.24012551"; }
            public int packageVersion(String p) { return -1; }
        };
    private static WatchRouter router(SapConnection c) {
        return new WatchRouter(new WatchRouter.Actions() {
            public void notificationPacket(NotificationCodec.In in) { Log.i(T, "routed notification v" + in.version + " type " + in.type); }
            public void answerCall(boolean asVoice) { Log.i(T, "routed answer " + asVoice); }
            public void rejectCall(String n) {}
            public boolean startRinging(String time) { Log.i(T, "ROUTED_RING time=" + time); return true; }
            public void stopRinging() {}
            public void hostManager(String id, String j) { Log.i(T, "routed hm " + id); }
            public void pedometer(byte[] r) {}
            public void unhandled(String p, String why, byte[] b) { Log.w(T, "routed unhandled " + p + ": " + why); }
            public void camera(byte[] m) { PhoneActivity.camera(c).onMessage(m); }
            public void ecg(byte[] m) { PhoneActivity.ecg(c).onMessage(m); }
            public boolean healthReportInstalled() { return true; }
            public HostManagerSession hostManagerSession() { return HM; }
            public void hostManagerSetupState(HostManagerSession.State st) {
                Log.i(T, "OOBE_STATE " + st);
                if (st == HostManagerSession.State.OOBE_WAIT_USER)   // the user taps "Finish setting up"
                    new Thread(() -> { try { router(c).hostManagerSend(HM.oobeFinish()); } catch (Exception e) { Log.e(T, "OOBE finish: " + e, e); } }).start();
            }
            public void hostManagerStopped(String r) { Log.i(T, "HM_STOPPED " + r); }
            public HmFraming.Reader hostManagerReader() { return HMR; }
            public ShealthSync shealthSync() { return SH; }
            public void healthRecords(List<ShealthSync.Rec> recs, ShealthSync.Sync raw) {
                for (ShealthSync.Rec x : recs) Log.i(T, "ROUTED_HEALTH " + x.kind + " " + (long) x.value + " id=" + x.id);
            }
        }, new WatchRouter.Replier() {
            public void reply(String profile, byte[] reply) throws Exception { SapService d = c.service(profile); reply(profile, reply, d != null && d.secure); }
            public void reply(String profile, byte[] reply, boolean secure) throws Exception { SapService s = c.service(profile); c.send(s, s.channelId, reply, secure); }
        });
    }

    /**
     * Installs a package as the app does (docs/services/INSTALL.md), once the host manager is
     * connected: the real HostManagerSession asks, the watch asks for the file, it goes over SAFT from
     * the host manager's agent, the watch reports. (Not in first-time setup mode.)
     */
    static void install(SapConnection c) {
        try {
            for (int i = 0; i < 100 && HM.state != HostManagerSession.State.CONNECTED; i++) Thread.sleep(200);
            if (HM.state != HostManagerSession.State.CONNECTED) { Log.i(T, "install skipped: host manager " + HM.state); return; }
            final byte[] pkg = SimWatch.saftPayload("pkg", 4000);
            final String name = "tizenapp_" + System.currentTimeMillis() + "_face.tpk", path = "/data/user/0/sim/files/PM_backup/tpk/" + name;
            final String reqId = HostManagerSession.newInstallRequestId();
            HM.installs = new HostManagerSession.Installs() {
                public void sendFile(String id) {
                    new Thread(() -> {
                        try {
                            ftTx.send(name, path, new ByteArrayInputStream(pkg), pkg.length, Integer.toString(SimWatch.WATCH_HM_CONSUMER),
                                Integer.toString(c.service("/system/hostmanager").agentId), 1, new Saft.SendListener() {
                                    public void done(boolean ok, int reason) { Log.i(T, "install file sent: " + ok + " reason=" + reason); }
                                });
                        } catch (Exception e) { Log.e(T, "INSTALL_FAIL send: " + e, e); }
                    }, "install-send").start();
                }
                public void finished(String id, boolean ok, int rc, String err, String p, boolean face) {
                    Log.i(T, (ok && id.equals(reqId) && SimWatch.INSTALL_PKG.equals(p) && face ? "INSTALL_OK" : "INSTALL_FAIL") + " result " + rc + " package " + p + " face " + face + (err.isEmpty() ? "" : " error " + err));
                    new Thread(() -> faces(c), "faces").start();          // then the watch-face screen's exchange
                }
            };
            router(c).hostManagerSend(HM.installRequest(path, reqId, HostManagerSession.FROM_STORE));
        } catch (Exception e) { Log.e(T, "INSTALL_FAIL " + e, e); }
    }

    /** The Watch faces screen's exchange: refresh (list, order, icons), then show another face. */
    static void faces(SapConnection c) {
        try {
            WatchFaces f = HM.faces;
            boolean current = SimWatch.FACE_A.equals(f.current());                 // from mgr_watch_info_res
            router(c).hostManagerSend(HM.refreshFaces());
            for (int i = 0; i < 50 && !(f.list().size() == 3 && f.icon(f.list().get(1)) != null); i++) Thread.sleep(100);
            List<WatchFaces.Face> l = f.list();
            boolean listed = l.size() == 3 && SimWatch.FACE_B.equals(l.get(0).packageName) && "Tom & Jerry".equals(l.get(0).name)
                && f.icon(l.get(1)) != null && Arrays.equals(f.icon(l.get(1)), SimWatch.saftPayload("icon", 300));
            Log.i(T, (current && listed ? "FACES_LIST_OK" : "FACES_LIST_FAIL") + " current=" + f.current() + " list=" + l);
            router(c).hostManagerSend(HM.setFace(SimWatch.FACE_B));
            for (int i = 0; i < 50 && !SimWatch.FACE_B.equals(f.current()); i++) Thread.sleep(100);
            Log.i(T, (SimWatch.FACE_B.equals(f.current()) ? "FACES_SET_OK" : "FACES_SET_FAIL") + " current=" + f.current());
            // move the preinstalled face up: [B, A, C] -> [A, B, C]
            final CountDownLatch checked = new CountDownLatch(1); final boolean[] took = { false };
            HM.orderAnswered = t -> { took[0] = t; checked.countDown(); };
            HM.setFaceOrder(f.moved(SimWatch.FACE_A, -1));
            boolean confirmed = false;                                             // sent after a pause, asked 5 s later: by a faster clock here
            for (int i = 0; i < 40 && !confirmed; i++) {
                router(c).hostManagerSend(HM.orderTick(i * 2_000L));
                confirmed = checked.await(250, TimeUnit.MILLISECONDS);
            }
            Log.i(T, (confirmed && took[0] && f.list().get(0).packageName.equals(SimWatch.FACE_A) ? "FACES_ORDER_OK" : "FACES_ORDER_FAIL") + " confirmed=" + (confirmed && took[0]) + " list=" + f.list());
            // remove: never the preinstalled face or the one showing; the installed one, once the watch agrees
            boolean refused = HM.removeFace(SimWatch.FACE_A).isEmpty() && HM.removeFace(SimWatch.FACE_B).isEmpty();
            final CountDownLatch gone = new CountDownLatch(1); final boolean[] okR = { false };
            HM.faceRemoved = (p, ok) -> { okR[0] = ok && SimWatch.FACE_C.equals(p); gone.countDown(); };
            router(c).hostManagerSend(HM.removeFace(SimWatch.FACE_C));
            boolean answered = gone.await(5, TimeUnit.SECONDS);
            Thread.sleep(500);                                                     // the list the phone asks for again
            Log.i(T, (refused && answered && okR[0] && f.list().size() == 2 && !f.removable(SimWatch.FACE_C) ? "FACES_REMOVE_OK" : "FACES_REMOVE_FAIL")
                + " refused=" + refused + " answered=" + answered + " list=" + f.list());
        } catch (Exception e) { Log.e(T, "FACES_FAIL " + e, e); }
    }

    /** The app's ECG conversation (EcgProtocol.Phone) as EcgBridge uses it, consent given, storage in memory. */
    private static volatile EcgProtocol.Phone ecg; private static volatile SapConnection ecgConn;
    static synchronized EcgProtocol.Phone ecg(SapConnection c) {
        if (ecg != null && ecgConn == c) return ecg;
        ecgConn = c;
        final Set<String> kept = new HashSet<>();
        return ecg = new EcgProtocol.Phone(new EcgProtocol.Phone.Host() {
            public boolean active() { return true; }
            public int[] dob() { return new int[]{ 1980, 0, 1 }; }
            public boolean oldEnough() { return true; }
            public boolean leftWrist() { return true; }
            public boolean store(EcgProtocol.Recording r) { return kept.add(r.uuid); }
            public void send(byte[] m) { try { SapService s = c.service(EcgProtocol.PROFILE); c.send(s, s.channelId, m, s.secure); } catch (Exception e) { Log.e(T, "ECG send: " + e, e); } }
            public void received(List<EcgProtocol.Recording> added, List<EcgProtocol.Recording> all) {
                for (EcgProtocol.Recording r : added) Log.i(T, "ROUTED_ECG " + r.uuid + " " + r.samples.length + " samples");
            }
            public String phoneModel() { return Build.MODEL; }
            public void log(String m) { Log.i(T, "ecg: " + m); }
        });
    }
    /** The app's CameraRemote over the real connection, with a stand-in camera (no screen in this test app). */
    private static volatile CameraRemote cam; private static volatile SapConnection camConn;
    static synchronized CameraRemote camera(SapConnection c) {
        if (cam != null && camConn == c) return cam;
        camConn = c;
        final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        final CameraRemote[] self = new CameraRemote[1];
        cam = self[0] = new CameraRemote(new CameraRemote.Phone() {
            public void send(byte[] m) {
                try { SapService s = c.service(CameraRemote.PROFILE); c.send(s, s.channelId, m, s.secure); }
                catch (Exception e) { Log.e(T, "CAM send: " + e, e); }
            }
            public boolean screenLocked() { return false; }
            public void openCamera(boolean front) { timer.schedule(() -> self[0].cameraOpened(front, 1, 8, true), 200, TimeUnit.MILLISECONDS); }
            public void closeCamera() { self[0].cameraClosed(); }
            public void takePicture() { timer.execute(() -> { self[0].captureStarted(); self[0].pictureTaken(); }); }
            public void setLens(boolean front) {}
            public void setFlash(int mode) {}
            public void setZoom(double r) {}
            public Runnable after(long ms, Runnable r) { ScheduledFuture<?> f = timer.schedule(r, ms, TimeUnit.MILLISECONDS); return () -> f.cancel(false); }
            public void unhandled(String why, byte[] m) { Log.w(T, "CAM unhandled: " + why); }
        });
        return cam;
    }

    // SAFT engines on the REAL SapConnection: receiver (our consumer) and sender (our provider)
    static volatile Saft ftRx, ftTx;
    static Saft saft(SapConnection c, int role) {
        SapService svc = c.service("/system/filetransfer", role);
        return new Saft(new Saft.Link() {
            public void ctrl(byte[] j) throws Exception { c.send(svc, 100, j); }
            public void data(byte[] f) throws Exception { c.send(svc, 101, f); }
            public void data(byte[] f, boolean compress) throws Exception { c.send(svc, 101, f, svc.secure, compress); }
        }, role == SapProtocol.ROLE_CONSUMER ? new Saft.Receiver() {
            final ByteArrayOutputStream got = new ByteArrayOutputStream();
            public OutputStream onSetup(Saft.Setup st, int[] r) { Log.i(T, "SAFT phone accepting " + st.fileName + " " + st.fileSize + " B"); return got; }
            public void onReceived(Saft.Setup st, boolean ok, int reason) {
                boolean same = Arrays.equals(got.toByteArray(), SimWatch.saftPayload("w2p", (int) st.fileSize));
                Log.i(T, (ok && same ? "SAFT_RX_OK" : "SAFT_RX_FAIL") + " " + st.fileName + " " + got.size() + " bytes ok=" + ok + " reason=" + reason);
            }
        } : null, m -> Log.i(T, "phone " + m));
    }

    private void run() {
        try {
            LocalSocket s = new LocalSocket();
            for (int i = 0; ; i++) {
                try { s.connect(new LocalSocketAddress(SimWatchService.SOCKET)); break; }
                catch (Exception e) { if (i > 50) throw e; Thread.sleep(100); s = new LocalSocket(); }
            }
            SapConnection c = new SapConnection(SimWatch.WATCH, SimWatch.PHONE, SapService.defaults());
            c.attachStreams(s.getInputStream(), s.getOutputStream());
            // Called from the reader and the sender thread: count atomically, so exactly one frame sees 60.
            final AtomicIntegerArray tapN = new AtomicIntegerArray(2);
            final AtomicInteger tapTotal = new AtomicInteger();
            final byte[][] firstOut = new byte[1][];
            // Also record every frame in the app's FrameRecorder format, so the test can
            // run capture/decode-frames.sh on a recording of the real connection.
            final Writer rec = new FileWriter(new File(getExternalFilesDir(null), "frames.txt"));
            rec.write("# Watch Bridge raw SAP frames: ms direction length hex\n");
            c.setFrameTap((outgoing, f) -> { tapN.incrementAndGet(outgoing ? 1 : 0); synchronized (firstOut) { if (outgoing && firstOut[0] == null) firstOut[0] = f; }
                StringBuilder line = new StringBuilder().append(System.currentTimeMillis()).append(outgoing ? " out " : " in  ").append(f.length).append(' ');
                for (byte x : f) line.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
                synchronized (rec) { try { rec.write(line.append('\n').toString()); rec.flush(); } catch (IOException ignored) {} }
                if (tapTotal.incrementAndGet() == 60) synchronized (firstOut) { Log.i(T, "TAP_OK in=" + tapN.get(0) + " out=" + tapN.get(1) + " first out frame type=" + (firstOut[0][0] & 0xFF)); } });
            ftRx = saft(c, SapProtocol.ROLE_CONSUMER);
            ftTx = saft(c, SapProtocol.ROLE_PROVIDER);
            c.setListener(new SapConnection.Listener() {
                @Override public void onServiceConnected(SapService svc, SapConnection.Session ses) {
                    Log.i(T, "SVC_CONNECTED " + svc.profile + " session=" + ses.sessionId);
                    if (svc.profile.equals(FeatureExchange.PROFILE)) {   // as WatchService
                        Integer v = c.remoteProviderVersion(svc.profile);
                        try { c.send(svc, svc.channelId, FeatureExchange.openingRequests(v != null && v == 0x0200), false); }
                        catch (Exception e) { Log.e(T, "FE FAIL send: " + e); }
                        return;
                    }
                    if (svc.profile.equals("/system/hostmanager")) new Thread(() -> {
                        try { router(c).onServiceConnected(svc.profile); } catch (Exception e) { Log.e(T, "HM FAIL: " + e, e); }
                    }).start();
                    if (svc.profile.equals("/system/NotificationService")) {
                        // phone-initiated push on a service the watch never opened (a ringing alarm)
                        new Thread(() -> {
                            try {
                                AlarmCodec.Ringing ring = new AlarmCodec.Ringing();
                                ring.id = 7; ring.name = "Wake up"; ring.hhmm = 730; ring.alertTimeMs = System.currentTimeMillis(); ring.nowMs = ring.alertTimeMs;
                                SapService alarm = c.service("/system/alarm");
                                c.send(alarm, alarm.channelId, AlarmCodec.alertOn(ring));
                                Log.i(T, "PHONE pushed alarm on a phone-opened session");
                            } catch (Exception e) { Log.e(T, "PUSH FAIL: " + e, e); }
                        }, "alarm-push").start();
                        new Thread(() -> {                                   // phone -> watch file over a phone-opened 2-channel SAFT connection
                            try {
                                c.openService(c.service("/system/filetransfer", SapProtocol.ROLE_PROVIDER), 10000);
                                byte[] f = SimWatch.saftPayload("p2w", 5000);
                                ftTx.send(SimWatch.SAFT_P2W_NAME, "/storage/emulated/0/DCIM/Camera/" + SimWatch.SAFT_P2W_NAME, new ByteArrayInputStream(f), f.length,
                                    Integer.toString(SimWatch.WATCH_FT_CONSUMER), "308", 1, new Saft.SendListener() {
                                        public void done(boolean ok, int reason) {
                                            Log.i(T, (ok ? "SAFT_TX_DONE_OK" : "SAFT_TX_DONE_FAIL") + " reason=" + reason);
                                            if (ok) new Thread(() -> install(c), "install").start();   // then a package install, one transfer at a time
                                        }
                                    });
                            } catch (Exception e) { Log.e(T, "SAFT_TX_DONE_FAIL " + e, e); }
                        }, "saft-push").start();
                        try { c.send(svc, 104, SimWatch.P2W_TEXT.getBytes(StandardCharsets.UTF_8));
                              c.send(svc, 104, SimWatch.big("phone").getBytes(StandardCharsets.UTF_8)); }
                        catch (Exception e) { Log.e(T, "send failed: " + e, e); }
                    }
                }
                @Override public void onData(SapService svc, SapConnection.Session ses, byte[] payload) {
                    if (svc.profile.equals(FeatureExchange.PROFILE)) {   // as WatchService
                        FeatureExchange.PhoneInfo me = new FeatureExchange.PhoneInfo();
                        me.platformVersion = String.valueOf(Build.VERSION.SDK_INT); me.manufacturer = Build.MANUFACTURER;
                        List<FeatureExchange.Record> in = FeatureExchange.parse(payload);
                        Integer v = c.remoteProviderVersion(svc.profile);
                        if (FeatureExchange.succeeded(in, v != null && v == 0x0200)) Log.i(T, "FE complete (phone side)");
                        byte[] rep = FeatureExchange.replies(in, me);
                        if (rep != null) try { c.send(svc, svc.channelId, rep, false); } catch (Exception e) { Log.e(T, "FE FAIL answer: " + e); }
                        return;
                    }
                    if (svc.profile.equals("/system/filetransfer")) {
                        Saft e = svc.role == SapProtocol.ROLE_PROVIDER ? ftTx : ftRx;
                        if (e != null) e.onMessage(payload); else Log.e(T, "SAFT_FAIL no engine for role " + svc.role);
                        return;
                    }
                    if (!svc.profile.equals("/system/NotificationService")) {          // the app's real router
                        try { router(c).route(svc.profile, payload); } catch (Exception e) { Log.e(T, "ROUTE FAIL: " + e, e); }
                        return;
                    }
                    String txt = new String(payload, StandardCharsets.UTF_8);
                    if (payload.length > 512) { Log.i(T, (SimWatch.big("watch").equals(txt) ? "DATA_W2P_BIG_OK" : "DATA_W2P_BIG_FAIL") + " plain=" + payload.length + "B reassembled, compression=" + c.compressionEnabled()); return; }
                    Log.i(T, (SimWatch.W2P_TEXT.equals(txt) ? "DATA_W2P_OK" : "DATA_W2P_FAIL") + " on " + svc.profile + " text=" + txt);
                }
                @Override public void onDisconnected(Exception cause) { Log.i(T, "phone link closed: " + cause); }
                @Override public void onServiceDisconnected(SapService svc, SapConnection.Session ses) {
                    Log.i(T, "SVC_DISCONNECTED " + svc.profile + " role=" + (svc.role == SapProtocol.ROLE_CONSUMER ? "consumer" : "provider") + " session=" + ses.sessionId);
                }
            });
            c.exchangePeerDescription();
            Log.i(T, "PHONE flavour=" + c.peerFlavour() + " peer version=" + c.peerVersion() + " negotiated=" + c.negotiatedVersion() + " authMode=" + c.peerAuthMode() + " needsAuth=" + c.needsAuth());
            if (c.needsAuth()) {
                Log.i(T, "PHONE WSM remote identity=" + c.wsmRemoteIdentity() + " local=" + c.wsmLocalIdentity());
                // as the app: Samsung's library in the isolated process (bundled here, so no descriptor)
                WsmCrypto crypto = JAVA_WSM
                    ? new JavaWsmCrypto(c.wsmRemoteIdentity(), c.wsmLocalIdentity())
                    : new RemoteWsmCrypto(this, null, c.wsmRemoteIdentity(), c.wsmLocalIdentity(), null, c.authProtocolVersion());
                c.authenticate(crypto);
                Log.i(T, "PHONE_CONFIRM=" + crypto.confirmCode());
            }
            c.start();
        } catch (Throwable e) { Log.e(T, "PHONE FAIL: " + e, e); }
    }
}
