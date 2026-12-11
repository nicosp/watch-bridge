package io.github.nicosp.watchbridge.transport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure (no Android) encoders/decoders for every SAP message the phone handles.
 * Layouts VERIFIED against sapd (sap/saprotocol.cc) and Samsung Accessory Service.
 * All multi-byte fields are big-endian. Unit-tested in sap/test.
 */
public final class SapMessages {
    private SapMessages() {}

    // ------------------------------------------------------------------ helpers
    static final class W {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        W u8(int v)  { b.write(v & 0xFF); return this; }
        W u16(int v) { b.write((v >> 8) & 0xFF); b.write(v & 0xFF); return this; }
        W u32(long v){ u16((int) (v >> 16)); u16((int) v); return this; }
        W str(String s) { byte[] x = s.getBytes(StandardCharsets.UTF_8); b.write(x, 0, x.length); b.write(';'); return this; }
        W raw(byte[] x) { b.write(x, 0, x.length); return this; }
        byte[] bytes() { return b.toByteArray(); }
    }
    static final class R {
        final byte[] a; int p;
        R(byte[] a, int p) { this.a = a; this.p = p; }
        int u8()  { return a[p++] & 0xFF; }
        int u16() { int v = ((a[p] & 0xFF) << 8) | (a[p + 1] & 0xFF); p += 2; return v; }
        long u32(){ long v = ((long) u16() << 16) | u16(); return v; }
        String str() {
            int s = p; while (a[p] != ';') p++;
            String r = new String(a, s, p - s, StandardCharsets.UTF_8); p++; return r;
        }
        boolean more() { return p < a.length; }
        byte[] rest() { byte[] r = new byte[a.length - p]; System.arraycopy(a, p, r, 0, r.length); p = a.length; return r; }
    }

    // --------------------------------------------------- peer description (raw)
    /**
     * Peer description, classic flavour (message types 5/6/7), exactly as Samsung's
     * parser h0.b.F and serializer h0.b.j (Accessory Service; flavour chosen by the
     * first byte in t0.n.h: 5..7 -> classic):
     *   u8 type, u16 protocolVersion, u16 swVersion,
     *   [u8 status            — type 6/7 only; 1 = rejected],
     *   u8 configCode         (device class; Samsung phone sends 2),
     *   u32 APDU, u16 SSDU, u16 sessions, u16 timeout, u8 tlMode, u16 tlWindow, u8 clMode,
     *   4 x ';'-terminated strings (product, manufacturer, name, profile; max 32 each),
     *   then, gated on THIS message's protocolVersion:
     *     >=518: 36-byte unique id (UUID text)   >=769: u8 devCategory
     *     >=771: u8 compression (1=on), u8 service-profile count.
     * There is NO CSDU and NO authMode field in this flavour (the TLV flavour 1..4 has
     * them). Every field after the strings is optional (Samsung bounds-checks).
     */
    public static final class PeerDescription {
        public int type, protocolVersion, softwareVersion, status, configCode;
        public long apdu; public int ssdu, sessions, timeout, tlMode, tlWindow, clMode;
        public String product = "", manufacturer = "", name = "", profile = "";
        public String uniqueId;                 // null if absent
        public int devCategory = -1, compression = -1, serviceCount = -1;
        /** false = omit devCategory/compression/count (Samsung flavour-0 reply, legacy chain). */
        public boolean trailer = true;

        /** The phone's own classic description (Samsung s0.i.g case 1) — used as the
         *  type-5 request when WE open the link, and as the base for replies. */
        public static PeerDescription phoneOwn(int type, String product, String manufacturer, String name,
                                               String uniqueId, int serviceCount) {
            PeerDescription r = new PeerDescription();
            r.type = type; r.status = 0; r.configCode = SapProtocol.PHONE_CONFIG_CODE;
            r.protocolVersion = SapProtocol.PHONE_PROTOCOL_VERSION; r.softwareVersion = SapProtocol.PHONE_SW_VERSION;
            r.apdu = SapProtocol.PHONE_APDU; r.ssdu = SapProtocol.PHONE_SSDU; r.sessions = SapProtocol.PHONE_SESSIONS;
            r.timeout = SapProtocol.PHONE_TIMEOUT; r.tlMode = SapProtocol.PHONE_TL_MODE; r.tlWindow = SapProtocol.PHONE_TL_WINDOW;
            r.clMode = SapProtocol.PHONE_CL_MODE; r.product = product; r.manufacturer = manufacturer; r.name = name;
            r.profile = "SWatch"; r.uniqueId = uniqueId; r.devCategory = 0; r.compression = 1; r.serviceCount = serviceCount;
            return r;
        }

