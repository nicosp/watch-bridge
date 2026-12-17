package io.github.nicosp.watchbridge.services;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.json.JSONObject;

/**
 * SAP File Transfer (/system/filetransfer) as Samsung's Accessory Service does it
 * (spec: docs/services/filetransfer/SAFT-WIRE.md). One engine per SAFT connection; it plays the
 * sender role (SAFT provider: we opened the connection) and/or the receiver role (consumer).
 *
 * ch 100: flat UTF-8 JSON keyed by "msgId" (plain send). ch 101: [0x01][file bytes].
 * Sender: setup-req -> wait setup-rsp (10 s) -> chunks of 32767 every 180 ms -> answer complete-req.
 * Receiver: setup-req -> app decides -> setup-rsp -> append -> progress every 5 chunks ->
 *           complete-req when bytes == fileSize. No window, acks, resume, checksum.
 * After setup, every message is matched by fileName.
 */
public final class Saft {
    public static final String SETUP_REQ = "filetransfer-setup-req", SETUP_RSP = "filetransfer-setup-rsp",
        PROGRESS = "filetransfer-receive-progress", COMPLETE_REQ = "filetransfer-complete-req", COMPLETE_RSP = "filetransfer-complete-rsp",
        CANCEL_REQ = "filetransfer-cancel-req", CANCEL_RSP = "filetransfer-cancel-rsp",
        ALIVE_REQ = "filetransfer-appalive-req", ALIVE_RSP = "filetransfer-appalive-rsp";
    /** FileTransferUtil reason codes. */
    public static final int R_NONE = -1, R_CHANNEL_IO = 1, R_FILE_IO = 2, R_INVALID = 3, R_TIMEOUT = 4, R_CONNECTION_LOST = 5,
        R_NOT_FOUND = 6, R_PROVIDER_BUSY = 7, R_PEER_BUSY = 8, R_USER_CANCEL = 9, R_SPACE = 11, R_USER_LOCKED = 14;
    public static final int CHUNK_BT = 32767, CHUNK_WIFI = 61608;

    public int chunk = CHUNK_BT; public long pacingMs = 180, setupTimeoutMs = 10_000, completeTimeoutMs = 10_000, watchdogMs = 300_000;


    /** A transport's sender settings, as Samsung's FileTransferUtil picks them by transport type. */
    public static final class Settings {
        public final int chunk; public final long pacingMs, answerTimeoutMs;
        public Settings(int chunk, long pacingMs, long answerTimeoutMs) { this.chunk = chunk; this.pacingMs = pacingMs; this.answerTimeoutMs = answerTimeoutMs; }
        /** Bluetooth: 32767-byte chunks every 180 ms, 10 s for the setup and completion answers. */
        public static final Settings BLUETOOTH = new Settings(CHUNK_BT, 180, 10_000);
        /** Wi-Fi Direct (transport 1): 61608-byte chunks every 20 ms, 30 s (docs/re/WIFI-DIRECT.md §5). */
        public static final Settings WIFI = new Settings(CHUNK_WIFI, 20, 30_000);
    }
    public Saft with(Settings s) { chunk = s.chunk; pacingMs = s.pacingMs; setupTimeoutMs = s.answerTimeoutMs; completeTimeoutMs = s.answerTimeoutMs; return this; }

    // ------------------------------------------------------------------ codec
    public static byte[] setupReq(int transId, String name, String path, long size, String peerId, String containerId, long accId) {
        return u("{\"msgId\":\"" + SETUP_REQ + "\",\"transId\":" + transId + ",\"fileName\":" + q(name) + ",\"filePath\":" + q(path)
            + ",\"fileSize\":" + size + ",\"peerId\":" + q(peerId) + ",\"containerId\":" + q(containerId) + ",\"accId\":" + accId + "}");
    }
    public static byte[] rsp(String msgId, boolean ok, int reason, String name) {
        return u("{\"msgId\":\"" + msgId + "\",\"result\":" + (ok ? 0 : 1) + ",\"reason\":" + reason + ",\"fileName\":" + q(name) + "}");
    }
    public static byte[] progress(long bytes) { return u("{\"msgId\":\"" + PROGRESS + "\",\"progress\":" + bytes + "}"); }
    public static byte[] completeReq(String name) { return u("{\"msgId\":\"" + COMPLETE_REQ + "\",\"fileName\":" + q(name) + "}"); }
    public static byte[] cancelReq(int reason, String name) { return u("{\"msgId\":\"" + CANCEL_REQ + "\",\"reason\":" + reason + ",\"fileName\":" + q(name) + "}"); }

