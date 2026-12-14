package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;
import io.github.nicosp.watchbridge.transport.SapConnection;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapService;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SAP file transfer for the app services (SAFT-WIRE.md). Two engines per watch connection:
 * the sender (our SAFT provider: we open /system/filetransfer, ch 100 + 101) and the receiver
 * (our SAFT consumer: the watch opens it). Incoming files are routed to the app service that just
 * announced them (voice memo filesize-req, gallery transfer-cnt); the setup's peerId names our
 * agent for that service, which we also check.
 */
final class SaftHub {
    private static final String TAG = "SaftHub", P_FT = "/system/filetransfer";
    /** accId: the phone's local accessory handle on Samsung; the watch's use of it is UNKNOWN. */
    static final long ACC_ID = 1;
    private static volatile SapConnection conn;
    private static volatile Saft sender, receiver;

    /** Where incoming files go: one handler per app service. */
    interface Sink {
        /** Accept this file? Return the temp file to write, or null. */
        File target(Saft.Setup s);
        void received(Saft.Setup s, File f, boolean ok, int reason);
    }
    static final Map<String, Sink> sinks = new ConcurrentHashMap<>();
    /** Announced incoming files: basename -> profile (voice memo) and a count window per profile (gallery). */
    private static final Map<String, String> expectedNames = new ConcurrentHashMap<>();
    private static final Map<String, Integer> expectedCount = new ConcurrentHashMap<>();

    static void expectName(String profile, String basename) { expectedNames.put(basename, profile); }
    static void expectCount(String profile, int n) { if (n > 0) expectedCount.put(profile, n); else expectedCount.remove(profile); }

    static synchronized void onConnected(SapConnection c) {
        if (sender != null) sender.linkLost(); if (receiver != null) receiver.linkLost();
        conn = c; sender = null; receiver = null;
    }
    static synchronized void linkLost() {
        if (sender != null) sender.linkLost(); if (receiver != null) receiver.linkLost();
        sender = null; receiver = null; conn = null;
        Context ctx = WatchService.appContext();                       // no progress left showing
        Transfers.end(ctx, true); Transfers.end(ctx, false);
    }