        public static PeerDescription parse(byte[] m) {
            R r = new R(m, 0);
            PeerDescription d = new PeerDescription();
            d.type = r.u8(); d.protocolVersion = r.u16(); d.softwareVersion = r.u16();
            if (d.type == 6 || d.type == 7) d.status = r.u8();
            if (d.type == 7) return d;
            d.configCode = r.u8();
            d.apdu = r.u32(); d.ssdu = r.u16(); d.sessions = r.u16(); d.timeout = r.u16();
            d.tlMode = r.u8(); d.tlWindow = r.u16(); d.clMode = r.u8();
            d.product = r.str(); d.manufacturer = r.str(); d.name = r.str(); d.profile = r.str();
            int v = d.protocolVersion;
            if (SapVersion.hasUniqueId(v) && r.p + 36 <= m.length) { d.uniqueId = new String(m, r.p, 36, StandardCharsets.UTF_8); r.p += 36; }
            if (SapVersion.hasDeviceCategory(v) && r.p < m.length) d.devCategory = r.u8();
            if (SapVersion.hasCompressionFields(v) && r.p < m.length) d.compression = r.u8();
            if (SapVersion.hasCompressionFields(v) && r.p < m.length) d.serviceCount = r.u8();
            return d;
        }

        /** Phone reply, as Samsung's classic flavour (s0.i.g case 1 + negotiation s0.i.h):
         *  our own version/sw, config code 2, numerics = min(ours, watch's),
         *  tlMode kept only if equal, clMode = min, compression = 1 only if the
         *  watch offered 1 (Samsung: phone 1 & watch 0 -> 0). */
        public PeerDescription reply(String product, String manufacturer, String name, String profile,
                                     String uniqueId, int serviceCount) {
            PeerDescription r = new PeerDescription();
            r.type = SapProtocol.PEER_DESC_RESPONSE; r.status = 0; r.configCode = SapProtocol.PHONE_CONFIG_CODE;
            r.protocolVersion = SapProtocol.PHONE_PROTOCOL_VERSION; r.softwareVersion = SapProtocol.PHONE_SW_VERSION;
            r.apdu = Math.min(SapProtocol.PHONE_APDU, apdu); r.ssdu = Math.min(SapProtocol.PHONE_SSDU, ssdu);
            r.sessions = Math.min(SapProtocol.PHONE_SESSIONS, sessions); r.timeout = Math.min(SapProtocol.PHONE_TIMEOUT, timeout);
            r.tlMode = (tlMode == SapProtocol.PHONE_TL_MODE) ? tlMode : 0;
            r.tlWindow = Math.min(SapProtocol.PHONE_TL_WINDOW, tlWindow);
            r.clMode = Math.min(SapProtocol.PHONE_CL_MODE, clMode);
            r.product = product; r.manufacturer = manufacturer; r.name = name; r.profile = profile;
            r.uniqueId = uniqueId; r.devCategory = 0; r.compression = (compression == 1) ? 1 : 0; r.serviceCount = serviceCount;
            return r;
        }

        public byte[] toBytes() {
            W w = new W().u8(type).u16(protocolVersion).u16(softwareVersion);
            if (type == 6 || type == 7) w.u8(status);
            if (type == 7) return w.bytes();
            w.u8(configCode).u32(apdu).u16(ssdu).u16(sessions).u16(timeout).u8(tlMode).u16(tlWindow).u8(clMode);
            w.str(cap32(product)).str(cap32(manufacturer)).str(cap32(name)).str(profile);
            if (uniqueId != null) {
                byte[] u = Arrays.copyOf(uniqueId.getBytes(StandardCharsets.UTF_8), 36); w.raw(u);
            }
            if (trailer && SapVersion.hasDeviceCategory(protocolVersion)) w.u8(Math.max(devCategory, 0));
            if (trailer && SapVersion.hasCompressionFields(protocolVersion)) w.u8(Math.max(compression, 0)).u8(Math.max(serviceCount, 0));
            return w.bytes();
        }
        private static String cap32(String x) { return x.length() > 32 ? x.substring(0, 32) : x; }
    }