    /** A parsed setup request (all 8 core keys are mandatory, as Samsung's parser). */
    public static final class Setup {
        public int transId; public String fileName, filePath, peerId, containerId; public long fileSize, accId;
        public static Setup parse(JSONObject o) throws Exception {
            Setup s = new Setup(); s.transId = o.getInt("transId"); s.fileName = o.getString("fileName"); s.filePath = o.getString("filePath");
            s.fileSize = o.getLong("fileSize"); s.peerId = o.getString("peerId"); s.containerId = o.getString("containerId"); s.accId = o.getLong("accId");
            return s;
        }
    }

    // ------------------------------------------------------------------ engine
    /** The two SAFT channels of this connection. */
    public interface Link {
        void ctrl(byte[] json) throws Exception; void data(byte[] frame) throws Exception;
        /** compress=false: Samsung's sendUncompressed for zip/mp3/jpeg/jpg/tar/gz/rar/7z (FTProviderImpl:525-533). */
        default void data(byte[] frame, boolean compress) throws Exception { data(frame); }
    }
    static final Set<String> NO_COMPRESS = new HashSet<>(Arrays.asList("zip", "mp3", "jpeg", "jpg", "tar", "gz", "rar", "7z"));
    public static boolean compressible(String fileName) {
        int i = fileName == null ? -1 : fileName.lastIndexOf('.');
        return i < 0 || !NO_COMPRESS.contains(fileName.substring(i + 1).toLowerCase(Locale.ROOT));
    }
    public interface Log { void log(String s); }
    /** Receiver side: the app decides where a file goes (or rejects with a reason). */
    public interface Receiver {
        /** Return a sink to accept, or null to reject; set reject[0] to the reason (default 9). */
        OutputStream onSetup(Setup s, int[] reject);
        void onReceived(Setup s, boolean ok, int reason);
        default void onProgress(Setup s, long bytes) {}
    }
    public interface SendListener { void done(boolean ok, int reason); default void progress(long bytes) {} }

    private final Link link; private final Receiver receiver; private final Log log;
    public Saft(Link link, Receiver receiver, Log log) { this.link = link; this.receiver = receiver; this.log = log != null ? log : s -> {}; }

