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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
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

    /** A link to the watch and its two SAFT engines. */
    private static final class Link {
        final WatchLink w; Saft sender, receiver;
        Link(WatchLink w) { this.w = w; }
        SapConnection c() { return w.sap(); }
        void lost() { if (sender != null) sender.linkLost(); if (receiver != null) receiver.linkLost(); sender = null; receiver = null; }
    }
    /** The links up now, most preferred first. */
    private static final List<Link> links = new CopyOnWriteArrayList<>();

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
    static void forgetName(String basename) { expectedNames.remove(basename); }
    static void expectCount(String profile, int n) { if (n > 0) expectedCount.put(profile, n); else expectedCount.remove(profile); }

    /** A link to the watch is up: its files go through here until it is lost. */
    static synchronized void linkUp(WatchLink w) {
        linkDown(w.sap());
        List<Link> l = new ArrayList<>(links); l.add(new Link(w));
        l.sort((a, b) -> Integer.compare(b.w.preference(), a.w.preference()));
        links.clear(); links.addAll(l);
    }
    /** That link is gone: its transfers end. */
    static synchronized void linkDown(SapConnection c) {
        Link l = linkOf(c); if (l == null) return;
        l.lost(); links.remove(l);
        if (links.isEmpty()) {                                         // no progress left showing
            Context ctx = WatchService.appContext();
            Transfers.end(ctx, true); Transfers.end(ctx, false);
        }
    }
    /** Every link is gone (the watch disconnected). */
    static synchronized void allDown() { for (Link l : new ArrayList<>(links)) linkDown(l.c()); }

    private static Link linkOf(SapConnection c) { for (Link l : links) if (l.c() == c) return l; return null; }

    /** Off the SAP reader thread (SAFT sends can wait for acks only the reader processes), in order. */
    private static final ExecutorService RX = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "saft-rx"); t.setDaemon(true); return t; });
    /** A message on one of our /system/filetransfer sessions, on either link. */
    static void onData(SapConnection c, SapService svc, byte[] payload) {
        Link l = linkOf(c); if (l == null) return;
        Saft e = svc.role == SapProtocol.ROLE_PROVIDER ? senderEngine(l) : receiverEngine(l);
        RX.execute(() -> e.onMessage(payload));
    }
    /** The watch closed one SAFT connection: end that engine (a new one is made on next use). */
    static synchronized void onServiceClosed(SapConnection c, SapService svc) {
        Link l = linkOf(c); if (l == null) return;
        if (svc.role == SapProtocol.ROLE_PROVIDER) { if (l.sender != null) l.sender.linkLost(); l.sender = null; }
        else { if (l.receiver != null) l.receiver.linkLost(); l.receiver = null; }
    }
    static void cancelSend() { for (Link l : links) { Saft e = l.sender; if (e != null) e.cancelSend(); } }

    private static synchronized Saft senderEngine(Link l) {
        if (l.sender == null) l.sender = engine(l, l.c().service(P_FT, SapProtocol.ROLE_PROVIDER), null);
        return l.sender;
    }
    private static synchronized Saft receiverEngine(Link l) {
        if (l.receiver == null) l.receiver = engine(l, l.c().service(P_FT, SapProtocol.ROLE_CONSUMER), new Router(l.c()));
        return l.receiver;
    }
    private static Saft engine(Link l, SapService svc, Saft.Receiver r) {
        SapConnection c = l.c();
        return new Saft(new Saft.Link() {
            public void ctrl(byte[] j) throws Exception { c.send(svc, 100, j); }
            public void data(byte[] f) throws Exception { c.send(svc, 101, f); }          // direct + blocking: back-pressure
            public void data(byte[] f, boolean compress) throws Exception { c.send(svc, 101, f, svc.secure, compress); }
        }, r, m -> Log.i(TAG, "[" + l.w.name() + "] " + m)).with(l.w.saftSettings());
    }

    /** The most preferred link on which the watch offers this app service; the first link if none does. */
    private static Link preferred(String appProfile) {
        for (Link l : links) if (l.c().remoteConsumer(appProfile) != null) return l;
        return links.isEmpty() ? null : links.get(0);
    }

    /**
     * Send a file to the watch for an app service (gallery transfer / music transfer), on the
     * preferred link. Opens the SAFT connection (both channels) if needed. Blocks the caller only
     * for the open.
     */
    static void send(String appProfile, File f, String filePath, Saft.SendListener l) {
        Link link = preferred(appProfile);
        if (link == null) { l.done(false, Saft.R_CONNECTION_LOST); return; }
        SapConnection c = link.c();
        try {
            SapService ft = c.service(P_FT, SapProtocol.ROLE_PROVIDER), app = c.service(appProfile);
            Integer watchAgent = c.remoteConsumer(appProfile);
            if (ft == null || app == null) throw new IllegalStateException("not registered: " + appProfile);
            c.openService(ft, 15_000);
            Saft e = senderEngine(link);
            // peerId = the watch's agent for the target app, containerId = ours (SAFT-WIRE §1.2)
            Log.i(TAG, "send " + f.getName() + " (" + f.length() + " B) for " + appProfile + " over " + link.w.name() + " as " + filePath + ": watch agent "
                    + (watchAgent == null ? "UNKNOWN" : watchAgent) + ", ours " + app.agentId);
            // Agent ids in decimal and accId 1, as a Galaxy Watch3 accepts (FINDINGS §71)
            e.send(f.getName(), filePath, new FileInputStream(f), f.length(), watchAgent == null ? "" : Integer.toString(watchAgent), Integer.toString(app.agentId), 1L, l);
        } catch (Exception ex) { Log.w(TAG, "send " + f.getName() + ": " + ex); l.done(false, Saft.R_CHANNEL_IO); }
    }

    /** Receiver: route by announcement, then by our agent id, then by file type. */
    private static final class Router implements Saft.Receiver {
        private final SapConnection conn;
        Router(SapConnection conn) { this.conn = conn; }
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
        @Override public void onProgress(Saft.Setup s, long bytes) {
            Transfers.progress(WatchService.appContext(), false, bytes);
            Object[] o = open.get(s.fileName);
            if (o != null && WatchRouter.P_HOSTMANAGER.equals(o[0])) WatchLogs.progress(bytes);
        }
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