    // ------------------------------------------- peer description, TLV flavours
    /**
     * TLV peer description (Samsung f0.a.a0/b0/Y parsers, f0.a.o/p/m serializers),
     * used by message types 1..4 ("2.x") and 19..22 ("3.3"):
     *   PROBE   1/19: u8 type, u16 version, 36-byte unique id
     *   OFFER   2/20, ANSWER 3/21: u8 type, u16 version, u16 sw, u8 configCode,
     *           [36-byte id: types 2, 20, 21 only], u8 modes (tl<<4 | auth<<2 | cl),
     *           then LITE (configCode 1..3 && version>=1025; SAP-Lite accessories, parsed only to refuse them):
     *               u16 CSDU, u32 APDU, 16B product, 16B manufacturer, 16B name (NUL-padded)
     *           else u8 count, count x TLV: 1 APDU u32 | 2 SSDU u16 | 3 sessions u16 |
     *               4 timeout u16 | 5 tlWindow u16 | 6..9 product/manufacturer/name/profile
     *               (u8 len + bytes) | 10 devCategory u8 | 11 compression u8 | 12 svc count u8
     *   RESULT  4/22: u8 type, u16 version, u16 sw, u8 status
     *           (4: 0 ok, 3 reject; 22: 0 accept cached, 1 version, 3 no cache, 5 config changed)
     * Absent numerics take Samsung's defaults (APDU 2097152, SSDU/CSDU 65531, ...).
     */
    public static final class TlvPd {
        public static final int[] NEGOTIABLE = {1, 3, 4, 2, 5, 11}, FEATURES = {8, 7, 6, 10, 9, 12};
        public int type, version, sw, configCode, status;
        public String uniqueId;
        public int clMode, authMode, tlMode;
        public long apdu = SapProtocol.PHONE_APDU;
        public int ssdu = SapProtocol.PHONE_SSDU, csdu = SapProtocol.PHONE_CSDU, sessions = SapProtocol.PHONE_SESSIONS,
                   timeout = SapProtocol.PHONE_TIMEOUT, tlWindow = SapProtocol.PHONE_TL_WINDOW;
        public String product = "", manufacturer = "", name = "", profile = "";
        public int devCategory = -1, compression = -1, serviceCount = -1;
        /** TLV tags to write (null/empty -> count 0). */
        public List<Integer> tlvs;

        public static boolean isLite(int configCode) { return configCode >= 1 && configCode <= 3; }
        public boolean lite() { return isLite(configCode) && SapVersion.shortLengths(version); }
        static boolean hasId(int t) { return t == 2 || t == 20 || t == 21; }