    /** Feed every message of this SAFT connection (either channel). */
    public void onMessage(byte[] m) {
        if (m == null || m.length == 0) return;
        if (m[0] == 1) { onData(m); return; }
        JSONObject o;
        try { o = new JSONObject(new String(m, StandardCharsets.UTF_8)); } catch (Exception e) { log.log("saft: not JSON (" + m.length + " bytes)"); return; }
        String id = o.optString("msgId"), name = o.optString("fileName", null);
        try {
            if (id.equalsIgnoreCase(SETUP_REQ)) onSetupReq(o);
            // Sender side: the answers belong to the one file being sent, whatever name they carry. A
            // Watch3's Gallery and Music receive into a hidden ".<name>" and answer with that name;
            // Samsung's sender (FTProviderImpl) likewise ignores it and uses its own.
            else if (id.equalsIgnoreCase(SETUP_RSP)) {
                Job j = sending;
                if (j != null) {
                    if (!eq(name, j.name)) log.log("saft: setup answer names " + name + " for " + j.name + " (taken: one file at a time)");
                    j.result = o.optInt("result", 1); j.reason = o.optInt("reason", R_NONE); j.setupDone.countDown();
                }
            }
            else if (id.equalsIgnoreCase(PROGRESS)) { Job j = sending; if (j != null) j.listener.progress(o.optLong("progress")); }
            else if (id.equalsIgnoreCase(COMPLETE_REQ)) {
                Job j = sending; boolean ok = j != null && j.sentAll;
                link.ctrl(rsp(COMPLETE_RSP, ok, ok ? R_NONE : R_INVALID, j != null ? j.name : name));
                if (ok) j.completed.countDown();
            } else if (id.equalsIgnoreCase(COMPLETE_RSP)) { In r = receiving; if (r != null && eq(name, r.s.fileName)) finishReceive(r, true, R_NONE); }
            else if (id.equalsIgnoreCase(CANCEL_REQ)) {
                int reason = o.optInt("reason", R_USER_CANCEL);
                Job j = sending; In r = receiving;
                if (r != null && eq(name, r.s.fileName)) { link.ctrl(rsp(CANCEL_RSP, true, reason, name)); finishReceive(r, false, reason); }
                else if (j != null) { link.ctrl(rsp(CANCEL_RSP, true, reason, j.name)); j.cancelReason = reason; j.setupDone.countDown(); j.completed.countDown(); }
                else log.log("saft: cancel for unknown file " + name);   // Samsung: ignored unless the name matches
            } else if (id.equalsIgnoreCase(ALIVE_REQ)) link.ctrl(rsp(ALIVE_RSP, true, R_NONE, name));
            // cancel-rsp, appalive-rsp and anything else: nothing to do
        } catch (Exception e) { log.log("saft " + id + ": " + e); }
    }

    // ---- receiver
    private final class In { final Setup s; final OutputStream out; long got; int chunks; boolean completeSent, done; final long startMs = System.currentTimeMillis(); long lastData = startMs; In(Setup s, OutputStream o) { this.s = s; out = o; } }
    private volatile In receiving;

    private void onSetupReq(JSONObject o) throws Exception {
        String name = o.optString("fileName", "");
        if (receiving != null) { link.ctrl(rsp(SETUP_RSP, false, R_PEER_BUSY, name)); return; }      // one at a time
        Setup s;
        try { s = Setup.parse(o); } catch (Exception e) { link.ctrl(rsp(SETUP_RSP, false, R_INVALID, name)); return; }
        if (s.fileSize <= 0) { link.ctrl(rsp(SETUP_RSP, false, R_INVALID, name)); return; }
        int[] reject = { R_USER_CANCEL };
        OutputStream out = receiver == null ? null : receiver.onSetup(s, reject);
        if (out == null) { link.ctrl(rsp(SETUP_RSP, false, reject[0], name)); log.log("saft: rejected " + name + " reason " + reject[0]); return; }
        In r = new In(s, out); receiving = r;
        try { link.ctrl(rsp(SETUP_RSP, true, R_NONE, name)); }
        catch (Exception e) { finishReceive(r, false, R_CHANNEL_IO); throw e; }   // don't stay "busy" forever
        startWatchdog(r);
        log.log("saft: receiving " + name + " (" + s.fileSize + " bytes)");
    }
    private void onData(byte[] m) {
        In r = receiving;
        if (r == null || r.completeSent) { log.log("saft: data without an accepted transfer, dropped"); return; }   // as Samsung
        r.lastData = System.currentTimeMillis();
        try {
            r.got += m.length - 1;
            if (r.got > r.s.fileSize) { log.log("saft: more data than fileSize, aborting"); link.ctrl(cancelReq(R_FILE_IO, r.s.fileName)); finishReceive(r, false, R_FILE_IO); return; }
            r.out.write(m, 1, m.length - 1);
            r.chunks++;
            if (r.got == r.s.fileSize) {
                r.out.close();
                link.ctrl(progress(r.got)); link.ctrl(completeReq(r.s.fileName)); r.completeSent = true;
                final In rr = r;
                timer(completeTimeoutMs, () -> { if (receiving == rr) finishReceive(rr, true, R_NONE); });   // all bytes are here: success
            } else if (r.chunks % 5 == 0) { link.ctrl(progress(r.got)); if (receiver != null) receiver.onProgress(r.s, r.got); }
        } catch (Exception e) {
            log.log("saft: write " + e);
            try { link.ctrl(cancelReq(R_FILE_IO, r.s.fileName)); } catch (Exception ignored) {}
            finishReceive(r, false, R_FILE_IO);
        }
    }
    private synchronized void finishReceive(In r, boolean ok, int reason) {
        if (r.done) return; r.done = true;
        if (receiving == r) receiving = null;
        try { r.out.close(); } catch (Exception ignored) {}
        log.log("saft: " + (ok ? "received " : "failed (reason " + reason + ") ") + r.s.fileName + ": " + rate(r.got, r.startMs));
        if (receiver != null) receiver.onReceived(r.s, ok, reason);
    }
    private void startWatchdog(In r) {
        Thread t = new Thread(() -> {
            while (receiving == r && !r.completeSent) {
                try { Thread.sleep(Math.min(1000, watchdogMs)); } catch (InterruptedException e) { return; }
                if (receiving == r && !r.completeSent && System.currentTimeMillis() - r.lastData > watchdogMs) {
                    log.log("saft: no data for " + watchdogMs + " ms, cancelling");
                    try { link.ctrl(cancelReq(R_USER_CANCEL, r.s.fileName)); } catch (Exception ignored) {}
                    finishReceive(r, false, R_TIMEOUT); return;
                }
            }
        }, "saft-watchdog"); t.setDaemon(true); t.start();
    }

