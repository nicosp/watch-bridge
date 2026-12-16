package io.github.nicosp.watchbridge.transport;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Build;
import android.util.Log;

import io.github.nicosp.watchbridge.transport.secure.CipherChannel;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;
import io.github.nicosp.watchbridge.transport.SapMessages.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Phone-side SAP link to a Tizen watch. Flow (verified vs sapd + Samsung code):
 *
 *  A. RAW phase — [u16 len][body], no SAP header, no CRC:
 *     1. watch -> peer description (type 5); phone replies type 6 (copy + strings)
 *     2. WSM auth via raw security frames [type][authType][AuthPacket]:
 *        v2 (peer version >= 773): phone sends INIT(0x20) first; v1: watch sends REQUEST.
 *        authType==1 on the watch's REQUEST = role switch (phone becomes server).
 *  B. FRAMED phase — reconfigure: CRC iff version==513||clMode==1; 1-byte length
 *     iff version>=1025 && CSDU<=256. Every frame = [2B SAP header][body].
 *     - session 0x3FF: control msgs (service connection request/response/terminate)
 *     - capability discovery: profile /System/Reserved/ServiceCapabilityDiscovery,
 *       agent 0xFFFF, channel 255, QoS restricted — both sides query & answer.
 *     - the WATCH opens connections to our provider services; we accept.
 *     - data body per QoS: reliable [u16 seq][u8 frag][msg] (+ BlockAck),
 *       reliability-disable [u8 frag][msg], others [msg].
 *     - service msg = [flags][data]; flags 0x04 => data AppCipher-encrypted
 *       with (providerAgentId, consumerAgentId) of that connection.
 * SapConnection never references the JNI blob; crypto is injected via WsmCrypto.
 */
public class SapConnection {
    private static final String T = "SAP";

    public interface Listener {
        void onServiceConnected(SapService svc, Session s);
        void onData(SapService svc, Session s, byte[] payload);
        void onDisconnected(Exception cause);
        /** One service connection was closed (the watch terminated it, or our open failed). */
        default void onServiceDisconnected(SapService svc, Session s) {}
    }

    public static final class Session {
        public final int sessionId, channelId, qos; public final SapService service;
        public final int providerAgentId, consumerAgentId;
        volatile boolean active; CipherChannel cipher; int outSeq = SapProtocol.STARTING_SEQ;
        SapFragments.Reassembler reassembler;           // created on first data
        final SapReliability.Receiver rx = new SapReliability.Receiver();
        final SapReliability.Sender tx = new SapReliability.Sender();
        ScheduledFuture<?> rxTimer, txTimer;
        Session(int sid, int ch, int qos, SapService svc, int prov, int cons) {
            sessionId = sid; channelId = ch; this.qos = qos; service = svc; providerAgentId = prov; consumerAgentId = cons;
        }
    }

    private final String watchAddr, phoneAddr;
    private final List<SapService> services;
    private final SapService capProvider = SapService.capability(SapProtocol.ROLE_PROVIDER);
    private final SapService capConsumer = SapService.capability(SapProtocol.ROLE_CONSUMER);
    private final Map<Integer, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Integer> remoteProviders = new ConcurrentHashMap<>(); // profile -> watch componentId
    private final Map<String, Integer> remoteConsumers = new ConcurrentHashMap<>(); // profile -> watch consumer componentId
    // profile -> the watch's service profile version, (major << 8) | minor (Samsung's getProfileVersion()).
    // Some providers change messages by it (e.g. gallery manual send needs >= 3.0).
    private final Map<String, Integer> remoteProviderVersions = new ConcurrentHashMap<>(), remoteConsumerVersions = new ConcurrentHashMap<>();
    private final CountDownLatch discovered = new CountDownLatch(1);
    /** Phone-initiated connections waiting for the watch's response, by profile. */
    private final Map<String, CompletableFuture<Session>> opening = new ConcurrentHashMap<>();
    private final Map<String, List<Integer>> openSids = new ConcurrentHashMap<>();
    /** Pending opens per profile AND role (the two SAFT services share a profile). */
    private static String openKey(SapService s) { return s.profile + "#" + s.role; }
    public static final long OPEN_TIMEOUT_MS = 8000;
    private BluetoothSocket socket;
    private InputStream in;
    private OutputStream out;
    private WsmCrypto wsm;
    private Listener listener;
    private volatile boolean running;

    private PeerHandshake.Result peer;
    private boolean weOpened;          // phone opened the RFCOMM link -> may speak first
    private byte[] pendingRaw;         // frame read during the handshake, owed to auth
    private boolean compression;       // negotiated in the peer description
    private int peerVersion = SapProtocol.PHONE_PROTOCOL_VERSION, peerAuthMode = SapProtocol.AUTH_MODE_SECURE;
    private int version = SapProtocol.PHONE_PROTOCOL_VERSION, clMode = SapProtocol.PHONE_CL_MODE, tlMode = SapProtocol.PHONE_TL_MODE;   // negotiated
    private int forceAuthMode = -1, peerAuthOff = -1, lengthOverride = -1;
    private int lenSize = 2; private boolean crc = false;   // RAW phase defaults

    public SapConnection(String watchAddr, String phoneAddr, List<SapService> services) {
        this.watchAddr = watchAddr; this.phoneAddr = phoneAddr; this.services = services;
    }
    /** Backwards-compatible: default service set. */
    public SapConnection(String watchAddr, String phoneAddr) { this(watchAddr, phoneAddr, SapService.defaults()); }

    public void setListener(Listener l) { this.listener = l; }
    /** Capture overrides (CaptureConfig). -1 = auto. peerVerOffset is unused now
     *  (the peer description is parsed structurally). */
    public void setGated(int forceAuthMode, int peerVerOffset, int peerAuthOffset) {
        this.forceAuthMode = forceAuthMode; this.peerAuthOff = peerAuthOffset;
    }
    public void setLengthSizeOverride(int n) { this.lengthOverride = n; }
    /** The manufacturer in the phone's peer description; null: this phone's (Build.MANUFACTURER). */
    public void setManufacturer(String m) { this.manufacturer = m; }
    private volatile String manufacturer;

