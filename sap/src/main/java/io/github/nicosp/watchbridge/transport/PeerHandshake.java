package io.github.nicosp.watchbridge.transport;

import io.github.nicosp.watchbridge.transport.SapMessages.PeerDescription;
import io.github.nicosp.watchbridge.transport.SapMessages.TlvPd;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The raw-phase peer-description handshake for the watches Samsung no longer
 * supports (Tizen: Gear 2 / Gear S..S3 / Gear Sport / Galaxy Watch / Active /
 * Active2 / Watch3), mirroring Samsung Accessory Service's state machines:
 *
 *  Phone waits (t0.n, WAITING_FOR_PD) — flavour picked by the watch's first byte:
 *    5   classic  -> 6; if watch version >= 769 the watch then sends 9 (success)
 *                    or 8 <code> (error)                     [all Tizen watches]
 *    19  3.3 probe -> 22 status 3 ("no cache"); watch -> 20 offer -> 21 answer
 *    20  3.3 offer -> 21 answer                  [late Tizen watches, v >= 771]
 *    1/2 2.x probe/offer -> offer/answer/4 status    [kept; device unconfirmed]
 *  Phone opens the link (t0.z) and the watch stays silent:
 *    we send classic 5 -> watch 6 -> if watch version >= 769 we send 9.
 *
 * Deliberately NOT supported (still-supported or non-watch accessories), refused
 * with a clear reason: '0' legacy text (Samsung's S-Band), and SAP-Lite
 * accessories (config codes 1..3, e.g. fitness bands — their own lite framing).
 * Anything else fails with {@link Rejected}, never a hang or a misparse.
 */
public final class PeerHandshake {

    /** Raw-phase transport: one frame in/out. read() returns null on timeout (ms > 0). */
    public interface Link {
        byte[] read(long timeoutMs) throws IOException;
        void write(byte[] frame) throws IOException;
    }

    /** The watch can't be (or isn't currently) served. permanent = retrying won't help. */
    public static final class Rejected extends IOException {
        public final boolean permanent;
        public Rejected(String msg, boolean permanent) { super(msg); this.permanent = permanent; }
    }

    /** What the rest of the stack needs after the handshake. */
    public static final class Result {
        public String flavour;
        public int peerVersion, version, clMode, tlMode, authMode = SapProtocol.AUTH_MODE_SECURE;
        public int csdu = SapProtocol.PHONE_CSDU, ssdu = SapProtocol.PHONE_SSDU, compression;
        public long apdu = SapProtocol.PHONE_APDU;
        public String product = "", name = "", uniqueId;
        /** Service counts from the peer descriptions (-1: the watch sent none), and the phone's role in
         *  Samsung's terms: 1 when the watch described itself first, 2 when the phone did. They decide
         *  who starts capability discovery from version 771 (Samsung I.g.i, setSelectiveSyncInitiator). */
        public int peerServiceCount = -1, localServiceCount = -1, role = 1;
        /** A frame read while waiting for an optional message (e.g. a v1 auth REQUEST). */
        public byte[] pending;
        public boolean needsAuth() { return !SapProtocol.skipAuth(version, authMode); }
        public int lengthSize()    { return SapProtocol.lengthSize(version, csdu); }   // always 2 for watches
        public boolean crc()       { return SapProtocol.crcEnabled(version, clMode); }
        @Override public String toString() {
            return flavour + " peerVersion=" + peerVersion + " version=" + version + " cl=" + clMode + " tl=" + tlMode
                + " auth=" + authMode + " csdu=" + csdu + " compression=" + compression + " product=" + product
                + " name=" + name + " needsAuth=" + needsAuth() + " lengthSize=" + lengthSize() + " crc=" + crc();
        }
    }

    public static final int SUCCESS = 9, ERROR = 8, LEGACY = '0';
    public static final long INITIATOR_WAIT_MS = 1500, CONFIRM_WAIT_MS = 2000, REPLY_WAIT_MS = 10000;

    private final String product, manufacturer, name, uniqueId, btAddress;
    private final int serviceCount;
    private Consumer<String> log = s -> {};
    long firstWaitMs = INITIATOR_WAIT_MS, confirmWaitMs = CONFIRM_WAIT_MS, replyWaitMs = REPLY_WAIT_MS;

    public PeerHandshake(String product, String manufacturer, String name, String uniqueId, String btAddress, int serviceCount) {
        this.product = product; this.manufacturer = manufacturer; this.name = name;
        this.uniqueId = uniqueId; this.btAddress = btAddress; this.serviceCount = serviceCount;
    }
    public PeerHandshake setLog(Consumer<String> l) { this.log = l; return this; }
    /** Tests: shrink the optional-message timeouts. */
    public PeerHandshake setTimeouts(long first, long confirm, long reply) { firstWaitMs = first; confirmWaitMs = confirm; replyWaitMs = reply; return this; }

    /** @param weOpened true if the phone opened the RFCOMM link (then it may speak first). */
    public Result run(Link l, boolean weOpened) throws IOException {
        byte[] m = l.read(weOpened ? firstWaitMs : 0);
        if (m == null) return initiateClassic(l);
        if (m.length == 0) throw new Rejected("empty peer description", false);
        int t = m[0] & 0xFF;
        try {
            switch (t) {
                case 5:      return acceptClassic(l, m, true);
                case LEGACY: throw new Rejected("not a Tizen watch: legacy text peer description (Samsung S-Band accessory)", true);
                case 1:      return acceptProbe2x(l, m);
                case 2:      return acceptOffer2x(l, m);
                case 19:     return acceptProbe33(l, m);
                case 20:     return acceptOffer33(l, m);
                case ERROR:  throw errorFrom(m);
                default:
                    throw new Rejected("unsupported watch: unknown peer-description type " + t
                            + " (Tizen watches use 5, 19 or 20)", true);
            }
        } catch (Rejected r) {
            throw r;
        } catch (RuntimeException e) {          // malformed bytes -> graceful, not a crash
            throw new Rejected("malformed peer description (type " + t + "): " + e, false);
        }
    }

    // ------------------------------------------------------------------ classic
    private Result acceptClassic(Link l, byte[] m, boolean expectConfirm) throws IOException {
        PeerDescription p = PeerDescription.parse(m);
        PeerDescription rep = p.reply(product, manufacturer, name, "SWatch", uniqueId, serviceCount);
        if (!expectConfirm) rep.trailer = false;            // Samsung flavour 0 (legacy chain)
        l.write(rep.toBytes());
        Result r = classicResult(p, rep, expectConfirm ? "classic" : "legacy+classic");
        if (expectConfirm && SapVersion.classicConfirm(p.protocolVersion)) {
            byte[] f = l.read(confirmWaitMs);
            if (f == null) log.accept("no success confirmation (9) from watch; continuing");
            else if (f.length > 0 && (f[0] & 0xFF) == SUCCESS) log.accept("watch confirmed peer description (9)");
            else if (f.length > 0 && (f[0] & 0xFF) == ERROR) throw errorFrom(f);
            else r.pending = f;                             // e.g. v1 auth REQUEST — hand on
        }
        return r;
    }

    private Result initiateClassic(Link l) throws IOException {
        log.accept("watch silent; phone sends classic peer description (5)");
        PeerDescription own = PeerDescription.phoneOwn(5, product, manufacturer, name, uniqueId, serviceCount);
        l.write(own.toBytes());
        byte[] m = l.read(replyWaitMs);
        if (m == null) throw new Rejected("no peer-description reply from watch", false);
        int t = m[0] & 0xFF;
        if (t == ERROR) throw errorFrom(m);
        if (t != 6 && t != 7) throw new Rejected("unexpected reply to our peer description: type " + t, false);
        PeerDescription w = PeerDescription.parse(m);
        if (t == 7 || w.status != 0) throw new Rejected("watch rejected our peer description (status " + w.status + ")", true);
        PeerDescription neg = w.reply(product, manufacturer, name, "SWatch", uniqueId, serviceCount);   // same min() rules
        Result r = classicResult(w, neg, "classic(phone-initiated)");
        r.role = 2;
        if (SapVersion.classicConfirm(w.protocolVersion)) l.write(new byte[]{ SUCCESS });
        return r;
    }

    private static Result classicResult(PeerDescription p, PeerDescription neg, String flavour) {
        Result r = new Result();
        r.flavour = flavour; r.peerVersion = p.protocolVersion; r.version = SapProtocol.negotiateVersion(p.protocolVersion);
        r.clMode = neg.clMode; r.tlMode = neg.tlMode; r.authMode = SapProtocol.AUTH_MODE_SECURE;
        r.apdu = neg.apdu; r.ssdu = neg.ssdu; r.csdu = SapProtocol.PHONE_CSDU; r.compression = neg.compression == 1 ? 1 : 0;
        r.product = p.product; r.name = p.name; r.uniqueId = p.uniqueId; r.peerServiceCount = p.serviceCount;
        return r;
    }

    // ---------------------------------------------------------------- TLV / 2.x
    private Result acceptProbe2x(Link l, byte[] m) throws IOException {
        TlvPd probe = TlvPd.parse(m);
        if (!SapVersion.supported(probe.version)) {
            l.write(result(4, 3)); throw new Rejected("watch protocol version " + probe.version + " too old", true);
        }
        TlvPd offer = own(2);
        offer.version = Math.min(offer.version, probe.version);
        List<Integer> all = new ArrayList<>();
        for (int x : TlvPd.NEGOTIABLE) all.add(x);
        for (int x : TlvPd.FEATURES) all.add(x);
        offer.tlvs = all;
        l.write(offer.toBytes());
        byte[] f = l.read(replyWaitMs);
        if (f == null) throw new Rejected("no answer to our offer", false);
        int t = f[0] & 0xFF;
        if (t == 4) {
            TlvPd st = TlvPd.parse(f);
            if (st.status != 0) throw new Rejected("watch rejected our offer (status " + st.status + ")", true);
            return tlvResult("2.x", probe.version, offer, probe);
        }
        if (t != 3) throw new Rejected("unexpected message " + t + " after our offer", false);
        TlvPd ans = TlvPd.parse(f);
        Neg n = negotiate(ans, Math.min(SapProtocol.PHONE_PROTOCOL_VERSION, probe.version));
        l.write(result(4, n.ok ? 0 : 3));
        if (!n.ok) throw new Rejected("incompatible link modes in watch's answer (cl/tl/auth)", true);
        return tlvResult("2.x", probe.version, n.pd, ans);
    }

    private Result acceptOffer2x(Link l, byte[] m) throws IOException {
        TlvPd w = TlvPd.parse(m);
        if (w.configCode != 0) {                                  // Samsung: lite devices refused here
            l.write(result(4, 3));
            throw new Rejected(liteReason(w.configCode), true);
        }
        if (!SapVersion.supported(w.version)) { l.write(result(4, 3)); throw new Rejected("watch protocol version " + w.version + " too old", true); }
        Neg n = negotiate(w, w.version);
        l.write(result(4, 0));                                   // Samsung accepts regardless of mode mismatch
        if (!n.ok) log.accept("warning: watch's link modes differ from ours; using negotiated values");
        return tlvResult("2.x", w.version, n.pd, w);
    }

    // ---------------------------------------------------------------- TLV / 3.3
    private Result acceptProbe33(Link l, byte[] m) throws IOException {
        TlvPd probe = TlvPd.parse(m);
        if (!SapVersion.supported(probe.version)) {
            l.write(result(22, 1)); throw new Rejected("watch protocol version " + probe.version + " too old", true);
        }
        l.write(result(22, 3));                                  // no cached record -> ask for a full offer
        byte[] f = l.read(replyWaitMs);
        if (f == null) throw new Rejected("watch sent no offer after our 'no cache' status", false);
        int t = f[0] & 0xFF;
        if (t == ERROR) throw errorFrom(f);
        if (t != 20) throw new Rejected("unexpected message " + t + " after probe status", false);
        return acceptOffer33(l, f);
    }

    private Result acceptOffer33(Link l, byte[] m) throws IOException {
        TlvPd w = TlvPd.parse(m);
        if (TlvPd.isLite(w.configCode)) throw new Rejected(liteReason(w.configCode), true);
        if (!SapVersion.supported(w.version)) throw new Rejected("watch protocol version " + w.version + " too old", true);
        Neg n = negotiate(w, w.version);
        n.pd.type = 21;
        l.write(n.pd.toBytes());
        if (!n.ok) log.accept("warning: watch's link modes differ from ours; using negotiated values");
        return tlvResult("3.3", w.version, n.pd, w);
    }

    // ------------------------------------------------------------ negotiation
    static final class Neg { TlvPd pd; boolean ok = true; }

    /** Samsung s0.i.h (cases 2..4): min() numerics, counter-offer list, mode ANDs. */
    Neg negotiate(TlvPd w, int peerVersion) {
        Neg n = new Neg(); TlvPd a = own(3); n.pd = a;
        a.version = (a.version > peerVersion && SapVersion.supported(peerVersion)) ? peerVersion : a.version;
        if (a.clMode != w.clMode) { if (w.clMode == 1) n.ok = false; a.clMode = 0; }
        if (a.tlMode != w.tlMode) { a.tlMode &= w.tlMode; if (a.tlMode != w.tlMode) n.ok = false; }
        if (a.authMode != w.authMode) { a.authMode &= w.authMode; if (a.authMode != w.authMode) n.ok = false; }
        List<Integer> counter = new ArrayList<>();
        // (SAP-Lite accessories are refused before this point; watches never carry CSDU)
        if (a.apdu >= w.apdu) a.apdu = w.apdu; else counter.add(1);
        if (a.ssdu >= w.ssdu) a.ssdu = w.ssdu; else counter.add(2);
        if (a.sessions >= w.sessions) a.sessions = w.sessions; else counter.add(3);
        if (a.timeout >= w.timeout) a.timeout = w.timeout; else counter.add(4);
        if (a.tlWindow >= w.tlWindow) a.tlWindow = w.tlWindow; else counter.add(5);
        a.compression = (w.compression == 1) ? 1 : 0;           // min(ours 1, watch's); absent = 0
        a.tlvs = counter;
        return n;
    }

    private TlvPd own(int type) {
        TlvPd a = new TlvPd();
        a.type = type; a.version = SapProtocol.PHONE_PROTOCOL_VERSION; a.sw = 255; a.configCode = 0; a.uniqueId = uniqueId;
        a.clMode = SapProtocol.PHONE_CL_MODE; a.tlMode = SapProtocol.PHONE_TL_MODE; a.authMode = SapProtocol.AUTH_MODE_SECURE;
        a.product = product; a.manufacturer = manufacturer; a.name = name; a.profile = "SWatch";
        a.devCategory = 0; a.compression = 1; a.serviceCount = serviceCount;
        return a;
    }

    private static byte[] result(int type, int status) {
        TlvPd r = new TlvPd(); r.type = type; r.version = SapProtocol.PHONE_PROTOCOL_VERSION; r.sw = 255; r.status = status;
        return r.toBytes();
    }

    private static Result tlvResult(String flavour, int peerVersion, TlvPd neg, TlvPd watch) {
        Result r = new Result();
        r.flavour = flavour; r.peerVersion = peerVersion; r.version = neg.version;
        r.clMode = neg.clMode; r.tlMode = neg.tlMode; r.authMode = neg.authMode;
        r.apdu = neg.apdu; r.ssdu = neg.ssdu; r.csdu = neg.csdu; r.compression = neg.compression == 1 ? 1 : 0;
        r.uniqueId = watch.uniqueId; r.product = watch.product; r.name = watch.name; r.peerServiceCount = watch.serviceCount;
        return r;
    }

    private static String liteReason(int config) {
        return "not a Tizen watch: SAP-Lite accessory (config " + config + ", e.g. a fitness band) — out of scope";
    }

    // ------------------------------------------------------------------ errors
    /** Watch-sent error [8][code] (Samsung WAIT_FOR_SUCCESS_CONFIRMATION). */
    static Rejected errorFrom(byte[] f) {
        int code = f.length > 1 ? f[1] & 0xFF : -1;
        switch (code) {
            case 0:  return new Rejected("watch refused: device category not allowed", true);
            case 1:  return new Rejected("watch refused: it already has its maximum number of phone connections", false);
            case 2:  return new Rejected("watch refused: another connection is in progress", false);
            case 3:  return new Rejected("watch refused: incompatible protocol version", true);
            default: return new Rejected("watch refused the connection (error " + code + ")", false);
        }
    }
}