    // ---- sender (one file at a time, FIFO)
    private static final class Job {
        final String name, path, peerId, containerId; final long size, accId; final InputStream in; final SendListener listener; final int transId;
        final CountDownLatch setupDone = new CountDownLatch(1), completed = new CountDownLatch(1);
        volatile int result = -1, reason = R_NONE, cancelReason = 0; volatile boolean sentAll;
        Job(String n, String p, InputStream in, long size, String peer, String cont, long acc, SendListener l) {
            name = n; path = p; this.in = in; this.size = size; peerId = peer; containerId = cont; accId = acc; listener = l;
            transId = new Random().nextInt();
        }
    }
    private final LinkedBlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private volatile Job sending; private volatile boolean closed; private Thread worker;

    /** Queue a file for the watch. peerId = the watch's agent id for the target app service, containerId = ours. */
    public synchronized void send(String fileName, String filePath, InputStream in, long size, String peerId, String containerId, long accId, SendListener l) {
        if (size <= 0) { l.done(false, R_INVALID); return; }                    // Samsung refuses empty files
        if (closed) { l.done(false, R_CONNECTION_LOST); return; }            // engine already shut down
        queue.add(new Job(fileName, filePath, in, size, peerId, containerId, accId, l));
        if (worker == null) { worker = new Thread(this::sendLoop, "saft-send"); worker.setDaemon(true); worker.start(); }
    }
    /** Cancel the file being sent (user cancel, reason 9). */
    public void cancelSend() {
        Job j = sending; if (j == null) return;
        j.cancelReason = R_USER_CANCEL;
        try { link.ctrl(cancelReq(R_USER_CANCEL, j.name)); } catch (Exception ignored) {}
        j.setupDone.countDown(); j.completed.countDown();
    }
    /** "N bytes in T s (R KiB/s)", to compare links. */
    static String rate(long bytes, long startMs) {
        long ms = Math.max(1, System.currentTimeMillis() - startMs);
        return bytes + " bytes in " + String.format(Locale.ROOT, "%.1f s (%d KiB/s)", ms / 1000.0, bytes * 1000 / ms / 1024);
    }

    public boolean busy() { return sending != null || !queue.isEmpty() || receiving != null; }

