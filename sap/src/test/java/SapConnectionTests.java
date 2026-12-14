import io.github.nicosp.watchbridge.testing.Checks;
import io.github.nicosp.watchbridge.transport.*;
import io.github.nicosp.watchbridge.transport.SapMessages.*;
import io.github.nicosp.watchbridge.transport.secure.CipherChannel;
import io.github.nicosp.watchbridge.transport.secure.JavaWsmCrypto;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The phone-side SapConnection on the desktop JVM, against a scripted watch over a loopback socket:
 * peer description, WSM v2 (the open-source JavaWsmCrypto on both sides), the framed phase,
 * capability discovery on the reserved session, service connections either side opens, encrypted,
 * compressed and fragmented data both ways, acknowledgements, a lost frame and a duplicate one,
 * refusals and retries, termination and the end of the link.
 *
 * The watch here is written from the protocol (sap/README.md, sim-test's SimWatch), not from
 * SapConnection, and checks what reaches the wire. sim-test runs the whole app conversation on the
 * emulator; this covers the transport alone in seconds, with no emulator.
 */
public class SapConnectionTests extends Checks {
    static final String WATCH = "34:14:5F:00:11:22", PHONE = "AA:BB:CC:DD:EE:FF", PEER_ID = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0";
    /** A Watch3-like peer: any version from 1025 takes the phone's own 1025 path (reserved capability
     *  session, WSM v2, CRC with clMode 1). SSDU small, so messages are split into pieces. */
    static final int WATCH_VERSION = 1544, CL_MODE = 1, TL_MODE = 2, SSDU = 1024, WATCH_SERVICES = 12;
    static final int NOTIF_CONSUMER = 31337, ALARM_CONSUMER = 31339, BCM_PROVIDER = 31341;
    static final String NOTIF = "/system/NotificationService", ALARM = "/system/alarm", BCM = "/system/bcmservice", NONE = "/system/not-on-the-phone";
    static final long WAIT = 5000;

    private final List<AutoCloseable> open = new ArrayList<>();
    @After public void closeAll() { for (AutoCloseable c : open) try { c.close(); } catch (Exception ignored) {} }

    // ------------------------------------------------------------------ the phone

    /** What the phone's listener saw. */
    static final class Phone implements SapConnection.Listener {
        final SapConnection c = new SapConnection(WATCH, PHONE, SapService.defaults());
        final BlockingQueue<String> connected = new LinkedBlockingQueue<>(), closed = new LinkedBlockingQueue<>();
        final BlockingQueue<Msg> data = new LinkedBlockingQueue<>();
        final AtomicInteger disconnects = new AtomicInteger();
        final CountDownLatch down = new CountDownLatch(1);
        volatile String confirm;
        final AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread setup;
        @Override public void onServiceConnected(SapService s, SapConnection.Session ses) { connected.add(s.profile); }
        @Override public void onData(SapService s, SapConnection.Session ses, byte[] p) { data.add(new Msg(ses.sessionId, s.profile, 0, p)); }
        @Override public void onDisconnected(Exception e) { disconnects.incrementAndGet(); down.countDown(); }
        @Override public void onServiceDisconnected(SapService s, SapConnection.Session ses) { closed.add(s.profile + (s.role == SapProtocol.ROLE_PROVIDER ? " provider" : " consumer")); }
        SapService svc(String profile) { return c.service(profile); }
    }

    /** One whole service message (after decryption, inflation and reassembly). */
    static final class Msg {
        final int sid, flags; final String profile; final byte[] data;
        Msg(int sid, String profile, int flags, byte[] data) { this.sid = sid; this.profile = profile; this.flags = flags; this.data = data; }
        String text() { return new String(data, StandardCharsets.UTF_8); }
    }

    // ------------------------------------------------------------------ the watch

    static final class WSess {
        final String profile; final int qos; final CipherChannel cipher;
        final SapReliability.Receiver rx = new SapReliability.Receiver();
        final SapFragments.Reassembler re = new SapFragments.Reassembler(65536);
        int outSeq = SapProtocol.STARTING_SEQ, flagsSeen;
        WSess(String profile, int qos, CipherChannel cipher) { this.profile = profile; this.qos = qos; this.cipher = cipher; }
    }

    /** The watch side of SAP, step by step from the test; a reader thread acknowledges reliable data. */
    static final class Watch {
        final Socket sock; final InputStream in; final OutputStream out;
        int negVersion, lenSize = 2; boolean crc;
        JavaWsmCrypto wsm;
        final Map<Integer, WSess> sessions = new ConcurrentHashMap<>();
        final BlockingQueue<byte[]> control = new LinkedBlockingQueue<>();     // messages on session 0x3FF
        final BlockingQueue<int[]> acks = new LinkedBlockingQueue<>();         // {session, type, seq} from the phone
        final BlockingQueue<Msg> msgs = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> unknown = new LinkedBlockingQueue<>();
        final AtomicInteger naks = new AtomicInteger();
        volatile int dropNextOn = -1;                                          // drop the phone's next data frame on this session
        volatile boolean readerDone;
        final Set<Integer> phoneSids = ConcurrentHashMap.newKeySet();

        Watch(Socket s) throws IOException { sock = s; in = s.getInputStream(); out = s.getOutputStream(); }

        byte[] readRaw() throws IOException { return SapFrame.read(in, 2, false); }
        void writeRaw(byte[] b) throws IOException { SapFrame.write(out, b, 2, false); }
        synchronized void framed(int type, int sid, byte[] body) throws IOException {
            byte[] h = SapFrame.header(0, type, 0, sid);
            byte[] p = new byte[2 + body.length]; System.arraycopy(h, 0, p, 0, 2); System.arraycopy(body, 0, p, 2, body.length);
            SapFrame.write(out, p, lenSize, crc);
        }
        boolean seqOn(WSess s) { return SapMessages.hasSeq(s.qos, negVersion, TL_MODE); }

        void startReader() {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        byte[] p = SapFrame.read(in, lenSize, crc);
                        int ft = SapFrame.headerFrameType(p), sid = SapFrame.headerSessionId(p);
                        byte[] body = Arrays.copyOfRange(p, 2, p.length);
                        if (ft == SapProtocol.FRAME_CONTROL) {
                            SapReliability.Control c = SapReliability.parseControl(body);
                            if (c != null) acks.add(new int[]{ sid, c.type, c.ackSeq });
                            continue;
                        }
                        if (sid == SapProtocol.DEFAULT_SESSION) { control.add(body); continue; }
                        WSess s = sessions.get(sid);
                        if (s == null) { unknown.add(sid); continue; }
                        byte[][] m = new byte[1][];
                        int seq = SapMessages.unwrapData(seqOn(s), body, m);
                        if (!seqOn(s)) { deliver(sid, s, m[0]); continue; }
                        if (dropNextOn == sid) { dropNextOn = -1; continue; }   // lost on the air
                        SapReliability.RxResult r = s.rx.onData(seq, m[0]);
                        if (r.control != null && (r.control[0] & 0xFF) == SapProtocol.CTRL_NAK) naks.incrementAndGet();
                        framed(SapProtocol.FRAME_CONTROL, sid, r.control != null ? r.control : SapMessages.blockAck(s.rx.lastValid()));
                        for (byte[] one : r.deliver) deliver(sid, s, one);
                    }
                } catch (Exception e) { readerDone = true; }
            }, "watch-reader");
            t.setDaemon(true); t.start();
        }
        private void deliver(int sid, WSess s, byte[] m) {
            if (s.profile.equals(SapProtocol.CAP_PROFILE)) { msgs.add(new Msg(sid, s.profile, 0, m)); return; }
            int flags = m[0] & 0xFF; byte[] d = Arrays.copyOfRange(m, 1, m.length);
            if ((flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0) d = s.cipher.decrypt(d);
            if ((flags & SapProtocol.MSGFLAG_COMPRESSED) != 0) d = SapCompression.inflate(d);
            s.flagsSeen |= flags;
            byte[] whole = s.re.accept(flags, d);
            if (whole != null) { msgs.add(new Msg(sid, s.profile, s.flagsSeen, whole)); s.flagsSeen = 0; }
        }

        /** A service message from the watch: split by the phone's SSDU, per piece compressed (if asked) then encrypted. */
        void send(int sid, byte[] payload, boolean encrypt, boolean compress) throws IOException {
            WSess s = sessions.get(sid);
            List<byte[]> pieces = SapFragments.split(payload, SapFragments.pieceSize(SSDU, encrypt));
            for (int i = 0; i < pieces.size(); i++) {
                int flags = SapFragments.bits(i, pieces.size()); byte[] d = pieces.get(i);
                if (compress) { d = SapCompression.deflate(d); flags |= SapProtocol.MSGFLAG_COMPRESSED; }
                if (encrypt) { d = s.cipher.encrypt(d); flags |= SapProtocol.MSGFLAG_ENCRYPTED; }
                sendFrame(sid, s.outSeq++, SapMessages.withFlags(flags, d));
            }
        }
        void sendFrame(int sid, int seq, byte[] msg) throws IOException { framed(SapProtocol.FRAME_DATA, sid, SapMessages.wrapData(seqOn(sessions.get(sid)), seq, msg)); }

        /** A session number neither side uses. */
        int freeSid() { for (int i = 11; ; i++) if (!sessions.containsKey(i) && !phoneSids.contains(i)) return i; }

        /** The next control message of this type; others met on the way are kept for later. */
        byte[] nextControl(int type, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms; List<byte[]> other = new ArrayList<>();
            try {
                while (true) {
                    long left = end - System.currentTimeMillis();
                    byte[] m = left <= 0 ? null : control.poll(left, TimeUnit.MILLISECONDS);
                    if (m == null) return null;
                    if ((m[0] & 0xFF) == type) return m;
                    other.add(m);
                }
            } finally { for (byte[] m : other) control.add(m); }
        }
        Msg nextMsg(int sid, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (true) {
                long left = end - System.currentTimeMillis();
                Msg m = left <= 0 ? null : msgs.poll(left, TimeUnit.MILLISECONDS);
                if (m == null || m.sid == sid) return m;
            }
        }
        /** The phone acknowledged at least this sequence number on the session. */
        boolean acked(int sid, int seq, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (true) {
                long left = end - System.currentTimeMillis();
                int[] a = left <= 0 ? null : acks.poll(left, TimeUnit.MILLISECONDS);
                if (a == null) return false;
                if (a[0] == sid && a[1] == SapProtocol.CTRL_BLOCK_ACK && a[2] >= seq) return true;
            }
        }
        void respond(ConnRequest q, int status, boolean withSessions) throws IOException {
            ConnResponse r = new ConnResponse();
            r.acceptorId = q.acceptorId; r.initiatorId = q.initiatorId; r.profile = q.profile; r.status = status;
            if (withSessions) for (ChannelReq c : q.channels) r.sessions.add(c.sessionId);
            framed(SapProtocol.FRAME_DATA, SapProtocol.DEFAULT_SESSION, r.toBytes());
        }
        /** Accept a connection the phone opened: phoneProvides = it opened one of its providers. */
        void accept(ConnRequest q, boolean phoneProvides) throws Exception {
            for (ChannelReq c : q.channels)
                sessions.put(c.sessionId, new WSess(q.profile, c.qosType,
                    phoneProvides ? wsm.openChannel(q.initiatorId, q.acceptorId) : wsm.openChannel(q.acceptorId, q.initiatorId)));
            respond(q, 0, true);
        }
        ConnRequest nextOpen(long ms) throws InterruptedException {
            byte[] m = nextControl(SapProtocol.MSG_SERVICE_CONN_CREATE_REQ, ms);
            if (m == null) return null;
            ConnRequest q = ConnRequest.parse(m);
            for (ChannelReq c : q.channels) phoneSids.add(c.sessionId);
            return q;
        }
    }

    // ------------------------------------------------------------------ connecting

    static final class Link { Phone p; Watch w; int phoneNotifAgent, bcmSid = -1; }

    private static Socket[] socketPair() throws IOException {
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket a = new Socket(InetAddress.getLoopbackAddress(), ss.getLocalPort());
            Socket b = ss.accept();
            a.setTcpNoDelay(true); b.setTcpNoDelay(true);
            return new Socket[]{ a, b };
        }
    }

    /** A connected phone and watch: handshake, authentication and capability discovery done, and the
     *  one consumer service the phone opens at connect (bcmservice) refused once, then accepted. */
    private Link connect() throws Exception {
        Socket[] s = socketPair();
        open.add(s[0]); open.add(s[1]);
        Link l = new Link(); l.p = new Phone(); l.w = new Watch(s[1]);
        Phone p = l.p; Watch w = l.w;
        open.add(() -> p.c.close());
        p.c.setListener(p);
        p.c.setManufacturer("Test");
        p.c.attachStreams(s[0].getInputStream(), s[0].getOutputStream());
        p.setup = new Thread(() -> {
            try {
                p.c.exchangePeerDescription();
                if (!p.c.needsAuth()) throw new IllegalStateException("no authentication negotiated");
                JavaWsmCrypto crypto = new JavaWsmCrypto(p.c.wsmRemoteIdentity(), p.c.wsmLocalIdentity());
                p.c.authenticate(crypto);
                p.confirm = crypto.confirmCode();
                p.c.start();
            } catch (Throwable e) { p.failed.set(e); }
        }, "phone-setup");
        p.setup.setDaemon(true); p.setup.start();

        // 1. peer description (Samsung's classic layout), the phone's reply, the watch's confirmation 9
        PeerDescription pd = new PeerDescription();
        pd.type = SapProtocol.PEER_DESC_REQUEST; pd.protocolVersion = WATCH_VERSION; pd.softwareVersion = 7;
        pd.apdu = 65536; pd.ssdu = SSDU; pd.sessions = 5; pd.timeout = 30; pd.tlMode = TL_MODE; pd.tlWindow = 8; pd.clMode = CL_MODE;
        pd.product = "SM-R840"; pd.manufacturer = "Samsung"; pd.name = "Scripted watch"; pd.profile = "SWatch";
        pd.uniqueId = PEER_ID; pd.devCategory = 3; pd.compression = 1; pd.serviceCount = WATCH_SERVICES;
        w.writeRaw(pd.toBytes());
        PeerDescription rep = PeerDescription.parse(w.readRaw());
        int phoneServices = SapService.defaults().size() + 2;
        ok("peer description: the phone replies with type 6, status 0", rep.type == SapProtocol.PEER_DESC_RESPONSE && rep.status == 0);
        eq("peer description: the phone's own version", rep.protocolVersion, SapProtocol.PHONE_PROTOCOL_VERSION);
        eq("peer description: SSDU the lower of the two", rep.ssdu, SSDU);
        eq("peer description: compression accepted", rep.compression, 1);
        eq("peer description: the phone's service count (its services + the two capability ones)", rep.serviceCount, phoneServices);
        ok("peer description: the phone's peer id", p.c.localUniqueId().equals(rep.uniqueId));
        w.writeRaw(new byte[]{ 9 });
        w.negVersion = Math.min(WATCH_VERSION, rep.protocolVersion);

        // 2. WSM v2, the watch as server: the phone's INIT (commitment) first
        w.wsm = JavaWsmCrypto.forSimulatedWatch(PEER_ID, rep.uniqueId.trim());
        byte[] init = w.readRaw();
        eq("WSM v2: the phone starts with INIT", SapMessages.securityType(init), 0x20);
        w.writeRaw(SapMessages.securityFrame(0x10, 0, w.wsm.serverClientChallenge(SapMessages.securityPayload(init))));
        byte[] resp = w.readRaw();
        eq("WSM v2: the phone answers the challenge with RESPONSE", SapMessages.securityType(resp), 0x11);
        w.writeRaw(SapMessages.securityFrame(0x12, 0, w.wsm.serverClientResponse(SapMessages.securityPayload(resp))));
        p.setup.join(WAIT);
        ok("phone setup finished without error (" + p.failed.get() + ")", !p.setup.isAlive() && p.failed.get() == null);
        ok("WSM: both sides show the same confirmation code", w.wsm.confirmCode().equals(p.confirm));
        ok("WSM identities: the watch's peer id and the phone's own", PEER_ID.equals(p.c.wsmRemoteIdentity()) && p.c.localUniqueId().equals(p.c.wsmLocalIdentity()));

        // 3. framed phase: CRC (clMode 1), 2-byte lengths; capability discovery on reserved session 1020
        w.crc = SapProtocol.crcEnabled(w.negVersion, CL_MODE);
        w.lenSize = SapProtocol.lengthSize(w.negVersion, SapProtocol.PHONE_CSDU);
        w.sessions.put(SapProtocol.CAP_RESERVED_SESSION, new WSess(SapProtocol.CAP_PROFILE, SapProtocol.QOS_RELIABILITY_DISABLE, null));
        w.startReader();
        // The watch has fewer services: as Samsung, the phone (more services) waits for the watch's query.
        ok("capability: the phone waits for the query of the side with fewer services", w.msgs.poll(300, TimeUnit.MILLISECONDS) == null);
        w.framed(SapProtocol.FRAME_DATA, SapProtocol.CAP_RESERVED_SESSION, SapMessages.capQuery(SapProtocol.CAP_QUERY_SYNC, 0, List.of(NOTIF, ALARM, NONE)));
        Msg answer = w.nextMsg(SapProtocol.CAP_RESERVED_SESSION, WAIT);
        ok("capability: the phone answers the query", answer != null && (answer.data[0] & 0xFF) == SapProtocol.CAP_RESPONSE);
        if (answer != null) {
            Map<String, CapService> got = new HashMap<>(); int dummies = 0;
            for (CapProvider cp : SapMessages.parseCapResponse(answer.data))
                for (CapService cs : cp.services) { got.put(cs.profile, cs); if (cs.componentId == SapProtocol.CAP_DUMMY_COMPONENT) dummies++; }
            CapService n = got.get(NOTIF);
            l.phoneNotifAgent = n == null ? -1 : n.componentId;
            ok("capability: the phone's NotificationService provider, with its agent id", n != null && n.role == SapProtocol.ROLE_PROVIDER && n.componentId == p.svc(NOTIF).agentId);
            ok("capability: only the profiles asked for", got.keySet().equals(Set.of(NOTIF, ALARM, NONE)));
            ok("capability: a placeholder (component 65280) for the one the phone doesn't have", dummies == 1 && got.get(NONE).componentId == SapProtocol.CAP_DUMMY_COMPONENT);
            ok("capability: ordinary agent ids in Samsung's range 256..65279", n != null && n.componentId >= 256 && n.componentId <= SapService.COMPONENT_ID_MAX);
        }
        Msg query = w.nextMsg(SapProtocol.CAP_RESERVED_SESSION, WAIT);
        ok("capability: then the phone asks in turn", query != null && (query.data[0] & 0xFF) == SapProtocol.CAP_QUERY);
        ok("no service opened before the phone knows the watch's services", w.control.isEmpty());
        CapProvider prov = new CapProvider(0x1234, "watch");
        int sock = SapProtocol.CAP_ROLE_SOCKET;                                   // from 774 a real watch ORs flags into the role
        prov.services.add(new CapService(BCM_PROVIDER, BCM, SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_PROVIDER | sock, 0));
        prov.services.add(new CapService(ALARM_CONSUMER, ALARM, SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_CONSUMER | sock, 0));
        w.framed(SapProtocol.FRAME_DATA, SapProtocol.CAP_RESERVED_SESSION, SapMessages.capResponse(3, 1, List.of(prov)));
        ok("discovery completes on the phone", p.c.awaitDiscovery(WAIT));
        eq("discovery: the watch's bcmservice provider", nz(p.c.remoteProvider(BCM)), BCM_PROVIDER);
        eq("discovery: the watch's alarm consumer", nz(p.c.remoteConsumer(ALARM)), ALARM_CONSUMER);
        eq("discovery: the watch's profile version", nz(p.c.remoteProviderVersion(BCM)), SapProtocol.aspVersion(2, 0));

        // 4. the phone opens its consumer bcmservice; a refusal (a session clash) is retried with new numbers
        ConnRequest bcm = w.nextOpen(WAIT);
        ok("the phone opens bcmservice to the watch's provider", bcm != null && BCM.equals(bcm.profile) && bcm.acceptorId == BCM_PROVIDER && bcm.initiatorId == p.svc(BCM).agentId);
        if (bcm == null) return l;
        w.respond(bcm, 1, false);
        ConnRequest again = w.nextOpen(WAIT);
        ok("refused once: the phone opens bcmservice again", again != null && BCM.equals(again.profile));
        if (again == null) return l;
        w.accept(again, false);
        l.bcmSid = again.channels.get(0).sessionId;
        ok("bcmservice connected on the phone", BCM.equals(p.connected.poll(WAIT, TimeUnit.MILLISECONDS)));
        return l;
    }
    private static long nz(Integer i) { return i == null ? -1 : i; }

    /** The watch opens the phone's NotificationService (reliable, channel 104), as a Watch3 does. */
    private int openNotification(Link l) throws Exception {
        Watch w = l.w;
        int sid = w.freeSid();
        w.sessions.put(sid, new WSess(NOTIF, SapProtocol.QOS_RELIABILITY_ENABLE, w.wsm.openChannel(l.phoneNotifAgent, NOTIF_CONSUMER)));
        ConnRequest q = new ConnRequest(); q.acceptorId = l.phoneNotifAgent; q.initiatorId = NOTIF_CONSUMER; q.profile = NOTIF;
        q.channels.add(new ChannelReq(sid, 104, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
        w.framed(SapProtocol.FRAME_DATA, SapProtocol.DEFAULT_SESSION, q.toBytes());
        byte[] m = w.nextControl(SapProtocol.MSG_SERVICE_CONN_CREATE_RSP, WAIT);
        ConnResponse r = m == null ? null : ConnResponse.parse(m);
        ok("the phone accepts the watch's NotificationService connection", r != null && r.status == 0 && r.sessions.equals(List.of(sid)));
        ok("the phone's listener hears of it", NOTIF.equals(l.p.connected.poll(WAIT, TimeUnit.MILLISECONDS)));
        return sid;
    }

    // ------------------------------------------------------------------ tests

    @Test public void handshakeDiscoveryAndConsumerRetry() throws Exception {
        Link l = connect();
        ok("the link is running", l.p.c.isRunning());
        eq("negotiated the phone's version", l.p.c.negotiatedVersion(), SapProtocol.PHONE_PROTOCOL_VERSION);
        ok("compression negotiated", l.p.c.compressionEnabled());
        ok("no data on a session the watch doesn't know", l.w.unknown.isEmpty());
    }

    @Test public void dataBothWays() throws Exception {
        Link l = connect(); Phone p = l.p; Watch w = l.w;
        SapService notif = p.svc(NOTIF);

        // A request on a session number the phone already uses is refused (Samsung's "Session ID collision").
        int taken = l.bcmSid;                                                   // in use: bcmservice
        ConnRequest clash = new ConnRequest(); clash.acceptorId = l.phoneNotifAgent; clash.initiatorId = NOTIF_CONSUMER; clash.profile = NOTIF;
        clash.channels.add(new ChannelReq(taken, 104, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
        w.framed(SapProtocol.FRAME_DATA, SapProtocol.DEFAULT_SESSION, clash.toBytes());
        byte[] m = w.nextControl(SapProtocol.MSG_SERVICE_CONN_CREATE_RSP, WAIT);
        ok("a session number clash is refused with status 1", m != null && ConnResponse.parse(m).status == 1);
        ok("... and not reported as connected", p.connected.poll(200, TimeUnit.MILLISECONDS) == null);

        int sid = openNotification(l);

        // watch -> phone: encrypted, acknowledged, a duplicate delivered once
        byte[] hello = "hello from the watch".getBytes(StandardCharsets.UTF_8);
        int seq = w.sessions.get(sid).outSeq;
        WSess ws = w.sessions.get(sid);
        byte[] frame = SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, ws.cipher.encrypt(hello));
        w.sendFrame(sid, ws.outSeq++, frame);
        Msg got = p.data.poll(WAIT, TimeUnit.MILLISECONDS);
        ok("watch -> phone: decrypted and delivered", got != null && Arrays.equals(got.data, hello) && NOTIF.equals(got.profile));
        ok("watch -> phone: the phone acknowledges the frame", w.acked(sid, seq, WAIT));
        w.sendFrame(sid, seq, frame);                                           // the same frame again
        ok("watch -> phone: a duplicate frame is not delivered again", p.data.poll(500, TimeUnit.MILLISECONDS) == null);

        // watch -> phone: a big message in pieces, each compressed then encrypted
        byte[] big = text("watch", 6000);
        w.send(sid, big, true, true);
        got = p.data.poll(WAIT, TimeUnit.MILLISECONDS);
        ok("watch -> phone: pieces decrypted, inflated and put back together", got != null && Arrays.equals(got.data, big));

        // phone -> watch: secure and plain, as Samsung's secureSend and send
        p.c.send(notif, 104, "secret".getBytes(StandardCharsets.UTF_8), true);
        Msg wm = w.nextMsg(sid, WAIT);
        ok("phone -> watch: secure send encrypted (0x04)", wm != null && "secret".equals(wm.text()) && (wm.flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0);
        p.c.send(notif, 104, "plain".getBytes(StandardCharsets.UTF_8), false);
        wm = w.nextMsg(sid, WAIT);
        ok("phone -> watch: plain send not encrypted", wm != null && "plain".equals(wm.text()) && (wm.flags & SapProtocol.MSGFLAG_ENCRYPTED) == 0);

        // phone -> watch: a big message, split by the watch's SSDU; its first piece lost, NAKed, sent again
        byte[] bigOut = text("phone", 5000);
        w.dropNextOn = sid;
        p.c.send(notif, 104, bigOut, true);
        wm = w.nextMsg(sid, WAIT);
        ok("phone -> watch: a lost piece is NAKed", w.naks.get() > 0);
        ok("phone -> watch: resent, and the message arrives whole", wm != null && Arrays.equals(wm.data, bigOut));
        ok("phone -> watch: pieces compressed and encrypted", wm != null && (wm.flags & SapProtocol.MSGFLAG_COMPRESSED) != 0 && (wm.flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0);
        ok("no data on a session the watch doesn't know", w.unknown.isEmpty());
    }

    @Test public void phoneOpensWatchClosesLinkEnds() throws Exception {
        Link l = connect(); Phone p = l.p; Watch w = l.w;
        int notifSid = openNotification(l);
        SapService alarm = p.svc(ALARM);

        // the phone pushes on a service the watch never opened (a ringing alarm): it opens it itself,
        // addressed to the watch's consumer from discovery; a refusal is retried once with new numbers
        byte[] ring = "{\"msgId\":\"alarm\"}".getBytes(StandardCharsets.UTF_8);
        AtomicReference<Throwable> sendErr = new AtomicReference<>();
        Thread push = new Thread(() -> { try { p.c.send(alarm, alarm.channelId, ring, false); } catch (Throwable e) { sendErr.set(e); } }, "push");
        push.start();
        ConnRequest q = w.nextOpen(WAIT);
        ok("the phone opens /system/alarm to the watch's alarm consumer", q != null && ALARM.equals(q.profile) && q.acceptorId == ALARM_CONSUMER && q.initiatorId == alarm.agentId);
        if (q == null) return;
        w.respond(q, 1, false);
        ConnRequest q2 = w.nextOpen(WAIT);
        ok("refused: the phone asks once more", q2 != null && ALARM.equals(q2.profile));
        if (q2 == null) return;
        w.accept(q2, true);
        Msg wm = w.nextMsg(q2.channels.get(0).sessionId, WAIT);
        push.join(WAIT);
        ok("the push arrives once the watch accepted (" + sendErr.get() + ")", sendErr.get() == null && wm != null && Arrays.equals(wm.data, ring));
        ok("... plain, as asked", wm != null && (wm.flags & SapProtocol.MSGFLAG_ENCRYPTED) == 0);
        ok("the phone's listener hears of the connection it opened", ALARM.equals(p.connected.poll(WAIT, TimeUnit.MILLISECONDS)));

        // the watch closes its NotificationService connection: answered, only that one closed
        w.framed(SapProtocol.FRAME_DATA, SapProtocol.DEFAULT_SESSION, SapMessages.termRequest(l.phoneNotifAgent, NOTIF_CONSUMER, NOTIF));
        byte[] t = w.nextControl(SapProtocol.MSG_SERVICE_CONN_TERM_RSP, WAIT);
        ok("termination answered with status 0", t != null && (t[t.length - 1] & 0xFF) == 0);
        ok("the listener hears NotificationService closed", (NOTIF + " provider").equals(p.closed.poll(WAIT, TimeUnit.MILLISECONDS)));
        ok("NotificationService no longer connected", !p.c.isServiceConnected(p.svc(NOTIF)));
        ok("the alarm connection stays", p.c.isServiceConnected(alarm));
        ok("nothing else closed", p.closed.poll(200, TimeUnit.MILLISECONDS) == null);
        w.sendFrame(notifSid, w.sessions.get(notifSid).outSeq++, SapMessages.withFlags(0, "late".getBytes(StandardCharsets.UTF_8)));
        ok("data on the closed session is not delivered", p.data.poll(300, TimeUnit.MILLISECONDS) == null);

        // the watch goes away: the phone's listener hears it exactly once
        w.sock.close();
        ok("link end reported", p.down.await(WAIT, TimeUnit.MILLISECONDS));
        Thread.sleep(300);
        eq("link end reported once", p.disconnects.get(), 1);
        ok("the connection is no longer running", !p.c.isRunning());
    }

    @Test public void unansweredOpenTimesOutAndALateAcceptIsClosed() throws Exception {
        Link l = connect(); Phone p = l.p; Watch w = l.w;
        SapService alarm = p.svc(ALARM);
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread opener = new Thread(() -> { try { p.c.openService(alarm, 600); } catch (Throwable e) { err.set(e); } }, "opener");
        opener.start();
        ConnRequest q = w.nextOpen(WAIT);
        ok("the phone asks to open /system/alarm", q != null && ALARM.equals(q.profile));
        if (q == null) return;
        opener.join(WAIT);
        ok("no answer: the open fails with an IOException (" + err.get() + ")", err.get() instanceof IOException && String.valueOf(err.get().getMessage()).contains("did not answer"));
        ok("... and it is not connected", !p.c.isServiceConnected(alarm));
        w.accept(q, true);                                                       // the watch answers after all
        byte[] t = w.nextControl(SapProtocol.MSG_SERVICE_CONN_TERM_REQ, WAIT);
        ConnRequest term = t == null ? null : SapMessages.parseTermRequest(t);
        ok("a late accept is closed again by the phone", term != null && ALARM.equals(term.profile) && term.acceptorId == ALARM_CONSUMER && term.initiatorId == alarm.agentId);
        ok("... and never reported as connected", !p.c.isServiceConnected(alarm) && p.connected.poll(200, TimeUnit.MILLISECONDS) == null);
    }

    /** Readable, compressible text of n bytes. */
    private static byte[] text(String tag, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; b.length() < n; i++) b.append(tag).append(' ').append(i).append(" lorem ipsum notification body; ");
        return b.substring(0, n).getBytes(StandardCharsets.UTF_8);
    }
}