    /** Off the SAP reader thread (SAFT sends can wait for acks only the reader processes), in order. */
    private static final ExecutorService RX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "saft-rx"); t.setDaemon(true); return t; });
    /** A message on one of our /system/filetransfer sessions. */
    static void onData(SapService svc, byte[] payload) {
        Saft e = svc.role == SapProtocol.ROLE_PROVIDER ? senderEngine() : receiverEngine();
        if (e != null) RX.execute(() -> e.onMessage(payload));
    }
    /** The watch closed one SAFT connection: end that engine (a new one is made on next use). */
    static synchronized void onServiceClosed(SapService svc) {
        if (svc.role == SapProtocol.ROLE_PROVIDER) { if (sender != null) sender.linkLost(); sender = null; }
        else { if (receiver != null) receiver.linkLost(); receiver = null; }
    }
    static void cancelSend() { Saft e = sender; if (e != null) e.cancelSend(); }

    private static synchronized Saft senderEngine() {
        SapConnection c = conn; if (c == null) return null;
        if (sender == null) sender = engine(c, c.service(P_FT, SapProtocol.ROLE_PROVIDER), null);
        return sender;
    }
    private static synchronized Saft receiverEngine() {
        SapConnection c = conn; if (c == null) return null;
        if (receiver == null) receiver = engine(c, c.service(P_FT, SapProtocol.ROLE_CONSUMER), new Router());
        return receiver;
    }
    private static Saft engine(SapConnection c, SapService svc, Saft.Receiver r) {
        return new Saft(new Saft.Link() {
            public void ctrl(byte[] j) throws Exception { c.send(svc, 100, j); }
            public void data(byte[] f) throws Exception { c.send(svc, 101, f); }          // direct + blocking: back-pressure
            public void data(byte[] f, boolean compress) throws Exception { c.send(svc, 101, f, svc.secure, compress); }
        }, r, m -> Log.i(TAG, m));
    }

    /**
     * Send a file to the watch for an app service (gallery transfer / music transfer). Opens the
     * SAFT connection (both channels) if needed. Blocks the caller only for the open.
     */
    static void send(String appProfile, File f, String filePath, Saft.SendListener l) {
        SapConnection c = conn;
        if (c == null) { l.done(false, Saft.R_CONNECTION_LOST); return; }
        try {
            SapService ft = c.service(P_FT, SapProtocol.ROLE_PROVIDER), app = c.service(appProfile);
            Integer watchAgent = c.remoteConsumer(appProfile);
            if (ft == null || app == null) throw new IllegalStateException("not registered: " + appProfile);
            c.openService(ft, 15_000);
            Saft e = senderEngine();
            // peerId = the watch's agent for the target app, containerId = ours (SAFT-WIRE §1.2)
            Log.i(TAG, "send " + f.getName() + " (" + f.length() + " B) for " + appProfile + " as " + filePath + ": watch agent "
                    + (watchAgent == null ? "UNKNOWN" : watchAgent) + ", ours " + app.agentId);
            // Agent ids in decimal and accId 1, as a Galaxy Watch3 accepts (FINDINGS §71)
            e.send(f.getName(), filePath, new FileInputStream(f), f.length(), watchAgent == null ? "" : Integer.toString(watchAgent), Integer.toString(app.agentId), 1L, l);
        } catch (Exception ex) { Log.w(TAG, "send " + f.getName() + ": " + ex); l.done(false, Saft.R_CHANNEL_IO); }
    }

    /** Receiver: route by announcement, then by our agent id, then by file type. */
    private static final class Router implements Saft.Receiver {
        private final Map<String, Object[]> open = new ConcurrentHashMap<>();   // fileName -> {profile, File}
        @Override public OutputStream onSetup(Saft.Setup s, int[] reject) {
            String profile = route(s);
            Sink sink = profile == null ? null : sinks.get(profile);
            Context ctx = WatchService.appContext();
            if (sink == null || ctx == null || !Features.enabled(ctx, profile)) { reject[0] = Saft.R_INVALID; Log.w(TAG, "no service for incoming " + s.fileName + " (peerId " + s.peerId + ")"); return null; }
            File f = sink.target(s);
            if (f == null) { reject[0] = Saft.R_USER_CANCEL; return null; }
            long free = Saft.freeBytesFor(f);
            if (free < s.fileSize + 36_700_160L) {   // Samsung's 35 MiB margin
                reject[0] = Saft.R_SPACE; Log.w(TAG, "no room for " + s.fileName + ": " + free + " bytes free"); return null;
            }
            try {
                OutputStream o = new FileOutputStream(f); open.put(s.fileName, new Object[]{ profile, f }); Log.i(TAG, "receiving " + s.fileName + " for " + profile);
                Transfers.start(ctx, false, basename(s.fileName), 0, 0, s.fileSize);
                return o;
            }
            catch (Exception e) { reject[0] = Saft.R_FILE_IO; return null; }
        }
        @Override public void onProgress(Saft.Setup s, long bytes) { Transfers.progress(WatchService.appContext(), false, bytes); }
        @Override public void onReceived(Saft.Setup s, boolean ok, int reason) {
            Object[] o = open.remove(s.fileName); if (o == null) return;
            Transfers.end(WatchService.appContext(), false);
            String profile = (String) o[0]; File f = (File) o[1];
            expectedNames.remove(basename(s.fileName));
            Integer n = expectedCount.get(profile); if (n != null) expectCount(profile, n - 1);
            Sink sink = sinks.get(profile);
            if (!ok) f.delete();
            if (sink != null) sink.received(s, f, ok, reason);
        }
        private String route(Saft.Setup s) {
            String b = basename(s.fileName), byName = expectedNames.get(b);
            if (byName == null && s.filePath != null) byName = expectedNames.get(basename(s.filePath));
            if (byName != null) return byName;
            SapConnection c = conn;
            if (c != null) for (String p : sinks.keySet()) { SapService svc = c.service(p); if (svc != null && Integer.toString(svc.agentId).equals(s.peerId)) return p; }
            for (Map.Entry<String, Integer> e : expectedCount.entrySet()) if (e.getValue() > 0) return e.getKey();
            if (b.startsWith("SALogs") || b.startsWith("SAContact")) return WatchRouter.P_CONTACTS;   // contacts-service uploads
            String l = b.toLowerCase(Locale.ROOT);
            if (l.endsWith(".m4a") || l.endsWith(".amr")) return WatchRouter.P_VOICEMEMO;
            if (l.matches(".*\\.(jpe?g|png|gif|heic|webp|mp4)$")) return WatchRouter.P_GALLERY_RX;
            return null;
        }
    }
    static String basename(String p) { if (p == null) return ""; int i = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\')); return i >= 0 ? p.substring(i + 1) : p; }
}