    // ---------------------------------------------------------------- link setup
    /** Phone connects OUT to the watch ("nudge" service). */
    public void connect(BluetoothDevice watch) throws Exception {
        attach(watch.createRfcommSocketToServiceRecord(SapProtocol.SAP_RFCOMM_UUID), true);
    }
    /** Use a socket the watch opened to our SAP_DATA_UUID listener (or connect it). */
    public void attach(BluetoothSocket s, boolean needsConnect) throws Exception {
        socket = s; weOpened = needsConnect;
        if (needsConnect) connectTimed(s);
        in = socket.getInputStream(); out = socket.getOutputStream();
        Log.i(T, "RFCOMM link up with " + watchAddr);
    }

    /** Longest wait for the phone's connect to the watch. A connect normally ends within a few
     *  seconds, connected or failed; it took 2.5 s on the test phone. */
    static final long CONNECT_TIMEOUT_MS = 30_000;
    /**
     * socket.connect(), given up after CONNECT_TIMEOUT_MS. Android's Bluetooth stack can leave it
     * waiting for ever: after an app update, a connect made while the old process's link to the
     * watch was still closing was refused inside the stack ("RFCOMM_CreateConnection already
     * opened") and never reported, success or failure, so the app stayed disconnected until
     * restarted. Closing the socket from another thread ends the wait with an IOException.
     */
    private void connectTimed(BluetoothSocket s) throws IOException {
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> watchdog = timers.schedule(() -> {
            timedOut.set(true);
            Log.w(T, "connect to " + watchAddr + " still waiting after " + CONNECT_TIMEOUT_MS + " ms: giving up");
            try { s.close(); } catch (IOException ignored) {}
        }, CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        try { s.connect(); }
        catch (IOException e) { if (timedOut.get()) throw new IOException("connect timed out after " + CONNECT_TIMEOUT_MS + " ms", e); throw e; }
        finally { watchdog.cancel(false); }
    }

    /** Run over arbitrary streams (tests / simulated watch over a local socket). */
    public void attachStreams(InputStream in, OutputStream out) { this.in = in; this.out = out; }
    /** Tests: as attachStreams, but behave as if the phone opened the link. */
    public void attachStreams(InputStream in, OutputStream out, boolean weOpened) { attachStreams(in, out); this.weOpened = weOpened; }

    // ------------------------------------------------------------- A. RAW phase
    /** Optional raw-frame recorder (diagnostics): every frame in both directions, as on the wire. */
    public interface FrameTap { void frame(boolean outgoing, byte[] frame); }
    private volatile FrameTap tap;
    public void setFrameTap(FrameTap t) { tap = t; }
    /**
     * Optional message counter (diagnostics): once per whole message in each direction, after
     * reassembly or before splitting, with its size. error is null on success; for a send that
     * failed, or an incoming message dropped as corrupt, it says why. Never sees the contents.
     */
    public interface MessageTap { void message(String profile, boolean outgoing, int bytes, String error); }
    private volatile MessageTap messageTap;
    public void setMessageTap(MessageTap t) { messageTap = t; }
    private void tapMessage(String profile, boolean out, int bytes, String error) {
        MessageTap t = messageTap; if (t != null) try { t.message(profile, out, bytes, error); } catch (Throwable ignored) {}
    }
    private byte[] tapIn(byte[] f) { FrameTap t = tap; if (t != null && f != null) try { t.frame(false, f); } catch (Throwable ignored) {} return f; }
    private void tapOut(byte[] f) { FrameTap t = tap; if (t != null && f != null) try { t.frame(true, f); } catch (Throwable ignored) {} }

    private byte[] readRaw() throws Exception {
        if (pendingRaw != null) { byte[] f = pendingRaw; pendingRaw = null; return f; }
        return tapIn(SapFrame.read(in, 2, false));
    }
    /** Raw read with a timeout (null on timeout), by polling available(). */
    private byte[] readRawTimed(long ms) throws IOException {
        if (ms <= 0) return tapIn(SapFrame.read(in, 2, false));
        long end = System.currentTimeMillis() + ms;
        while (in.available() <= 0) {
            if (System.currentTimeMillis() >= end) return null;
            try { Thread.sleep(20); } catch (InterruptedException e) { throw new InterruptedIOException(); }
        }
        return tapIn(SapFrame.read(in, 2, false));
    }
    private void writeRaw(byte[] b) throws Exception { tapOut(b); synchronized (this) { SapFrame.write(out, b, 2, false); } }

    /** Peer-description handshake for every watch generation (see PeerHandshake).
     *  Throws PeerHandshake.Rejected (with .permanent) when the watch can't be served. */
    public void exchangePeerDescription() throws Exception {
        String mfr = manufacturer != null ? manufacturer : Build.MANUFACTURER == null ? "generic" : Build.MANUFACTURER;
        String id = localUniqueId();
        PeerHandshake hs = new PeerHandshake("WatchBridge", mfr, "WatchBridge", id, phoneAddr, services.size() + 2)
                .setLog(m -> Log.i(T, m));
        peer = hs.run(new PeerHandshake.Link() {
            @Override public byte[] read(long ms) throws IOException { return readRawTimed(ms); }
            @Override public void write(byte[] f) throws IOException {
                tapOut(f); synchronized (SapConnection.this) { SapFrame.write(out, f, 2, false); }
            }
        }, weOpened);
        pendingRaw = peer.pending;
        peer.localServiceCount = services.size() + 2;                   // as sent in our peer description
        compression = peer.compression == 1;
        peerVersion = peer.peerVersion; version = peer.version; clMode = peer.clMode; tlMode = peer.tlMode;
        int am = forceAuthMode >= 0 ? forceAuthMode : peer.authMode;
        peerAuthMode = am;
        Log.i(T, "peer: " + peer + (forceAuthMode >= 0 ? " (authMode override " + am + ")" : ""));
    }

    public boolean needsAuth() { return !SapProtocol.skipAuth(version, peerAuthMode); }
    /** WSM protocol version the blob must use (Common.set_protocol_version). */
    public int authProtocolVersion() { return SapVersion.authProtocol(version); }

    private static final int SEC_REQUEST = 0x10, SEC_RESPONSE = 0x11, SEC_CONFIRM = 0x12, SEC_INIT = 0x20;

    /** Fresh WSM handshake over raw security frames. Handles v1/v2 and role switch. */
    public void authenticate(WsmCrypto crypto) throws Exception {
        this.wsm = crypto;
        if (authProtocolVersion() == 2)
            writeRaw(SapMessages.securityFrame(SEC_INIT, 0, crypto.commitment()));
        byte[] f = readRaw();
        if (SapMessages.securityAuthType(f) == 1) {                       // role switch
            Log.i(T, "watch requested role switch -> phone becomes server");
            crypto.switchToServer();
            writeRaw(SapMessages.securityFrame(SEC_REQUEST, 0, crypto.serverClientChallenge(SapMessages.securityPayload(f))));
            byte[] resp = readRaw();
            writeRaw(SapMessages.securityFrame(SEC_CONFIRM, 0, crypto.serverClientResponse(SapMessages.securityPayload(resp))));
        } else {
            writeRaw(SapMessages.securityFrame(SEC_RESPONSE, 0, crypto.serverChallenge(SapMessages.securityPayload(f))));
            byte[] conf = readRaw();
            crypto.verifyResponse(SapMessages.securityPayload(conf));
        }
        Log.i(T, "WSM auth complete (v" + authProtocolVersion() + ", confirm=" + crypto.confirmCode() + ")");
    }

    public byte[] exportSessionKey() throws Exception { return wsm == null ? null : wsm.exportSessionKey(); }

    // ---------------------------------------------------------- B. FRAMED phase
    /** Reconfigure framing, start the reader, kick off capability discovery. */
    public void start() throws Exception {
        crc = SapProtocol.crcEnabled(version, clMode);
        // watches never exchange CSDU (65531) -> 2-byte lengths
        lenSize = lengthOverride > 0 ? lengthOverride
                : SapProtocol.lengthSize(version, peer == null ? SapProtocol.PHONE_CSDU : peer.csdu);
        Log.i(T, "framed phase: crc=" + crc + " lengthSize=" + lenSize);
        running = true;
        // The reserved session must exist before the reader runs: a watch can send its
        // capability query in the same instant the framed phase starts, and a frame on a
        // session we don't know yet is dropped ("data on unknown session 1020").
        Session cap = SapVersion.reservedCapabilitySession(version) ? registerReservedCapability() : null;
        Thread r = new Thread(this::readerLoop, "sap-reader-" + watchAddr);
        r.setDaemon(true); r.start();
        if (cap != null) startReservedCapability(cap);
        else requestCapabilityConnection();
    }

    private final ScheduledExecutorService timers =
        Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "sap-timers"); t.setDaemon(true); return t; });
    private static final long SEND_WINDOW_WAIT_MS = 30_000;

    /** Link-level failure (e.g. retries exhausted): close and tell the listener once. */
    private void failLink(Exception why) {
        if (!running) return;
        running = false;
        Log.w(T, "link failed: " + why.getMessage());
        try { close(); } catch (Exception ignored) {}
        notifyDisconnected(why);
    }
    private final AtomicBoolean disconnectNotified = new AtomicBoolean();
    /** onDisconnected exactly once per connection (failLink and the reader both end up here). */
    private void notifyDisconnected(Exception why) { if (disconnectNotified.compareAndSet(false, true) && listener != null) listener.onDisconnected(why); }
    /** Drop a session for good: stop its retransmissions and timers, tell the app. */
    private void closeSession(Session s, boolean notify) {
        sessions.remove(s.sessionId, s);
        s.active = false;
        s.tx.fail();
        if (s.txTimer != null) s.txTimer.cancel(false);
        if (s.rxTimer != null) s.rxTimer.cancel(false);
        if (notify && listener != null && s.service != capProvider && s.service != capConsumer)
            try { listener.onServiceDisconnected(s.service, s); } catch (Exception e) { Log.w(T, "onServiceDisconnected: " + e); }
    }

    // ---- receive side of reliable sessions
    private void applyRx(Session s, SapReliability.RxResult r) throws Exception {
        if (r.control != null) sendControl(s.sessionId, r.control);
        synchronized (s.rx) {
            if (r.cancelTimers || r.armAckTimer || r.armNakTimer) { if (s.rxTimer != null) s.rxTimer.cancel(false); s.rxTimer = null; }
            if (r.armAckTimer || r.armNakTimer) {
                final boolean nak = r.armNakTimer;
                s.rxTimer = timers.schedule(() -> {
                    try {
                        SapReliability.RxResult t;
                        synchronized (s.rx) { s.rxTimer = null; t = nak ? s.rx.onNakTimer() : s.rx.onAckTimer(); }
                        if (t.gaveUp) Log.w(T, "gave up waiting for missing frames on session " + s.sessionId);
                        applyRx(s, t);
                    } catch (Exception e) { Log.w(T, "rx timer: " + e); }
                }, nak ? SapReliability.RX_NAK_RETRY_MS : SapReliability.RX_ACK_DELAY_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    // ---- send side of reliable sessions
    private void armTx(Session s) {
        synchronized (s.tx) {
            if (s.txTimer != null) s.txTimer.cancel(false);
            s.txTimer = s.tx.empty() ? null : timers.schedule(() -> {
                try {
                    List<byte[]> again = s.tx.onTimeout();
                    Log.w(T, "no ack on session " + s.sessionId + " for " + SapReliability.TX_ACK_TIMEOUT_MS + " ms; resending " + again.size());
                    for (byte[] b : again) sendData(s.sessionId, b);
                    armTx(s);
                } catch (Exception e) { failLink(e); }
            }, SapReliability.TX_ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void handleTransportControl(int sid, byte[] body) {
        Session s = sessions.get(sid);
        SapReliability.Control c = SapReliability.parseControl(body);
        if (s == null || c == null) { Log.d(T, "ignored control frame on session " + sid); return; }
        try {
            if (c.type == 2) {
                List<byte[]> again = s.tx.onNak(c.ranges);
                Log.i(T, "watch NAK on session " + sid + ": resending " + again.size());
                for (byte[] b : again) sendData(sid, b);
            } else s.tx.onAck(c.ackSeq);
            armTx(s);
        } catch (Exception e) { failLink(e); }
    }

    private void readerLoop() {
        try {
            while (running) {
                byte[] p = tapIn(SapFrame.read(in, lenSize, crc));
                int frameType = SapFrame.headerFrameType(p), sid = SapFrame.headerSessionId(p);
                byte[] body = Arrays.copyOfRange(p, SapProtocol.HEADER_LENGTH, p.length);
                if (frameType == SapProtocol.FRAME_CONTROL) {
                    handleTransportControl(sid, body);
                } else if (sid == SapProtocol.DEFAULT_SESSION) {
                    handleControlMessage(body);
                } else {
                    handleSessionData(sid, body);
                }
            }
        } catch (Exception e) {
            running = false;
            Log.w(T, "reader stopped: " + e);
            notifyDisconnected(e);
        }
    }

    // ----------------------------------------------------------- control session
    private void handleControlMessage(byte[] m) throws Exception {
        switch (m[0] & 0xFF) {
            case SapProtocol.MSG_SERVICE_CONN_CREATE_REQ: onConnRequest(ConnRequest.parse(m)); break;
            case SapProtocol.MSG_SERVICE_CONN_CREATE_RSP: onConnResponse(ConnResponse.parse(m)); break;
            case SapProtocol.MSG_SERVICE_CONN_TERM_REQ: {
                ConnRequest t = SapMessages.parseTermRequest(m);
                List<Session> gone = new ArrayList<>();
                for (Session s : sessions.values())
                    if (s.service.profile.equals(t.profile) && ((s.providerAgentId == t.acceptorId && s.consumerAgentId == t.initiatorId)
                            || (s.providerAgentId == t.initiatorId && s.consumerAgentId == t.acceptorId))) gone.add(s);
                for (Session s : gone) closeSession(s, true);
                Log.i(T, "watch closed " + t.profile + " (" + gone.size() + " session(s))");
                sendData(SapProtocol.DEFAULT_SESSION, SapMessages.termResponse(t.acceptorId, t.initiatorId, t.profile, 0));
                break;
            }
            default: Log.d(T, "unhandled control msg " + (m[0] & 0xFF));
        }
    }

    /** The watch opens a connection to one of our services (or to capability). */
    private void onConnRequest(ConnRequest q) throws Exception {
        SapService svc = null;
        if (q.acceptorId == SapProtocol.CAP_AGENT_ID && SapProtocol.CAP_PROFILE.equals(q.profile)) svc = capProvider;
        else {
            for (SapService s : services) if (s.agentId == q.acceptorId) { svc = s; break; }      // the agent the watch addressed
            if (svc == null) for (SapService s : services) if (s.profile.equals(q.profile) && s.role == SapProtocol.ROLE_CONSUMER && !s.initiate) { svc = s; break; }   // SAFT: the watch's sender opens our receiver
            if (svc == null) for (SapService s : services) if (s.profile.equals(q.profile) && s.role == SapProtocol.ROLE_PROVIDER) { svc = s; break; }
            if (svc == null) for (SapService s : services) if (s.profile.equals(q.profile)) { svc = s; break; }
        }
        ConnResponse r = new ConnResponse();
        r.acceptorId = q.acceptorId; r.initiatorId = q.initiatorId; r.profile = q.profile;
        boolean clash = false;
        for (ChannelReq c : q.channels) clash |= sessions.containsKey(c.sessionId);
        if (svc == null || clash) {
            r.status = 1;
            Log.w(T, "rejecting connection to " + q.profile + (clash ? ": session id already in use" : ": unknown profile"));
        } else {
            for (ChannelReq c : q.channels) {
                boolean weProvide = svc.role != SapProtocol.ROLE_CONSUMER;     // the watch opened one of our consumers (SAFT): it provides
                int prov = weProvide ? svc.agentId : q.initiatorId, cons = weProvide ? q.initiatorId : svc.agentId;
                Session s = new Session(c.sessionId, c.channelId, c.qosType, svc, prov, cons);
                s.cipher = (wsm != null && svc != capProvider) ? wsm.openChannel(prov, cons) : null;
                s.active = true;
                sessions.put(c.sessionId, s);
                r.sessions.add(c.sessionId);
            }
            r.status = 0;
        }
        sendData(SapProtocol.DEFAULT_SESSION, r.toBytes());
        if (svc != null && svc != capProvider && listener != null)
            for (int sid : r.sessions) listener.onServiceConnected(svc, sessions.get(sid));
    }

    private void onConnResponse(ConnResponse r) throws Exception {
        List<Session> mine = new ArrayList<>();
        for (int sid : r.sessions) { Session s = sessions.get(sid); if (s != null) mine.add(s); }
        SapService initiator = null;                                    // our agent id identifies which open this answers
        for (SapService sv : services) if (sv.agentId == r.initiatorId) { initiator = sv; break; }
        String key = initiator != null ? openKey(initiator) : r.profile;
        CompletableFuture<Session> waiting = key == null ? null : opening.remove(key);
        List<Integer> asked = key == null ? null : openSids.remove(key);
        if (r.status == 0 && mine.isEmpty() && initiator != null) {     // accepted after we gave up: close it again
            Log.w(T, "late accept of " + r.profile + ": terminating");
            sendData(SapProtocol.DEFAULT_SESSION, SapMessages.termRequest(r.acceptorId, r.initiatorId, r.profile));
            return;
        }
        if (r.status != 0) {
            Log.w(T, "watch rejected connection to " + r.profile + " status=" + r.status);
            for (Session s : mine) closeSession(s, false);
            if (asked != null) for (int sid : asked) { Session s = sessions.get(sid); if (s != null && !s.active) closeSession(s, false); }
            if (waiting != null) waiting.completeExceptionally(new IOException("watch rejected " + r.profile + " (status " + r.status + ")"));
            if (initiator != null && initiator.role == SapProtocol.ROLE_CONSUMER && initiator.initiate) {
                // free the numbers reserved for the refused request (a refusal lists no sessions), or they
                // stay taken and the watch's own requests on them are refused in turn
                for (Session s : new ArrayList<>(sessions.values())) if (s.service == initiator && !s.active) closeSession(s, false);
            }
            if (initiator != null && initiator.role == SapProtocol.ROLE_CONSUMER && initiator.initiate
                    && consumerRetries.merge(initiator.profile, 1, Integer::sum) <= CONSUMER_RETRIES) {
                Log.i(T, "opening " + r.profile + " again with new session numbers");
                try { openConsumer(initiator); } catch (Exception e) { Log.w(T, "reopen " + r.profile + ": " + e); }
            }
            return;
        }
        for (Session s : mine) s.active = true;                         // active BEFORE the opener is woken (it sends at once)
        if (waiting != null && !mine.isEmpty()) waiting.complete(mine.get(0));
        for (Session s : mine) {
            if (s.service == capConsumer) {
                List<String> profiles = new ArrayList<>();
                for (SapService svc : services) profiles.add(svc.profile);
                sendOnSession(s, SapMessages.capQuery(2, 1, profiles), false);
            } else if (listener != null) listener.onServiceConnected(s.service, s);
        }
    }

    // ------------------------------------------------------ capability discovery
    private volatile boolean capQuerySent;
    private static boolean containsIgnoreCase(List<String> l, String v) { for (String x : l) if (x.trim().equalsIgnoreCase(v)) return true; return false; }
    /** True when we must wait for the watch's capability query (Samsung "selective sync initiator"). */
    static boolean capWaitsForQuery(int peerCount, int localCount, int role) {
        if (peerCount < 0) return false;                                // count unknown: Samsung's default, send
        return peerCount == localCount ? role == 1 : peerCount < localCount;
    }
    /** Version 771 and later: reserved session 1020, no connection request (Samsung
     *  onAccessoryConnected -> startCapexSync). One side sends the sync query, the other waits for it. */
    private Session registerReservedCapability() {
        Session s = new Session(SapProtocol.CAP_RESERVED_SESSION, SapProtocol.CAP_CHANNEL, SapProtocol.QOS_RELIABILITY_DISABLE,
                capConsumer, SapProtocol.CAP_AGENT_ID, SapProtocol.CAP_AGENT_ID);
        s.active = true;
        sessions.put(s.sessionId, s);
        return s;
    }
    private void startReservedCapability(Session s) throws Exception {
        int pc = peer == null ? -1 : peer.peerServiceCount, lc = peer == null ? services.size() + 2 : peer.localServiceCount;
        int role = peer == null ? 1 : peer.role;
        boolean wait = capWaitsForQuery(pc, lc, role);
        Log.i(T, "capability discovery on reserved session " + s.sessionId + ": watch services=" + pc + " ours=" + lc
                + " role=" + role + (wait ? " -> waiting for the watch's query" : " -> sending our query"));
        if (!wait) { sendCapQuery(s); return; }
        timers.schedule(() -> {                                         // Samsung gives up after 10 s; we ask instead
            if (running && !capQuerySent) {
                Log.i(T, "no capability query from the watch in 10 s; sending ours");
                try { sendCapQuery(s); } catch (Exception e) { Log.w(T, "capability query: " + e); }
            }
        }, 10, TimeUnit.SECONDS);
    }
    /** Sends our capability query once per connection: the reader (answering the watch's
     *  query), start() and the 10 s timer may all try. */
    private void sendCapQuery(Session s) throws Exception {
        synchronized (this) { if (capQuerySent) return; capQuerySent = true; }
        List<String> profiles = new ArrayList<>();
        for (SapService svc : services) profiles.add(svc.profile);
        sendOnSession(s, SapMessages.capQuery(SapProtocol.CAP_QUERY_SYNC, 0, profiles), false);
    }
    private void requestCapabilityConnection() throws Exception {
        int sid = freeSessionId();
        Session s = new Session(sid, SapProtocol.CAP_CHANNEL, SapProtocol.QOS_RESTRICTED, capConsumer,
                SapProtocol.CAP_AGENT_ID, SapProtocol.CAP_AGENT_ID);
        sessions.put(sid, s);
        ConnRequest q = new ConnRequest();
        q.acceptorId = SapProtocol.CAP_AGENT_ID; q.initiatorId = SapProtocol.CAP_AGENT_ID; q.profile = SapProtocol.CAP_PROFILE;
        q.channels.add(new ChannelReq(sid, SapProtocol.CAP_CHANNEL, SapProtocol.QOS_RESTRICTED,
                SapProtocol.RATE_HIGH, SapProtocol.PRIO_HIGH, SapProtocol.PAYLOAD_BINARY));
        sendData(SapProtocol.DEFAULT_SESSION, q.toBytes());
    }

    private void handleCapability(Session s, byte[] m) throws Exception {
        int type = m[0] & 0xFF;
        if (type == SapProtocol.CAP_QUERY) {
            // As Samsung (sendCapabilityDiscoveryMessage): records for the profiles asked for, and a
            // placeholder (ALE 0xFFFF, component 65280) for each one we don't have. No list: all of ours.
            List<String> asked;
            try { asked = SapMessages.parseCapQueryProfiles(m); } catch (RuntimeException e) { asked = new ArrayList<>(); }
            // One ALE per application id holding all its services (Samsung formServiceCapabilityParams
            // groups by uuid); all of ours belong to one package, so one ALE.
            List<CapProvider> providers = new ArrayList<>();
            CapProvider ours = new CapProvider(SapService.aleId(SapService.PHONE_PACKAGE), "WatchBridge");
            for (SapService svc : services) {
                if (!asked.isEmpty() && !containsIgnoreCase(asked, svc.profile)) continue;
                // From version 774 Samsung sets bit 2 (socket support) on every record whose app
                // supports sockets, the default (SACapabilityUtils.formServiceCapabilityParams).
                int roleByte = svc.role | (SapVersion.capabilityRoleFlags(version) ? SapProtocol.CAP_ROLE_SOCKET : 0);
                ours.services.add(new CapService(svc.agentId, svc.profile, svc.aspVersion, roleByte, svc.connTimeout));
            }
            if (!ours.services.isEmpty()) providers.add(ours);
            for (String a : asked) {
                boolean have = false;
                for (SapService svc : services) have |= svc.profile.equalsIgnoreCase(a.trim());
                if (have) continue;
                CapProvider d = new CapProvider(SapProtocol.CAP_AGENT_ID, a.trim());
                d.services.add(new CapService(SapProtocol.CAP_DUMMY_COMPONENT, a.trim(), SapProtocol.aspVersion(1, 0), 2, 0));
                providers.add(d);
            }
            sendOnSession(s, SapMessages.capResponse(3, 1, providers), false);
            int nsvc = 0; for (CapProvider p : providers) nsvc += p.services.size();
            Log.i(T, "answered capability query (" + nsvc + " services in " + providers.size() + " application records)"
                    + (asked.isEmpty() ? "" : " for " + asked));
            if (s.sessionId == SapProtocol.CAP_RESERVED_SESSION && !capQuerySent) sendCapQuery(s);   // Samsung: then asks in turn
            if (s.sessionId == SapProtocol.CAP_RESERVED_SESSION) { capAnswered = true; watchKnowsUs.countDown(); openConsumersWhenReady(false); }
        } else if (type == SapProtocol.CAP_RESPONSE) {
            for (CapProvider p : SapMessages.parseCapResponse(m))
                for (CapService cs : p.services)
                    if (cs.componentId <= SapService.COMPONENT_ID_MAX) {            // >65279 = system, ignored (Samsung updateServices)
                        if (cs.role == SapProtocol.ROLE_PROVIDER) { remoteProviders.put(cs.profile, cs.componentId); remoteProviderVersions.put(cs.profile, cs.aspVersion); }
                        else if (cs.role == SapProtocol.ROLE_CONSUMER) { remoteConsumers.put(cs.profile, cs.componentId); remoteConsumerVersions.put(cs.profile, cs.aspVersion); }
                    }
            Log.i(T, "watch providers: " + remoteProviders.keySet() + " consumers: " + remoteConsumers.keySet());
            Log.i(T, "watch service versions: providers " + versions(remoteProviderVersions) + " consumers " + versions(remoteConsumerVersions));
            discoveredAtMs = System.currentTimeMillis();
            discovered.countDown();
            if (s.sessionId != SapProtocol.CAP_RESERVED_SESSION) { watchKnowsUs.countDown(); connectConsumerServices(); return; }
            capLearned = true;
            openConsumersWhenReady(false);
            timers.schedule(() -> openConsumersWhenReady(true), CONSUMER_OPEN_WAIT_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** On the reserved session (version 771+) open our consumer services only once the watch has our
     *  answer too: a request that reaches it first names a component it doesn't know yet, and a real
     *  Watch3 refuses it with status 1. The Watch3 always asks, but after a reconnect it once took
     *  16 s, and a 2 s fallback opened /system/bcmservice too early (FINDINGS §72); if it never
     *  asks, open them after 30 s. On-demand opens wait for the same moment (watchKnowsUs). */
    private volatile boolean capAnswered, capLearned, consumersOpened;
    private final CountDownLatch watchKnowsUs = new CountDownLatch(1);
    static final long CONSUMER_OPEN_WAIT_MS = 30_000;
    private synchronized void openConsumersWhenReady(boolean timedOut) {
        if (consumersOpened || !capLearned || !running || (!capAnswered && !timedOut)) return;
        consumersOpened = true;
        watchKnowsUs.countDown();
        if (!capAnswered) Log.i(T, "the watch asked us nothing in " + CONSUMER_OPEN_WAIT_MS + " ms: opening our services anyway");
        try { connectConsumerServices(); } catch (Exception e) { Log.w(T, "opening consumer services: " + e); }
    }

    /** For our CONSUMER services (e.g. watch_pedometer) WE initiate the connection. */
    private void connectConsumerServices() throws Exception {
        for (SapService svc : services) {
            if (svc.role != SapProtocol.ROLE_CONSUMER || !svc.initiate) continue;
            if (svc.watchOpensMs > 0) continue;                          // the watch opens it; we only on demand
            openConsumer(svc);
        }
    }
    private void openConsumer(SapService svc) throws Exception {
        Integer remote = remoteProviders.get(svc.profile);
        if (remote == null) return;
        ConnRequest q = new ConnRequest();
        q.acceptorId = remote; q.initiatorId = svc.agentId; q.profile = svc.profile;
        addChannels(q, svc, remote, svc.agentId);
        sendData(SapProtocol.DEFAULT_SESSION, q.toBytes());
    }
    /** Consumer services opened at connect, retried when the watch rejects them: both sides pick session
     *  numbers at random from the same space, and Samsung rejects a "Session ID collision" (SASessionManager),
     *  so a clash is possible; nothing else would open these again until the next connection. */
    private final Map<String, Integer> consumerRetries = new ConcurrentHashMap<>();
    private static final int CONSUMER_RETRIES = 2;

    /** One session per channel (main + extras), registered before the request goes out. */
    private synchronized void addChannels(ConnRequest q, SapService svc, int prov, int cons) throws Exception {
        List<int[]> chans = new ArrayList<>();
        chans.add(new int[]{ svc.channelId, svc.qosType, svc.qosRate, svc.qosPriority });
        for (int[] e : svc.extraChannels) chans.add(e);
        for (int[] c : chans) {
            int sid = freeSessionId();
            Session s = new Session(sid, c[0], c[1], svc, prov, cons);
            s.cipher = (wsm != null) ? wsm.openChannel(prov, cons) : null;
            sessions.put(sid, s);
            q.channels.add(new ChannelReq(sid, c[0], c[1], c[2], c[3], svc.payloadType));
        }
    }

    // --------------------------------------------------------------- data path
    private boolean seqOn(Session s) { return SapMessages.hasSeq(s.qos, version, tlMode); }

    private void handleSessionData(int sid, byte[] body) throws Exception {
        Session s = sessions.get(sid);
        if (s == null) { Log.w(T, "data on unknown session " + sid); return; }
        byte[][] msg = new byte[1][];
        boolean on = seqOn(s);
        int seq = SapMessages.unwrapData(on, body, msg);
        if (!on) { handleMessage(s, msg[0]); return; }
        SapReliability.RxResult r;
        synchronized (s.rx) { r = s.rx.onData(seq, msg[0]); }        // in order, de-duplicated, holes filled
        applyRx(s, r);
        for (byte[] m : r.deliver) handleMessage(s, m);
    }

    private void handleMessage(Session s, byte[] m) throws Exception {
        if (s.service == capProvider || s.service == capConsumer) { handleCapability(s, m); return; }
        if (m.length == 0) return;
        int flags = m[0] & 0xFF;                       // per-message header: frag bits 0-1, 0x04, 0x10
        byte[] data = Arrays.copyOfRange(m, 1, m.length);
        if ((flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0) {          // per piece: decrypt -> inflate
            if (s.cipher == null) { Log.w(T, "encrypted msg but no cipher on " + s.service.profile); return; }
            data = s.cipher.decrypt(data);
        }
        if ((flags & SapProtocol.MSGFLAG_COMPRESSED) != 0) {
            if (!compression) Log.w(T, "compressed message although compression was not negotiated; inflating anyway");
            byte[] plain = SapCompression.inflate(data);
            if (plain == null) { Log.w(T, "dropping corrupt compressed message on " + s.service.profile); tapMessage(s.service.profile, false, data.length, "corrupt compressed message dropped"); return; }  // as Samsung
            data = plain;
        }
        if (s.reassembler == null) s.reassembler = new SapFragments.Reassembler(peer == null ? SapProtocol.PHONE_APDU : peer.apdu);
        byte[] whole = s.reassembler.accept(flags, data);              // -> reassemble
        if (s.reassembler.lastError != null) { Log.w(T, "reassembly on " + s.service.profile + ": " + s.reassembler.lastError); tapMessage(s.service.profile, false, data.length, "reassembly: " + s.reassembler.lastError); }
        if (whole != null) tapMessage(s.service.profile, false, whole.length, null);
        if (whole != null && listener != null) listener.onData(s.service, s, whole);
    }

    /**
     * Open a service connection to the watch ourselves (Samsung's phone does this for
     * its providers to push: weather after a refresh, a ringing alarm, calendar
     * changes). For our provider services the acceptor is the watch's CONSUMER agent
     * from capability discovery; for consumer services, its provider. Blocks until
     * the watch answers. Returns the existing session if one is already open.
     */
    /** A message the caller gave up on before send() (its service never opened): counted like a failed send. */
    public void sendAbandoned(SapService svc, int bytes, String why) { tapMessage(svc.profile, true, bytes, why); }
    /** False once the link has closed: nothing more can be sent on this connection. */
    public boolean isRunning() { return running; }
    public Session openService(SapService svc, long timeoutMs) throws Exception {
        // A refusal can be a session-number clash with a request the watch sent at the same moment
        // (FINDINGS §70): transient, so ask once more with new numbers before giving up.
        try { return openServiceOnce(svc, timeoutMs); }
        catch (IOException e) {
            if (e.getMessage() == null || !e.getMessage().startsWith("watch rejected")) throw e;
            Log.i(T, "opening " + svc.profile + " again with new session numbers");
            return openServiceOnce(svc, timeoutMs);
        }
    }
    private volatile long discoveredAtMs;
    /** Wait until the watch has told us its services (capability discovery). */
    public boolean awaitDiscovery(long timeoutMs) throws InterruptedException { return discovered.await(timeoutMs, TimeUnit.MILLISECONDS); }
    private Session openServiceOnce(SapService svc, long timeoutMs) throws Exception {
        Session have = activeSession(svc, -1);
        if (have != null) return have;
        if (!running) throw new IOException("link not running");
        if (!discovered.await(timeoutMs, TimeUnit.MILLISECONDS))
            throw new IOException("service discovery with the watch has not completed");
        if (!watchKnowsUs.await(CONSUMER_OPEN_WAIT_MS, TimeUnit.MILLISECONDS))      // our open names a component it must know
            Log.i(T, "the watch hasn't asked for our services: opening " + svc.profile + " anyway");
        have = awaitWatchOpen(svc);
        if (have != null) return have;
        Integer remote = (svc.role == SapProtocol.ROLE_PROVIDER ? remoteConsumers : remoteProviders).get(svc.profile);
        if (remote == null) throw new IllegalStateException("the watch has no " + (svc.role == SapProtocol.ROLE_PROVIDER ? "consumer" : "provider") + " for " + svc.profile);
        CompletableFuture<Session> f = new CompletableFuture<>();
        CompletableFuture<Session> prev = opening.putIfAbsent(openKey(svc), f);
        if (prev != null) f = prev;                                    // someone is already opening it: wait for that
        else {
            boolean weProvide = svc.role == SapProtocol.ROLE_PROVIDER;
            int prov = weProvide ? svc.agentId : remote, cons = weProvide ? remote : svc.agentId;
            ConnRequest q = new ConnRequest();
            q.acceptorId = remote; q.initiatorId = svc.agentId; q.profile = svc.profile;
            addChannels(q, svc, prov, cons);
            List<Integer> sids = new ArrayList<>(); for (ChannelReq c : q.channels) sids.add(c.sessionId);
            openSids.put(openKey(svc), sids);
            sendData(SapProtocol.DEFAULT_SESSION, q.toBytes());
            Log.i(T, "opening " + svc.profile + " to the watch (session " + q.channels.get(0).sessionId + ")");
        }
        try { return f.get(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (TimeoutException e) {
            if (opening.remove(openKey(svc), f)) {                       // our open: drop its never-answered sessions
                List<Integer> sids = openSids.remove(openKey(svc));
                if (sids != null) for (int sid : sids) { Session s = sessions.get(sid); if (s != null && !s.active) closeSession(s, false); }
            }
            throw new IOException("watch did not answer the connection to " + svc.profile);
        }
        catch (ExecutionException e) { throw (e.getCause() instanceof Exception) ? (Exception) e.getCause() : e; }
    }

    /** Shortly after a reconnect, a service the watch opens itself: wait for the watch's open (see SapService.watchOpensMs). */
    private Session awaitWatchOpen(SapService svc) throws InterruptedException {
        long until = discoveredAtMs + svc.watchOpensMs;
        if (svc.watchOpensMs <= 0 || System.currentTimeMillis() >= until) return null;
        Log.i(T, "waiting up to " + (until - System.currentTimeMillis()) / 1000 + " s for the watch to open " + svc.profile);
        while (running && System.currentTimeMillis() < until) {
            Session s = activeSession(svc, -1);
            if (s != null) { Log.i(T, "the watch opened " + svc.profile); return s; }
            Thread.sleep(100);
        }
        Log.i(T, "the watch has not opened " + svc.profile + ": opening it");
        return null;
    }

    /** Send a service payload to the watch; opens the service first if needed (as Samsung's phone does). */
    public void send(SapService svc, int channelId, byte[] payload) throws Exception { send(svc, channelId, payload, svc.secure); }
    /** secure=false is Samsung's SASocket.send() (no 0x04 encryption); true is secureSend(). */
    public void send(SapService svc, int channelId, byte[] payload, boolean secure) throws Exception { send(svc, channelId, payload, secure, true); }
    /** compress=false is Samsung's sendUncompressed() (SAFT data of already-compressed files). */
    public void send(SapService svc, int channelId, byte[] payload, boolean secure, boolean compress) throws Exception {
        try { sendNow(svc, channelId, payload, secure, compress); }
        catch (Exception e) { tapMessage(svc.profile, true, payload.length, String.valueOf(e.getMessage() != null ? e.getMessage() : e)); throw e; }
        tapMessage(svc.profile, true, payload.length, null);
    }
    private void sendNow(SapService svc, int channelId, byte[] payload, boolean secure, boolean compress) throws Exception {
        Session s = activeSession(svc, channelId);
        if (s == null && svc.role == SapProtocol.ROLE_CONSUMER && !svc.initiate)       // e.g. SAFT receiver: only the watch opens it
            throw new IllegalStateException("the watch's connection to " + svc.profile + " is closed");
        if (s == null) { openService(svc, svc.openTimeoutMs); s = activeSession(svc, channelId); }
        if (s == null) throw new IllegalStateException("watch has not connected " + svc.profile + " yet");
        int ssdu = peer == null ? SapProtocol.PHONE_SSDU : peer.ssdu;
        List<byte[]> pieces = SapFragments.split(payload, SapFragments.pieceSize(ssdu, secure && s.cipher != null));
        if (pieces.size() > 1) Log.i(T, svc.profile + ": " + payload.length + " bytes sent in " + pieces.size() + " pieces (watch SSDU " + ssdu + ")");
        synchronized (s) {                                           // pieces of one message stay contiguous
            for (int i = 0; i < pieces.size(); i++) {                // per piece: split -> compress -> encrypt
                int flags = SapFragments.bits(i, pieces.size()); byte[] data = pieces.get(i);
                if (compress && SapCompression.shouldCompress(compression, data.length)) {
                    byte[] z = SapCompression.deflate(data);
                    if (z != null) { data = z; flags |= SapProtocol.MSGFLAG_COMPRESSED; }
                }
                if (secure && s.cipher != null) { data = s.cipher.encrypt(data); flags |= SapProtocol.MSGFLAG_ENCRYPTED; }
                sendOnSession(s, SapMessages.withFlags(flags, data), true);
            }
        }
    }

    /** Services are matched by profile + role, not object identity (callers may hold
     *  their own SapService instances, e.g. from SapService.defaults()). */
    private static boolean sameService(SapService a, SapService b) {
        return a == b || (a != null && b != null && a.role == b.role && a.profile.equals(b.profile));
    }
    /** This connection's registered service for a profile (null if not offered). */
    public SapService service(String profile) {
        for (SapService s : services) if (s.profile.equals(profile)) return s;
        return null;
    }

    /** The watch's agent id for a profile from capability discovery (its consumer / provider), or null. */
    public Integer remoteConsumer(String profile) { return remoteConsumers.get(profile); }
    /** The watch's profile version for its consumer / provider of this profile, (major << 8) | minor; null if unknown. */
    public Integer remoteConsumerVersion(String profile) { return remoteConsumerVersions.get(profile); }
    public Integer remoteProviderVersion(String profile) { return remoteProviderVersions.get(profile); }
    private static String versions(Map<String, Integer> m) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, Integer> e : new TreeMap<>(m).entrySet())
            b.append(b.length() > 1 ? ", " : "").append(e.getKey()).append(' ').append(e.getValue() >> 8).append('.').append(e.getValue() & 0xFF);
        return b.append('}').toString();
    }
    public Integer remoteProvider(String profile) { return remoteProviders.get(profile); }
    /** Our registered service for a profile and role. */
    public SapService service(String profile, int role) {
        for (SapService s : services) if (s.profile.equals(profile) && s.role == role) return s;
        return null;
    }

    public boolean isServiceConnected(SapService svc) { return activeSession(svc, -1) != null; }

    private Session activeSession(SapService svc, int channelId) {
        for (Session s : sessions.values())
            if (s.active && sameService(s.service, svc) && (channelId <= 0 || s.channelId == channelId)) return s;
        return null;
    }

    private void sendOnSession(Session s, byte[] msg, boolean service) throws Exception {
        int seq;
        boolean on = seqOn(s);
        if (!on) { sendData(s.sessionId, SapMessages.wrapData(false, 0, msg)); return; }
        s.tx.awaitRoom(SEND_WINDOW_WAIT_MS);                            // at most WINDOW unacked frames
        seq = s.tx.allocate();
        byte[] body = SapMessages.wrapData(true, seq, msg);
        s.tx.sent(seq, body);
        sendData(s.sessionId, body);
        synchronized (s.tx) { if (s.txTimer == null) armTx(s); }
    }

    private void sendData(int sid, byte[] body) throws Exception { sendFramed(SapProtocol.FRAME_DATA, sid, body); }
    private void sendControl(int sid, byte[] body) throws Exception { sendFramed(SapProtocol.FRAME_CONTROL, sid, body); }
    private void sendFramed(int frameType, int sid, byte[] body) throws Exception {
        byte[] h = SapFrame.header(SapProtocol.PROTOCOL_VERSION, frameType, 0, sid);
        byte[] p = new byte[h.length + body.length];
        System.arraycopy(h, 0, p, 0, h.length); System.arraycopy(body, 0, p, h.length, body.length);
        tapOut(p); synchronized (this) { SapFrame.write(out, p, lenSize, crc); }
    }

    private static final SecureRandom RNG = new SecureRandom();
    /** Samsung SASession.generateUniqueId: random 1..limit, unused; ids above the limit are reserved. */
    static int sessionIdLimit(int version) { return SapVersion.sessionIdLimit(version); }
    private int freeSessionId() {
        int limit = sessionIdLimit(version);
        if (sessions.size() >= limit) throw new IllegalStateException("no free SAP session");
        int id; do { id = RNG.nextInt(limit) + 1; } while (sessions.containsKey(id));
        return id;
    }

    public int peerVersion()  { return peerVersion; }
    public int negotiatedVersion() { return version; }
    public boolean compressionEnabled() { return compression; }
    /** The watch's 36-char peer id from the peer description (null if it sent none). */
    public String peerUniqueId() { return peer == null ? null : peer.uniqueId; }
    /** WSM remote identity, as Samsung SASecurityUtil.getRemoteAddress: peer id for version >= 770, else the BT address. */
    /** The phone's own peer id, sent in our peer description (36 characters, like Samsung's). */
    public String localUniqueId() {
        return UUID.nameUUIDFromBytes(("watchbridge:" + phoneAddr)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }
    /** The phone's WSM identity. Samsung (SAFrameworkAccessory.getLocalAddress): from version 770
     *  its own peer id, the same string as in its peer description; below that its Bluetooth address. */
    public String wsmLocalIdentity() { return SapVersion.wsmUsesUniqueIds(version) ? localUniqueId() : phoneAddr; }
    public String wsmRemoteIdentity() { String id = peerUniqueId(); return (SapVersion.wsmUsesUniqueIds(version) && id != null && !id.trim().isEmpty()) ? id.trim() : watchAddr; }
    public String peerFlavour() { return peer == null ? null : peer.flavour; }
    public int peerAuthMode() { return peerAuthMode; }
    public void close() throws Exception {
        running = false;
        timers.shutdownNow();
        for (Session x : sessions.values()) x.tx.fail();
        try { if (wsm != null) wsm.close(); } catch (Exception ignored) {}
        if (socket != null) socket.close();
        else { try { if (in != null) in.close(); } catch (Exception ignored) {} try { if (out != null) out.close(); } catch (Exception ignored) {} }
    }
}