    private void sendLoop() {
        while (!closed) {
            Job j;
            try { j = queue.poll(60, TimeUnit.SECONDS); } catch (InterruptedException e) { return; }
            if (j == null) { synchronized (this) { if (queue.isEmpty()) { worker = null; return; } } continue; }
            sending = j; int[] out = { R_NONE }; boolean ok = false; long t0 = System.currentTimeMillis();
            try { ok = sendOne(j, out); } catch (Exception e) { log.log("saft send " + j.name + ": " + e); out[0] = R_CHANNEL_IO; }
            finally { sending = null; try { j.in.close(); } catch (Exception ignored) {} }
            log.log("saft: " + (ok ? "sent " : "failed (reason " + out[0] + ") ") + j.name + ": " + (ok ? rate(j.size, t0) : "after " + (System.currentTimeMillis() - t0) + " ms"));
            j.listener.done(ok, ok ? R_NONE : out[0]);
        }
    }
    private boolean sendOne(Job j, int[] reason) throws Exception {
        link.ctrl(setupReq(j.transId, j.name, j.path, j.size, j.peerId, j.containerId, j.accId));
        if (!j.setupDone.await(setupTimeoutMs, TimeUnit.MILLISECONDS)) {
            link.ctrl(cancelReq(R_TIMEOUT, j.name)); reason[0] = R_TIMEOUT; log.log("saft: no setup response for " + j.name); return false;
        }
        if (j.cancelReason != 0) { reason[0] = j.cancelReason; return false; }
        if (j.result != 0) { reason[0] = j.reason; log.log("saft: watch refused " + j.name + " reason " + j.reason); return false; }
        byte[] buf = new byte[1 + chunk]; long sent = 0;
        while (sent < j.size) {
            if (j.cancelReason != 0 || closed) { reason[0] = closed ? R_CONNECTION_LOST : j.cancelReason; return false; }
            int want = (int) Math.min(chunk, j.size - sent), n = 0;
            while (n < want) { int r = j.in.read(buf, 1 + n, want - n); if (r < 0) break; n += r; }
            if (n <= 0) { link.ctrl(cancelReq(R_FILE_IO, j.name)); reason[0] = R_FILE_IO; return false; }   // file shorter than announced
            buf[0] = 1;
            if (sent + n >= j.size) j.sentAll = true;                         // before the last chunk: its complete-req may arrive at once
            link.data(n == chunk ? buf.clone() : Arrays.copyOf(buf, 1 + n), compressible(j.name));
            sent += n;
            if (sent < j.size && pacingMs > 0) Thread.sleep(pacingMs);
        }
        if (!j.completed.await(Math.max(completeTimeoutMs, 30_000), TimeUnit.MILLISECONDS)) { reason[0] = R_TIMEOUT; return false; }
        if (j.cancelReason != 0) { reason[0] = j.cancelReason; return false; }
        return true;
    }

    /** SAFT connection closed: as Samsung, a receiver that already sent complete-req counts it as received. */
    public void linkLost() {
        closed = true;
        Job j = sending; if (j != null) { j.cancelReason = R_CONNECTION_LOST; j.setupDone.countDown(); j.completed.countDown(); }
        Job q; while ((q = queue.poll()) != null) q.listener.done(false, R_CONNECTION_LOST);   // each exactly once
        In r = receiving; if (r != null) finishReceive(r, r.completeSent, r.completeSent ? R_NONE : R_CONNECTION_LOST);
    }

    private static void timer(long ms, Runnable r) { Thread t = new Thread(() -> { try { Thread.sleep(ms); } catch (InterruptedException e) { return; } r.run(); }, "saft-timer"); t.setDaemon(true); t.start(); }
    /**
     * Free bytes where {@code target} will be written, creating its folder. Measures the folder: a
     * file that doesn't exist yet reports 0, which once refused every file from a real watch.
     */
    public static long freeBytesFor(File target) {
        File dir = target.getAbsoluteFile().getParentFile();
        if (dir == null) return target.getAbsoluteFile().getUsableSpace();
        dir.mkdirs();
        return dir.getUsableSpace();
    }

    private static boolean eq(String a, String b) { return a != null && a.equals(b); }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String q(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