        public static TlvPd parse(byte[] m) {
            R r = new R(m, 0); TlvPd d = new TlvPd();
            d.type = r.u8(); d.version = r.u16();
            if (d.type == 1 || d.type == 19) { d.uniqueId = fixed(m, r, 36); return d; }
            d.sw = r.u16();
            if (d.type == 4 || d.type == 22) { d.status = r.u8(); return d; }
            d.configCode = r.u8();
            if (hasId(d.type)) d.uniqueId = fixed(m, r, 36);
            int modes = r.u8(); d.clMode = modes & 3; d.authMode = (modes >> 2) & 3; d.tlMode = (modes >> 4) & 7;
            if (d.lite()) {
                d.csdu = r.u16(); d.apdu = r.u32();
                d.product = fixed(m, r, 16); d.manufacturer = fixed(m, r, 16); d.name = fixed(m, r, 16);
            } else {
                int n = r.more() ? r.u8() : 0;
                for (int i = 0; i < n && r.more(); i++) {
                    int tag = r.u8();
                    switch (tag) {
                        case 1: d.apdu = r.u32(); break;
                        case 2: d.ssdu = r.u16(); break;
                        case 3: d.sessions = r.u16(); break;
                        case 4: d.timeout = r.u16(); break;
                        case 5: d.tlWindow = r.u16(); break;
                        case 6: d.product = lenStr(m, r); break;
                        case 7: d.manufacturer = lenStr(m, r); break;
                        case 8: d.name = lenStr(m, r); break;
                        case 9: d.profile = lenStr(m, r); break;
                        case 10: d.devCategory = r.u8(); break;
                        case 11: d.compression = r.u8(); break;
                        case 12: d.serviceCount = r.u8(); break;
                        default: break;                         // unknown tag: Samsung skips the tag byte only
                    }
                }
            }
            if (d.apdu == 0) d.apdu = SapProtocol.PHONE_APDU;
            if (d.ssdu == 0) d.ssdu = SapProtocol.PHONE_SSDU;
            if (d.csdu == 0) d.csdu = SapProtocol.PHONE_CSDU;
            return d;
        }

        public byte[] toBytes() {
            W w = new W().u8(type).u16(version);
            if (type == 1 || type == 19) return w.raw(pad(uniqueId, 36)).bytes();
            w.u16(sw);
            if (type == 4 || type == 22) return w.u8(status).bytes();
            w.u8(configCode);
            if (hasId(type)) w.raw(pad(uniqueId, 36));
            w.u8((tlMode << 4) | (authMode << 2) | clMode);
            if (lite()) {
                w.u16(csdu).u32(apdu).raw(pad(product, 16)).raw(pad(manufacturer, 16)).raw(pad(name, 16));
                return w.bytes();
            }
            List<Integer> t = tlvs == null ? Collections.emptyList() : tlvs;
            w.u8(t.size());
            for (int tag : t) {
                w.u8(tag);
                switch (tag) {
                    case 1: w.u32(apdu); break;
                    case 2: w.u16(ssdu); break;
                    case 3: w.u16(sessions); break;
                    case 4: w.u16(timeout); break;
                    case 5: w.u16(tlWindow); break;
                    case 6: lenStr(w, product); break;
                    case 7: lenStr(w, manufacturer); break;
                    case 8: lenStr(w, name); break;
                    case 9: lenStr(w, profile); break;
                    case 10: w.u8(Math.max(devCategory, 0)); break;
                    case 11: w.u8(Math.max(compression, 0)); break;
                    case 12: w.u8(Math.max(serviceCount, 0)); break;
                    default: break;
                }
            }
            return w.bytes();
        }

        private static String fixed(byte[] m, R r, int n) {
            int end = Math.min(r.p + n, m.length), z = r.p;
            while (z < end && m[z] != 0) z++;
            String v = new String(m, r.p, z - r.p, StandardCharsets.UTF_8); r.p = end; return v;
        }
        private static String lenStr(byte[] m, R r) {
            int n = r.u8(); String v = new String(m, r.p, Math.min(n, m.length - r.p), StandardCharsets.UTF_8); r.p += n; return v;
        }
        private static void lenStr(W w, String v) {
            byte[] b = v.getBytes(StandardCharsets.UTF_8); int n = Math.min(b.length, 32);
            w.u8(n); w.b.write(b, 0, n);
        }
        private static byte[] pad(String v, int n) {
            return Arrays.copyOf((v == null ? "" : v).getBytes(StandardCharsets.UTF_8), n);
        }
    }

    // ------------------------------------------------------ security frame (raw)
    /** [u8 type][u8 authType][AuthPacket bytes = version,dataType,len(+3),data].
     *  type: 0x10 REQUEST, 0x11 RESPONSE, 0x12 CONFIRM, 0x20 INIT (v2); authType 1 = role switch. */
    public static byte[] securityFrame(int type, int authType, byte[] authPacket) {
        return new W().u8(type).u8(authType).raw(authPacket).bytes();
    }
    public static int securityType(byte[] f)     { return f[0] & 0xFF; }
    public static int securityAuthType(byte[] f) { return f[1] & 0xFF; }
    public static byte[] securityPayload(byte[] f) { return Arrays.copyOfRange(f, 2, f.length); }

    // --------------------------------------------- service connection (session 0x3FF)
    public static final class ChannelReq {
        public int sessionId, channelId, qosType, qosRate, qosPriority, payloadType;
        public ChannelReq(int s, int c, int q, int r, int p, int pt) { sessionId = s; channelId = c; qosType = q; qosRate = r; qosPriority = p; payloadType = pt; }
    }
    public static final class ConnRequest {
        public int acceptorId, initiatorId; public String profile; public List<ChannelReq> channels = new ArrayList<>();
        public byte[] toBytes() {
            W w = new W().u8(SapProtocol.MSG_SERVICE_CONN_CREATE_REQ).u16(acceptorId).u16(initiatorId).str(profile).u16(channels.size());
            for (ChannelReq c : channels) w.u16(c.sessionId);
            for (ChannelReq c : channels) w.u16(c.channelId);
            for (ChannelReq c : channels) w.u8(c.qosType).u8(c.qosRate).u8(c.qosPriority);
            for (ChannelReq c : channels) w.u8(c.payloadType);
            return w.bytes();
        }
        public static ConnRequest parse(byte[] m) {
            R r = new R(m, 1); ConnRequest q = new ConnRequest();
            q.acceptorId = r.u16(); q.initiatorId = r.u16(); q.profile = r.str(); int n = r.u16();
            int[] s = new int[n], ch = new int[n], qt = new int[n], qr = new int[n], qp = new int[n], pt = new int[n];
            for (int i = 0; i < n; i++) s[i] = r.u16();
            for (int i = 0; i < n; i++) ch[i] = r.u16();
            for (int i = 0; i < n; i++) { qt[i] = r.u8(); qr[i] = r.u8(); qp[i] = r.u8(); }
            for (int i = 0; i < n; i++) pt[i] = r.u8();
            for (int i = 0; i < n; i++) q.channels.add(new ChannelReq(s[i], ch[i], qt[i], qr[i], qp[i], pt[i]));
            return q;
        }
    }
    public static final class ConnResponse {
        public int acceptorId, initiatorId, status; public String profile; public List<Integer> sessions = new ArrayList<>();
        public byte[] toBytes() {
            W w = new W().u8(SapProtocol.MSG_SERVICE_CONN_CREATE_RSP).u16(acceptorId).u16(initiatorId).str(profile).u8(status).u16(sessions.size());
            for (int s : sessions) w.u16(s);
            return w.bytes();
        }
        public static ConnResponse parse(byte[] m) {
            R r = new R(m, 1); ConnResponse p = new ConnResponse();
            p.acceptorId = r.u16(); p.initiatorId = r.u16(); p.profile = r.str(); p.status = r.u8();
            int n = r.u16(); for (int i = 0; i < n; i++) p.sessions.add(r.u16());
            return p;
        }
    }
    /** Termination request -> parse acceptor/initiator/profile; response adds u8 status. */
    public static byte[] termResponse(int acceptorId, int initiatorId, String profile, int status) {
        return new W().u8(SapProtocol.MSG_SERVICE_CONN_TERM_RSP).u16(acceptorId).u16(initiatorId).str(profile).u8(status).bytes();
    }
    public static byte[] termRequest(int acceptorId, int initiatorId, String profile) {
        return new W().u8(SapProtocol.MSG_SERVICE_CONN_TERM_REQ).u16(acceptorId).u16(initiatorId).str(profile).bytes();
    }
    public static ConnRequest parseTermRequest(byte[] m) {
        R r = new R(m, 1); ConnRequest q = new ConnRequest(); q.acceptorId = r.u16(); q.initiatorId = r.u16(); q.profile = r.str(); return q;
    }

    // ------------------------------------------------------- capability discovery
    public static final class CapService {
        public int componentId, aspVersion, role, connTimeout; public String profile;
        public CapService(int componentId, String profile, int aspVersion, int role, int connTimeout) {
            this.componentId = componentId; this.profile = profile; this.aspVersion = aspVersion; this.role = role; this.connTimeout = connTimeout;
        }
    }
    public static final class CapProvider {
        public int uuid; public String name; public List<CapService> services = new ArrayList<>();
        public CapProvider(int uuid, String name) { this.uuid = uuid; this.name = name; }
    }
    /** Query: u8 type=1, u8 queryType, u32 checksum, u8 N, N x profile';' */
    public static byte[] capQuery(int queryType, long checksum, List<String> profiles) {
        W w = new W().u8(SapProtocol.CAP_QUERY).u8(queryType).u32(checksum).u8(profiles.size());
        for (String p : profiles) w.str(p);
        return w.bytes();
    }
    public static List<String> parseCapQueryProfiles(byte[] m) {
        R r = new R(m, 1); int qt = r.u8(); if (qt == 2 || qt == 3) r.u32(); int n = r.u8();   // checksum only for types 2, 3
        List<String> out = new ArrayList<>(); for (int i = 0; i < n; i++) out.add(r.str()); return out;
    }
    /** Response: u8 type=2, u8 queryType, u32 checksum, u16 N providers;
     *  provider: u16 uuid, name';', u16 N; service: u16 componentId, profile';', u16 aspVersion, u8 role, u16 connTimeout */
    public static byte[] capResponse(int queryType, long checksum, List<CapProvider> providers) {
        W w = new W().u8(SapProtocol.CAP_RESPONSE).u8(queryType).u32(checksum).u16(providers.size());
        for (CapProvider p : providers) {
            w.u16(p.uuid).str(p.name).u16(p.services.size());
            for (CapService s : p.services) w.u16(s.componentId).str(s.profile).u16(s.aspVersion).u8(s.role).u16(s.connTimeout);
        }
        return w.bytes();
    }
    public static List<CapProvider> parseCapResponse(byte[] m) {
        R r = new R(m, 1); r.u8(); r.u32(); int n = r.u16();
        List<CapProvider> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            CapProvider p = new CapProvider(r.u16(), r.str()); int k = r.u16();
            // role byte: bits 0-1 the role (0 provider, else consumer), bit 2 socket support, bit 3
            // message exchange (Samsung SACapabilityUtils, from version 774; a real SM-R850 sends 4 and 5)
            for (int j = 0; j < k; j++) p.services.add(new CapService(r.u16(), r.str(), r.u16(), (r.u8() & 3) == 0 ? SapProtocol.ROLE_PROVIDER : SapProtocol.ROLE_CONSUMER, r.u16()));
            out.add(p);
        }
        return out;
    }

    // --------------------------------------------------------- data body (by QoS)
    /** Samsung SATransportUtils.determineFrameProcedure: a u16 sequence number (and
     *  BlockAcks) only for QoS 5 when the negotiated tlMode has the retransmission bit
     *  (2) or the version is 513. There is NO fragment byte in the transport body —
     *  fragmentation is in bits 0-1 of the per-message header byte (SapFragments). */
    public static boolean hasSeq(int qos, int version, int tlMode) {
        return qos == SapProtocol.QOS_RELIABILITY_ENABLE && (version == SapVersion.FIXED_FRAMING || (tlMode & 2) == 2);
    }
    public static byte[] wrapData(boolean seqOn, int seq, byte[] data) {
        W w = new W();
        if (seqOn) w.u16(seq);
        return w.raw(data).bytes();
    }
    /** Returns seq (or -1) and fills out[0] with the message. */
    public static int unwrapData(boolean seqOn, byte[] body, byte[][] out) {
        R r = new R(body, 0);
        int seq = seqOn ? r.u16() : -1;
        out[0] = r.rest();
        return seq;
    }

    // ------------------------------------------------------- control frames (acks)
    public static byte[] blockAck(int seq) { return new W().u8(SapProtocol.CTRL_BLOCK_ACK).u16(seq).bytes(); }

    // --------------------------------------------------- service message flags byte
    /** [flags][data]; flags 0x04 if the data part is encrypted. */
    public static byte[] withFlags(int flags, byte[] data) { return new W().u8(flags).raw(data).bytes(); }
}
