package io.github.nicosp.watchbridge.simtest;

import android.util.Log;

import io.github.nicosp.watchbridge.app.secure.WsmBlobCrypto;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.FeatureExchange;
import io.github.nicosp.watchbridge.services.HmJsonCodec;
import io.github.nicosp.watchbridge.services.ShealthSync;
import io.github.nicosp.watchbridge.transport.*;
import io.github.nicosp.watchbridge.transport.SapMessages.*;
import io.github.nicosp.watchbridge.transport.secure.CipherChannel;
import io.github.nicosp.watchbridge.transport.secure.JavaWsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPOutputStream;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A simulated Galaxy Watch speaking the WATCH side of SAP to the real phone-side
 * SapConnection. Authentication uses Samsung's real libwsm2 in the server role.
 * Written from the protocol layouts (sapd + Samsung), independently of
 * SapConnection's state machine, so it exercises ordering, sessions, capability
 * discovery, watch-opened services, per-QoS framing, acks and encryption.
 * Logs PASS markers with tag WBSIM.
 */
public class SimWatch implements Runnable {
    static final String T = "WBSIM";
    public static final String WATCH = "34:14:5F:00:11:22", PHONE = "AA:BB:CC:DD:EE:FF", PEER_ID = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0";
    static final int VERSION = 1544, CLMODE = 1, SSDU = 1024;   // SSDU small enough to force fragmentation
    static final int WATCH_NOTIF_CONSUMER = 31337, WATCH_PEDO_PROVIDER = 4242;   // Samsung range 256..65279
    static final int WATCH_HM_CONSUMER = 31340;
    static final int CAP_SID = 10, WATCH_FMP_CONSUMER = 31338, WATCH_ALARM_CONSUMER = 31339;
    /** Session numbers the watch opens with: these defaults unless the phone already uses one (pick());
     *  a request the phone rejects for a clash is sent again with new ones (reopen()), as both sides
     *  choose from the same space (Samsung's SASession.generateUniqueId; SASessionManager rejects a
     *  "Session ID collision"). */
    private int NOTIF_SID = 11, FMP_SID = 12, HM_SID = 13, FT_CTRL_SID = 14, FT_DATA_SID = 15, CAM_SID = 16;
    private int notifAgent = -1, ftConsumer = -1;
    private final Map<String, Integer> reopened = new HashMap<>();
    private final Set<Integer> refused = new HashSet<>();
    /** Camera remote: the watch's Camera Controller is the consumer of the phone's /wearable/cameracontrol (ch 127). */
    static final int WATCH_CAM_CONSUMER = 31341;
    /** ECG: the watch's ECG app provides /app/health/samd/ecg (ch 992); the phone consumes and opens it (docs/services/ecg/ECG.md). */
    static final int WATCH_ECG_PROVIDER = 4343;
    // From version 771 (reserved-session discovery) the simulated watch behaves like a real SM-R850:
    // it offers /system/bcmservice, refuses connection requests that arrive before the phone has
    // answered its discovery query, and opens the host manager only after the feature exchange.
    static final int WATCH_BCM_PROVIDER = 4545;
    /** Every profile the simulated watch uses, asked in one query as a real Watch3 does: a phone
     *  answers only the profiles asked for (Samsung sendCapabilityDiscoveryMessage). */
    static final List<String> ASKED = List.of("/system/NotificationService", "/system/hostmanager", "/system/filetransfer",
            "/system/fmp", "/wearable/cameracontrol", "/system/bcmservice",
            "/system/watch_pedometer", "/app/health/samd/ecg");                // a Watch3 asks for these too, then opens them
    private boolean phoneAnsweredUs, hmAfterFe, feAnswered;
    private boolean watchLike() { return negVersion >= SapProtocol.CAP_RESERVED_MIN_VERSION; }
    private static byte[] feRec(int main, int sub, int type, byte[] d) {
        byte[] r = new byte[4 + d.length]; r[0] = (byte) r.length; r[1] = (byte) main; r[2] = (byte) sub; r[3] = (byte) type;
        System.arraycopy(d, 0, r, 4, d.length); return r;
    }
    private static byte[] feCat(byte[]... rs) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] r : rs) o.writeBytes(r); return o.toByteArray(); }
    private int ecgSid = -1; private boolean ecgOk, ecgSyncSent, bcmRejectedOnce; private final Set<String> ecgSeen = new LinkedHashSet<>();   // 13-15: host manager, SAFT
    /** SAFT: the watch sends (its provider opens our consumer, sids 14/15 = ch 100/101) and receives (its consumer). */
    static final int WATCH_FT_PROVIDER = 31341, WATCH_FT_CONSUMER = 31342;
    public static final String SAFT_W2P_NAME = "Voice 001.m4a", SAFT_P2W_NAME = "phone.jpg";
    /** Deterministic file content for the SAFT stages. */
    public static byte[] saftPayload(String tag, int n) { byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) (tag.hashCode() * 31 + i * 7); return b; }
    public static final String P2W_TEXT = "hello-notification", W2P_TEXT = "watch-reply";
    /** > 512 bytes and compressible: exercises compress->encrypt / decrypt->inflate. */
    public static String big(String tag) { StringBuilder b = new StringBuilder(); while (b.length() < 2000) b.append(tag).append(" lorem ipsum notification body; "); return b.toString(); }

    static final class Sess { String profile; int qos; CipherChannel cipher; int outSeq = 1; int pieces; int ch;
        SapFragments.Reassembler rx = new SapFragments.Reassembler(SapProtocol.PHONE_APDU);
        Sess(String p, int q, CipherChannel c) { profile = p; qos = q; cipher = c; } }

    private final InputStream in; private final OutputStream out;
    private WsmCrypto wsm; private final boolean javaWsm; private int fmpAgent = -1, hmAgent = -1, camAgent = -1; private boolean fmpOk, camOk, camShot;
    private final List<String> camSeen = new ArrayList<>(); private boolean camPlain = true;
    /** Package install (docs/services/packages/INSTALL.md): the phone's request id, the file it named, and the end result. */
    private String instReqId, instPath; private boolean instOk, instFile, faceSet, faceOrdered, faceRemoved; private String faceOrder; private Sess hmSess;
    static final String INSTALL_PKG = "com.example.face";
    /** Watch faces: two installed, the first showing; the phone switches to the second. */
    static final String FACE_A = "com.samsung.watchface.info", FACE_B = "org.example.tj", FACE_C = "org.example.extra";
    static final String FACE_LIST = "<ClockList><item><AppName>Info Board</AppName><PackageName>" + FACE_A + "</PackageName><ImageFileName>a.png</ImageFileName><PreLoad>true</PreLoad></item>"
        + "<item><AppName>Tom &amp; Jerry</AppName><PackageName>" + FACE_B + "</PackageName><ImageFileName>b.png</ImageFileName><PreLoad>false</PreLoad></item>"
        + "<item><AppName>Extra</AppName><PackageName>" + FACE_C + "</PackageName><ImageFileName>c.png</ImageFileName><PreLoad>false</PreLoad></item></ClockList>";
    private boolean crc; private int lenSize = 2; private int negVersion; private String phoneId; private int phoneServiceCount = -1, ownServiceCount = -1; private boolean capQuerySent; private boolean bigSeen; private int w2pLastSeq; private boolean dropped, nakSent, w2pSent, alarmPushOk, healthCap, healthRsp, healthReq, hmOk, hmHostStatusSecure; private int pedoSid;
    private boolean saftW2P, saftP2W, saftZ, saftPlain, oobeAgree, oobeInit; private int oobeEula;
    static final Set<String> FORBIDDEN_SEEN = new HashSet<>(Arrays.asList(
        "mgr_reset_device_req", "mgr_factory_reset_device_req", "mgr_reactivationlock_unlock_req", "mgr_reactivationlock_set_req", "mgr_restore_start", "mgr_eula_screen_launched_req")); private int ftConsumerAgent = -1; private int p2wCtrlSid = -1; private long p2wSize; private String p2wName; private final ByteArrayOutputStream p2wData = new ByteArrayOutputStream();
    private final SapReliability.Receiver notifRx = new SapReliability.Receiver();
    private final Map<Integer, Sess> sessions = new HashMap<>();

    private final String mode;   // "classic" (type 5) or "tlv33" (19 probe -> 20 offer), or "oobe"
    private final WatchProfile pr;   // which watch generation this simulates
    private boolean healthReqSeen;
    public SimWatch(InputStream in, OutputStream out) { this(in, out, "classic", null, false); }
    /** javaWsm: the watch's WSM is the open-source JavaWsmCrypto (v2 only) instead of Samsung's library. */
    public SimWatch(InputStream in, OutputStream out, String mode, String profile, boolean javaWsm) {
        this.javaWsm = javaWsm;
        this.in = in; this.out = out; this.mode = mode == null ? "classic" : mode; this.pr = WatchProfile.of(profile);
    }

    private byte[] readRaw() throws Exception { return SapFrame.read(in, 2, false); }
    private void writeRaw(byte[] b) throws Exception { SapFrame.write(out, b, 2, false); }
    private synchronized void framed(int type, int sid, byte[] body) throws Exception {
        byte[] h = SapFrame.header(0, type, 0, sid);
        byte[] p = new byte[2 + body.length]; System.arraycopy(h, 0, p, 0, 2); System.arraycopy(body, 0, p, 2, body.length);
        SapFrame.write(out, p, lenSize, crc);
    }

    @Override public void run() {
        try { script(); } catch (Throwable e) { Log.e(T, "SIM FAIL: " + e, e); }
    }

    private void script() throws Exception {
        // ---- 1. peer description
        Log.i(T, "sim watch mode=" + mode + " profile=" + pr.id + " (" + pr.label + " " + pr.model + ", SAP " + pr.sapVersion + ", Tizen " + pr.tizen + ")");
        if (mode.equals("tlv33")) {
            TlvPd probe = new TlvPd(); probe.type = 19; probe.version = pr.sapVersion; probe.uniqueId = PEER_ID;
            writeRaw(probe.toBytes());
            TlvPd st = TlvPd.parse(readRaw());
            TlvPd offer = new TlvPd(); offer.type = 20; offer.version = pr.sapVersion; offer.sw = 1; offer.uniqueId = probe.uniqueId;
            offer.clMode = CLMODE; offer.tlMode = 2; offer.authMode = 3; offer.apdu = 65536; offer.ssdu = SSDU; offer.sessions = 5;
            offer.timeout = 30; offer.tlWindow = 8; offer.product = pr.model; offer.manufacturer = "Samsung"; offer.name = "SimWatch";
            offer.profile = "SWatch"; offer.compression = 1; offer.tlvs = Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 11);
            writeRaw(offer.toBytes());
            TlvPd ans = TlvPd.parse(readRaw());
            negVersion = Math.min(pr.sapVersion, ans.version);
            boolean peerOk = st.type == 22 && st.status == 3 && ans.type == 21 && ans.uniqueId != null && ans.version == 1025
                    && ans.clMode == CLMODE && ans.authMode == 3 && ans.compression != 0;   // absent = our offer (1) accepted
            Log.i(T, (peerOk ? "PEER_OK" : "PEER_FAIL") + " tlv33 status=" + st.status + " answer type=" + ans.type
                    + " version=" + ans.version + " compression=" + ans.compression + " id=" + ans.uniqueId);
            phoneId = ans.uniqueId; phoneServiceCount = ans.serviceCount; ownServiceCount = offer.serviceCount;
        } else {
        // type 5, Samsung classic layout (h0.b.F) incl. trailer, then 9 = success confirm
        PeerDescription pd = new PeerDescription();
        pd.type = 5; pd.protocolVersion = pr.sapVersion; pd.softwareVersion = 7; pd.configCode = 0;
        pd.apdu = 65536; pd.ssdu = SSDU; pd.sessions = 5; pd.timeout = 30; pd.tlMode = 2; pd.tlWindow = 8; pd.clMode = CLMODE;
        pd.product = pr.model; pd.manufacturer = "Samsung"; pd.name = "SimWatch"; pd.profile = "SWatch";
        pd.uniqueId = PEER_ID; pd.devCategory = 3; pd.compression = 1; pd.serviceCount = 12;
        writeRaw(pd.toBytes());
        PeerDescription rep = PeerDescription.parse(readRaw());
        negVersion = Math.min(pr.sapVersion, rep.protocolVersion);
        // The phone's reply carries its own version (1025); both sides then use the lower one. Compression
        // exists in the peer description only from version 771, so older watches negotiate it off.
        boolean peerOk = rep.type == 6 && rep.status == 0 && rep.protocolVersion == 1025 && rep.configCode == 2
                && rep.clMode == CLMODE && rep.compression == (pr.sapVersion >= 771 ? 1 : 0) && rep.uniqueId != null && rep.ssdu == SSDU;
        if (rep.protocolVersion >= 769) writeRaw(new byte[]{ 9 });          // success confirmation
        Log.i(T, (peerOk ? "PEER_OK" : "PEER_FAIL") + " reply type=" + rep.type + " version=" + rep.protocolVersion
                + " compression=" + rep.compression + " id=" + rep.uniqueId + " product=" + rep.product);
        phoneId = rep.uniqueId; phoneServiceCount = rep.serviceCount; ownServiceCount = pd.serviceCount;
        }
        // The phone's identity, as a real watch takes it: from version 770 the peer id the phone sent
        // in its peer description (Samsung's SAFrameworkAccessory.getLocalAddress), below that its address.
        phoneId = (negVersion >= 770 && phoneId != null && !phoneId.trim().isEmpty()) ? phoneId.trim() : PHONE;

        // ---- 2. WSM auth, watch = server (real libwsm2). v2: the phone's INIT (commitment) comes first;
        // v1 (SAP version below 773): no commitment, the watch starts with its REQUEST.
        boolean v1 = negVersion < SapProtocol.AUTH_V2_MIN_VERSION;
        // Samsung identity convention: the server's identity first. The watch is the server in the
        // normal flow and its identity is its peer id (version >= 770): Server(watchId, phoneId).
        if (javaWsm && v1) throw new IllegalStateException("SIM FAIL the open-source WSM has no v1: run this profile with Samsung's library");
        if (javaWsm) wsm = JavaWsmCrypto.forSimulatedWatch(PEER_ID, phoneId);   // already the server
        else { wsm = new WsmBlobCrypto(phoneId, PEER_ID, v1 ? 1 : 2); wsm.switchToServer(); }
        if (v1) writeRaw(SapMessages.securityFrame(0x10, 0, wsm.serverClientChallenge(new byte[0])));
        else {
            byte[] init = readRaw();
            if ((init[0] & 0xFF) != 0x20) throw new IllegalStateException("expected INIT, got " + (init[0] & 0xFF));
            writeRaw(SapMessages.securityFrame(0x10, 0, wsm.serverClientChallenge(SapMessages.securityPayload(init))));
        }
        Log.i(T, "SIM WSM v" + (v1 ? 1 : 2));
        byte[] resp = readRaw();
        if ((resp[0] & 0xFF) != 0x11) throw new IllegalStateException("expected RESPONSE, got " + (resp[0] & 0xFF));
        writeRaw(SapMessages.securityFrame(0x12, 0, wsm.serverClientResponse(SapMessages.securityPayload(resp))));
        Log.i(T, "WATCH_CONFIRM=" + wsm.confirmCode());

        // ---- 3. framed phase (same rule as Samsung)
        crc = SapProtocol.crcEnabled(negVersion, CLMODE); lenSize = SapProtocol.lengthSize(negVersion, SapProtocol.PHONE_CSDU);
        if (negVersion >= SapProtocol.CAP_RESERVED_MIN_VERSION) {
            // From 771, as Samsung: the reserved session 1020 exists on both sides without a request. The
            // watch described itself first (role 2); the side with fewer services waits for the query.
            sessions.put(SapProtocol.CAP_RESERVED_SESSION, new Sess(SapProtocol.CAP_PROFILE, SapProtocol.QOS_RELIABILITY_DISABLE, null));
            boolean wait = phoneServiceCount >= 0 && ownServiceCount >= 0
                    && (phoneServiceCount == ownServiceCount ? false : phoneServiceCount < ownServiceCount);
            Log.i(T, "SIM capability on reserved session: phone services=" + phoneServiceCount + " ours=" + ownServiceCount
                    + (wait ? " -> waiting for the phone's query" : " -> sending our query"));
            if (!wait) simCapQuery(SapProtocol.CAP_RESERVED_SESSION);
        } else {
        // watch opens its own capability connection to the phone
        sessions.put(CAP_SID, new Sess(SapProtocol.CAP_PROFILE, SapProtocol.QOS_RESTRICTED, null));
        ConnRequest cq = new ConnRequest(); cq.acceptorId = 0xFFFF; cq.initiatorId = 0xFFFF; cq.profile = SapProtocol.CAP_PROFILE;
        cq.channels.add(new ChannelReq(CAP_SID, 255, 3, 1, 2, 1));
        framed(0, SapProtocol.DEFAULT_SESSION, cq.toBytes());
        }

        long deadline = System.currentTimeMillis() + 25000;
        if (pr.olderHealth()) healthReq = true;                                  // nothing to wait for: the phone must stay silent
        boolean ackSeen = false, bigAcked = false; w2pSent = false; bigSeen = false; w2pLastSeq = 0;
        while (System.currentTimeMillis() < deadline) {
            byte[] p = SapFrame.read(in, lenSize, crc);
            int ft = SapFrame.headerFrameType(p), sid = SapFrame.headerSessionId(p);
            byte[] body = Arrays.copyOfRange(p, 2, p.length);
            if (ft == SapProtocol.FRAME_CONTROL) {
                if ((body[0] & 0xFF) == SapProtocol.CTRL_BLOCK_ACK) {
                    int seq = ((body[1] & 0xFF) << 8) | (body[2] & 0xFF);
                    if (sid == NOTIF_SID && w2pSent) {
                        if (!ackSeen) { ackSeen = true; Log.i(T, "ACK_OK session=" + sid + " seq=" + seq); }
                        if (w2pLastSeq > 0 && seq >= w2pLastSeq) bigAcked = true;   // phone acked every piece
                    }
                }
                if (ackSeen && bigAcked && bigSeen && fmpOk && alarmPushOk && healthCap && healthRsp && healthReq && hmOk && saftW2P && saftP2W && (camAgent <= 0 || camOk) && ecgOk && (mode.equals("oobe") || (instOk && faceSet && faceOrdered && faceRemoved))) break;
                continue;
            }
            if (sid == SapProtocol.DEFAULT_SESSION) { onControl(body); continue; }
            Sess s = sessions.get(sid);
            if (s == null) { Log.w(T, "data on unknown session " + sid); continue; }
            byte[][] m = new byte[1][];
            boolean seqOn = SapMessages.hasSeq(s.qos, negVersion, 2);
            int sq = SapMessages.unwrapData(seqOn, body, m);
            if (s.profile.equals("/system/NotificationService") && seqOn) {
                // simulate a lost frame: drop the phone's 2nd notification frame (first big piece) the first time
                if (sq == 2 && !dropped) { dropped = true; Log.i(T, "SIM dropping frame seq=2 (simulated loss)"); continue; }
                SapReliability.RxResult rr = notifRx.onData(sq, m[0]);
                if (rr.control != null && rr.control[0] == 2) { nakSent = true; Log.i(T, "SIM NAK sent for missing frame(s)"); }
                framed(1, sid, rr.control != null ? rr.control : SapMessages.blockAck(notifRx.lastValid()));
                for (byte[] one : rr.deliver) onNotification(s, one, seqOn);
                continue;
            }
            if (sq >= 0) framed(1, sid, SapMessages.blockAck(sq));
            if (s.profile.equals(SapProtocol.CAP_PROFILE)) { onCapability(sid, m[0]); continue; }
            if (s.profile.equals("/system/hostmanager")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                boolean enc = (fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0;
                if (enc) d = s.cipher.decrypt(d);
                if ((fl & SapProtocol.MSGFLAG_COMPRESSED) != 0) d = SapCompression.inflate(d);
                d = s.rx.accept(fl, d);                                    // SAP-level pieces (large secure messages)
                if (d == null) continue;
                if (d.length < 2 || d[0] != 0 || d[1] != 0) { Log.e(T, "HM_FAIL missing 00 00 header"); continue; }
                String j = new String(d, 2, d.length - 2, StandardCharsets.UTF_8);
                String id = HmJsonCodec.peekMsgId(d.length > 2 ? Arrays.copyOfRange(d, 2, d.length) : new byte[0]);
                Log.i(T, "HM <- " + id + (enc ? " [secure]" : " [plain]"));
                boolean oobe = mode.equals("oobe");                      // a factory-fresh watch, Reactivation Lock off
                if (FORBIDDEN_SEEN.contains(id)) Log.e(T, "OOBE_FAIL forbidden message received: " + id);
                if ("mgr_watch_info_req".equals(id) && !enc) hm("{\"msgId\":\"mgr_watch_info_res\",\"deviceid\":\"" + WATCH + "\",\"model_name\":\"" + pr.model + "\",\"android_version\":\"" + pr.tizen + "\",\"watchface\":\"" + FACE_A + "\",\"is_initialed_watch\":" + oobe + ",\"sync_required\":" + (oobe ? 1 : 0) + ",\"isReactivationlocked\":false}", s);
                else if (oobe && "mgr_apps_info_req".equals(id)) hm("{\"msgId\":\"mgr_apps_info_res\",\"deviceid\":\"" + WATCH + "\"}", s);
                else if (oobe && "mgr_apps_icon_req".equals(id)) hm("{\"msgId\":\"mgr_apps_icon_res\",\"deviceid\":\"" + WATCH + "\"}", s);
                else if (oobe && "mgr_sync_init_setting_req".equals(id)) { oobeInit = enc; hm("{\"msgId\":\"mgr_sync_init_setting_res\",\"deviceid\":\"" + WATCH + "\"}", s); }
                else if (oobe && "mgr_app_user_agreement_req".equals(id)) {
                    // Tizen 3.0 and later: nested data with HERE; below 3.0 the legacy flat form (SettingsJSONReceiver)
                    oobeAgree = !enc && (pr.tizenBelow3()
                        ? j.contains("\"S-Voice\":true") && j.contains("\"FMD&FMG\":false") && j.contains("\"ErrorLog\":false") && !j.contains("HERE")
                        : j.contains("\"ErrorLog\":false") && j.contains("\"HERE\":false"));
                    Log.i(T, "OOBE user agreement (" + (pr.tizenBelow3() ? "legacy" : "nested") + " expected) " + j);
                }
                else if (oobe && "mgr_setupwizard_eula_finished_req".equals(id)) {
                    oobeEula++;
                    boolean ok = !enc && oobeAgree && oobeInit && oobeEula == 1 && j.contains("\"isOld\":1") && j.contains("\"btMac\"");
                    Log.i(T, (ok ? "OOBE_FINISH_OK" : "OOBE_FINISH_FAIL") + " " + j);
                    hm("{\"msgId\":\"mgr_setupwizard_eula_finished_res\",\"deviceid\":\"" + WATCH + "\",\"isOld\":1}", s);
                    hmOk = ok && hmHostStatusSecure; if (hmOk) Log.i(T, "HM_CONNECTED_OK (first-time setup)");
                }
                else if ("mgr_wapps_install_req".equals(id)) {             // install a package: ask for its file
                    JSONObject q = new JSONObject(j);
                    boolean fields = !enc && "null".equals(q.optString("packageName")) && "null".equals(q.optString("appData")) && q.optInt("from_where") == 1
                        && q.optString("reqID").startsWith("requestId_") && q.optString("filePath").contains("tizenapp_");
                    instReqId = q.optString("reqID"); instPath = q.optString("filePath"); hmSess = s;
                    Log.i(T, (fields ? "INSTALL_REQ_OK" : "INSTALL_REQ_FAIL") + " " + j);
                    hm("{\"msgId\":\"mgr_wapps_install_data_req\",\"deviceid\":\"" + WATCH + "\",\"result\":\"" + instReqId + "\",\"reason\":0}", s);
                }
                else if (!oobe && "mgr_clockslist_req".equals(id))
                    hm(new JSONObject().put("msgId", "mgr_clockslist_res").put("deviceid", WATCH).put("clocklistname", "clocklist.xml").put("clocklist", faceRemoved ? FACE_LIST.replaceAll("<item><AppName>Extra</AppName>.*?</item>", "") : FACE_LIST).toString(), s);
                else if (!oobe && "mgr_clocks_order_req".equals(id))
                    hm(new JSONObject().put("msgId", "mgr_clocks_order_res").put("deviceid", WATCH)
                        .put("data", faceOrder != null ? faceOrder : "<Items><PackageName>" + FACE_B + "</PackageName><PackageName>" + FACE_A + "</PackageName></Items>").toString(), s);
                else if (!oobe && "mgr_apps_icon_req".equals(id))
                    hm(new JSONObject().put("msgId", "mgr_apps_icon_res").put("deviceid", WATCH).put("imagenamearray", new JSONArray().put("a.png").put("other_app.png"))
                        .put("imagedataarray", new JSONArray().put(Base64.getEncoder().encodeToString(saftPayload("icon", 300))).put("AAAA")).toString(), s);
                else if ("mgr_clock_set_idle_req".equals(id)) {
                    boolean ok = !enc && j.contains("\"pkgName\":\"" + FACE_B + "\"");
                    Log.i(T, (ok ? "FACE_SET_REQ_OK" : "FACE_SET_REQ_FAIL") + " " + j); faceSet = true;
                    hm("{\"msgId\":\"mgr_clock_set_idle_res\",\"deviceid\":\"" + WATCH + "\",\"pkgName\":\"" + FACE_B + "\"}", s);
                }
                else if ("mgr_clocks_order_res".equals(id)) {             // the phone's new order (moved FACE_A up)
                    boolean ok = !enc && j.replace("\\/", "/").contains("<Items><PackageName>" + FACE_A + "</PackageName><PackageName>" + FACE_B + "</PackageName><PackageName>" + FACE_C + "</PackageName></Items>")
                        && j.replace("\\/", "/").contains("<TotalCount>3</TotalCount>");
                    Log.i(T, (ok ? "FACE_ORDER_REQ_OK" : "FACE_ORDER_REQ_FAIL") + " " + j); faceOrdered = true;
                    faceOrder = new JSONObject(j).optString("data");          // the watch keeps it
                }
                else if ("mgr_wapps_uninstall_req".equals(id)) {           // only for a face the user installed
                    JSONObject q = new JSONObject(j);
                    boolean ok = !enc && FACE_C.equals(q.optString("packageName")) && "null".equals(q.optString("companion_packageName"));
                    Log.i(T, (ok ? "FACE_REMOVE_REQ_OK" : "FACE_REMOVE_REQ_FAIL") + " " + j); faceRemoved = true;
                    hm("{\"msgId\":\"mgr_wapps_uninstall_res\",\"deviceid\":\"" + WATCH + "\",\"result\":\"" + q.optString("packageName") + "\",\"reason\":1,\"errorcode\":0}", s);
                }
                else if ("mgr_apps_order_req".equals(id) && instOk) Log.i(T, "INSTALL_APPS_ORDER_OK the phone refreshed the app list after the install");
                else if ("mgr_wearable_status_req".equals(id)) {
                    hm("{\"msgId\":\"mgr_wearable_status_res\",\"deviceid\":\"" + WATCH + "\",\"type\":\"connect\",\"data\":\"<DeviceStatus><device><devicePlatformVersion>" + pr.platform + "</devicePlatformVersion><deviceFeature><support.widgets>false</support.widgets></deviceFeature>"
                        + (pr.messagingProtocolVer == null ? "" : "<apps><app><name>Messages</name><features><feature1 id=\\\"Messaging/ProtocolVer\\\">" + pr.messagingProtocolVer + "</feature1></features></app></apps>")
                        + "</device></DeviceStatus>\"}", s);
                    hm("{\"msgId\":\"mgr_host_status_req\",\"deviceid\":\"" + WATCH + "\",\"type\":\"connect\"}", s);
                } else if ("mgr_host_status_res".equals(id)) {
                    hmHostStatusSecure = enc && j.contains("DeviceStatus");
                    hm("{\"msgId\":\"mgr_status_exchange_done\",\"deviceid\":\"" + WATCH + "\",\"result\":\"connect\"}", s);
                } else if ("mgr_wearable_ready_for_restore_req".equals(id)) hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\",\"deviceid\":\"" + WATCH + "\"}", s);
                else if (!oobe && "mgr_sync_init_setting_req".equals(id)) {
                    hmOk = enc && hmHostStatusSecure;
                    Log.i(T, (hmOk ? "HM_CONNECTED_OK" : "HM_FAIL secure flags") + " (host_status_res and sync_init_setting_req encrypted, others plain)");
                }
                continue;
            }
            if (s.profile.equals("/system/filetransfer")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] piece = Arrays.copyOfRange(msg, 1, msg.length);
                if ((fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0) piece = s.cipher.decrypt(piece);
                if ((fl & SapProtocol.MSGFLAG_COMPRESSED) != 0) { piece = SapCompression.inflate(piece); if (s.ch == 101 && !saftZ) { saftZ = true; Log.i(T, "SAFT data piece arrived compressed"); } }
                else if (s.ch == 101 && piece.length > 512) saftPlain = true;
                byte[] d = s.rx.accept(fl, piece);
                if (d != null) onSaft(sid, d);
                continue;
            }
            if (s.profile.equals("/system/watch_pedometer")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                if ((fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0) d = s.cipher.decrypt(d);
                if ((fl & SapProtocol.MSGFLAG_COMPRESSED) != 0) d = SapCompression.inflate(d);
                String txt = new String(d, StandardCharsets.UTF_8);
                ShealthSync.Envelope ev = txt.contains("\"sequence_num\"") ? ShealthSync.parseEnvelope(txt) : null;
                if (txt.contains("com.samsung.shealth.RESPONSE_CAPABILITY") && txt.contains("\"sender\":\"shealth\"")) { healthCap = true; Log.i(T, "HEALTH_CAP_OK"); }
                else if (ev != null && ev.message.endsWith("RESPONSE") && ev.seq == 5) {
                    String b = ShealthSync.decodeBody(ev.body);
                    // reply form per watch: below 4.51 {"SYNC_RESPONSE":"SUCCESS_REQUEST"}; 4.01 named REMOTE_RESPONSE
                    boolean nameOk = Math.abs(pr.healthMessage() - 4.01) < 1e-4 ? "com.samsung.android.shealth.REMOTE_RESPONSE".equals(ev.message) : "RESPONSE".equals(ev.message);
                    boolean bodyOk = pr.olderHealth() ? b.replace(" ", "").equals("{\"SYNC_RESPONSE\":\"SUCCESS_REQUEST\"}") : b.contains("\"result\":\"SUCCESS\"");
                    healthRsp = nameOk && bodyOk; Log.i(T, (healthRsp ? "HEALTH_SYNC_RSP_OK " : "HEALTH_SYNC_RSP_FAIL ") + ev.message + " " + b);
                } else if (ev != null && ev.message.endsWith("REQUEST") && ShealthSync.decodeBody(ev.body).contains("REQUEST_DATA")) {
                    healthReqSeen = true;
                    // below 4.51 Samsung Health sends no REQUEST_DATA (PROTOCOL_NOT_SUPPORT)
                    if (pr.olderHealth()) Log.e(T, "HEALTH_REQUEST_DATA_FAIL the phone asked an older watch for data");
                    else { healthReq = true; Log.i(T, "HEALTH_REQUEST_DATA_OK"); }
                }
                continue;
            }
            if (s.profile.equals("/app/health/samd/ecg")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                boolean enc = (fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0;
                if (enc) d = s.cipher.decrypt(d);
                EcgProtocol.Envelope ev = EcgProtocol.Envelope.parse(d);
                if (ev == null) { Log.e(T, "ECG_FAIL not an envelope"); continue; }
                if (!enc) Log.e(T, "ECG_FAIL the phone sent plain (Samsung Health Monitor uses secureSend)");
                if (ev.isControl()) {
                    String a = EcgProtocol.action(ev);
                    ecgSeen.add(ev.message + ":" + a);
                    Log.i(T, "ECG phone sent " + ev.message + " " + a + " seq " + ev.seq);
                    if (!ecgSyncSent && ecgSeen.containsAll(List.of("RESPONSE:information", "REQUEST:terms_and_condition", "REQUEST:update", "REQUEST:onboarding"))) {
                        ecgSyncSent = true;                                   // onboarded: record, and push it to the phone
                        JSONArray wave = new JSONArray(); for (int i = 0; i < 15000; i++) wave.put(Math.round(Math.sin(i * 2 * Math.PI / 500) * 800) / 1000.0);
                        JSONObject rec = new JSONObject().put("datauuid", "sim-ecg-1").put("deviceuuid", "sim").put("start_time", 1795000000000L)
                            .put("time_offset", 0).put("sample_rate", 500.0).put("avg_hr", 60).put("classification", 1).put("ecg_app_version", "1.3.0")
                            .put("report", new JSONObject().put("value", wave).toString());
                        JSONObject ecgBody = new JSONObject()
                            .put("message_info", new JSONObject().put("action", "SYNC_DATA").put("type", "REQUEST").put("id", 77))
                            .put("device_info", new JSONObject().put("device", pr.model).put("is_last_chunk", true))
                            .put("data", new JSONArray().put(new JSONObject().put("com.samsung.health.ecg", new JSONArray().put(rec))));
                        ecgSend(ecgEnvelope("REQUEST", 30, "DATA", ecgBody));
                        Log.i(T, "ECG sent a 30 s recording");
                    }
                } else if (EcgProtocol.isSync(ev)) {
                    JSONObject mi = ev.body.optJSONObject("message_info");
                    ecgOk = "RESPONSE".equals(ev.message) && ev.seq == 30 && mi.optInt("id") == 77 && "SUCCESS".equals(mi.optString("result")) && enc;
                    Log.i(T, (ecgOk ? "ECG_OK" : "ECG_FAIL") + " sync reply " + mi + " after " + ecgSeen);
                }
                continue;
            }
            if (s.profile.equals("/system/bcmservice")) {                  // feature exchange, as a real SM-R850
                byte[] msg = m[0]; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                List<FeatureExchange.Record> in = FeatureExchange.parse(d);
                boolean phoneAsks = false, bt = false, svc = false, man = false;
                for (FeatureExchange.Record r : in) {
                    phoneAsks |= r.type == 1;
                    bt |= r.main == 2 && r.sub == 1 && r.type == 2 && r.data.length == 1;
                    svc |= r.main == 2 && r.sub == 5 && r.type == 2 && r.data.length == 1;
                    man |= r.main == 1 && r.sub == 3 && r.type == 2;
                }
                byte[] out;
                if (phoneAsks) {                                           // its opening requests: ask ours (and a notification)
                    out = feCat(feRec(2, 2, 1, new byte[0]), feRec(2, 5, 1, new byte[0]), feRec(2, 1, 1, new byte[0]), feRec(1, 3, 1, new byte[0]), feRec(2, 35, 4, new byte[0]));
                    Log.i(T, "FE phone asked " + in.size() + " questions");
                } else {                                                   // its answers: check, then answer its questions
                    feAnswered = bt && svc && man;
                    Log.i(T, (feAnswered ? "FE_OK" : "FE_FAIL") + " phone answered " + in);
                    out = feCat(feRec(2, 1, 2, new byte[]{ 4 }), feRec(2, 5, 2, new byte[]{ 0x0f }), feRec(1, 5, 2, "bluetooth wifi".getBytes(StandardCharsets.UTF_8)),
                                feRec(2, 6, 2, new byte[]{ 0 }), feRec(6, 2, 2, "02:00:00:00:00:01".getBytes(StandardCharsets.UTF_8)), feRec(2, 7, 2, "-6 -6 0".getBytes(StandardCharsets.UTF_8)));
                }
                byte[] f = new byte[out.length + 1]; System.arraycopy(out, 0, f, 1, out.length);   // flags 0: not encrypted
                framed(0, sid, SapMessages.wrapData(SapMessages.hasSeq(s.qos, negVersion, 2), s.outSeq++, f));
                if (feAnswered && hmAfterFe) { hmAfterFe = false; openHm(); }
                continue;
            }
            if (s.profile.equals("/system/alarm")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                if ((fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0) d = s.cipher.decrypt(d);
                String txt = new String(d, StandardCharsets.UTF_8);
                alarmPushOk = txt.contains("\"msgId\":\"alarm-alert-ind\",\"value\":\"on\"") && (fl & 4) == 0;
                Log.i(T, (alarmPushOk ? "ALARM_PUSH_OK" : "ALARM_PUSH_FAIL") + " " + txt.substring(0, Math.min(80, txt.length())));
                continue;
            }
            if (s.profile.equals("/wearable/cameracontrol")) {                // camera remote: the phone's replies, in order
                byte[] msg = m[0]; int fl = msg[0] & 0xFF; byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                if ((fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0) { d = s.cipher.decrypt(d); camPlain = false; }
                String id = new JSONObject(new String(d, StandardCharsets.UTF_8)).optString("msgId");
                camSeen.add(id);
                if (id.equals("on-camera-started") && !camShot) {           // camera ready: press the shutter
                    camShot = true; camSend(s, "{\"msgId\":\"request-take-picture\"}");
                }
                if (id.equals("on-update-thumbnail")) {
                    List<String> want = List.of("on-wfd-frequency", "screen-unlocked", "on-camera-started", "on-start-capture", "on-picture-taken", "on-update-thumbnail");
                    int at = 0; for (String x : camSeen) if (at < want.size() && x.equals(want.get(at))) at++;
                    camOk = at == want.size() && camPlain && camSeen.contains("on-set-zoom-range") && camSeen.contains("camera-af-supported");
                    Log.i(T, (camOk ? "CAM_OK" : "CAM_FAIL") + " phone sent " + camSeen + (camPlain ? " (plain, as Samsung)" : " (ENCRYPTED: Samsung sends plain)"));
                }
                continue;
            }
            if (s.profile.equals("/system/fmp")) {
                byte[] msg = m[0]; int fl = msg[0] & 0xFF;
                byte[] d = Arrays.copyOfRange(msg, 1, msg.length);
                if ((fl & SapProtocol.MSGFLAG_ENCRYPTED) != 0) d = s.cipher.decrypt(d);
                String txt = new String(d, StandardCharsets.UTF_8);
                fmpOk = txt.contains("\"msgId\":\"fmp-startalert-rsp\"") && txt.contains("\"result\":0") && (fl & 4) == 0 && sq >= 0;
                Log.i(T, (fmpOk ? "FMP_OK" : "FMP_FAIL") + " reply=" + txt);
                continue;
            }
        }
        if (pr.olderHealth() && !healthReqSeen) Log.i(T, "HEALTH_REQUEST_DATA_OK none sent to an older watch (as Samsung Health)");
        Log.i(T, "SIM_DONE ack=" + ackSeen);
    }


    private void onNotification(Sess s, byte[] msgIn, boolean seqOn) throws Exception {
        final int NOTIF = NOTIF_SID; byte[][] m = new byte[][]{ msgIn };

                // Samsung per piece: header (frag bits | 0x04 | 0x10) -> decrypt -> inflate -> reassemble
                byte[] msg = m[0]; int flags = msg[0] & 0xFF;
                byte[] data = Arrays.copyOfRange(msg, 1, msg.length);
                if ((flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0) data = s.cipher.decrypt(data);
                if ((flags & SapProtocol.MSGFLAG_COMPRESSED) != 0) data = SapCompression.inflate(data);
                if (data == null) { Log.e(T, "DATA_FAIL corrupt piece flags=0x" + Integer.toHexString(flags)); return; }
                s.pieces++;
                byte[] whole = s.rx.accept(flags, data);
                if (s.rx.lastError != null) Log.e(T, "DATA_FAIL reassembly: " + s.rx.lastError);
                if (whole == null) return;
                String txt = new String(whole, StandardCharsets.UTF_8);
                if (whole.length > 512) {
                    bigSeen = big("phone").equals(txt);
                    Log.i(T, (bigSeen ? "DATA_P2W_BIG_OK" : "DATA_P2W_BIG_FAIL") + " plain=" + whole.length + "B in " + s.pieces + " pieces");
                    s.pieces = 0;
                    return;
                }
                s.pieces = 0;
                Log.i(T, ((flags & 4) == 0 && (flags & 3) == 0 && P2W_TEXT.equals(txt) ? "DATA_P2W_OK" : "DATA_P2W_FAIL") + " flags=" + flags + " text=" + txt);
                // reply watch -> phone (one piece), then a big one split/compressed/encrypted like Samsung
                byte[] small = SapMessages.wrapData(seqOn, s.outSeq++, SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, s.cipher.encrypt(W2P_TEXT.getBytes(StandardCharsets.UTF_8))));
                framed(0, NOTIF_SID, small);
                framed(0, NOTIF_SID, small);                         // duplicate (as after a lost ack): phone must deliver once
                Log.i(T, "SIM sent duplicate of seq " + (s.outSeq - 1));
                List<byte[]> ps = SapFragments.split(big("watch").getBytes(StandardCharsets.UTF_8), SapFragments.pieceSize(SSDU, true));
                int zc = 0;
                for (int i = 0; i < ps.size(); i++) {
                    int h = SapFragments.bits(i, ps.size()) | SapProtocol.MSGFLAG_ENCRYPTED; byte[] d = ps.get(i);
                    if (SapCompression.shouldCompress(pr.sapVersion >= 771, d.length)) { byte[] z = SapCompression.deflate(d); if (z != null) { d = z; h |= SapProtocol.MSGFLAG_COMPRESSED; zc++; } }
                    w2pLastSeq = s.outSeq;
                    framed(0, NOTIF_SID, SapMessages.wrapData(seqOn, s.outSeq++, SapMessages.withFlags(h, s.cipher.encrypt(d))));
                }
                Log.i(T, "sent big watch->phone message in " + ps.size() + " pieces (" + zc + " compressed)");
                w2pSent = true;
            
    }

    /** SAFT on the sim: sender for watch->phone (sids 14/15), receiver for phone->watch (phone-opened). */
    private void onSaft(int sid, byte[] d) throws Exception {
        if (d.length > 0 && d[0] == 1) {                                 // data chunk for phone->watch
            p2wData.write(d, 1, d.length - 1);
            if (p2wData.size() == p2wSize) {
                saftSend(p2wCtrlSid, ("{\"msgId\":\"filetransfer-receive-progress\",\"progress\":" + p2wSize + "}").getBytes(StandardCharsets.UTF_8));
                saftSend(p2wCtrlSid, ("{\"msgId\":\"filetransfer-complete-req\",\"fileName\":\"" + p2wName + "\"}").getBytes(StandardCharsets.UTF_8));
            }
            return;
        }
        String j = new String(d, StandardCharsets.UTF_8);
        JSONObject o = new JSONObject(j); String id = o.getString("msgId");
        Log.i(T, "SAFT <- " + id + " on session " + sid);
        if (id.equals("filetransfer-setup-rsp") && sid == FT_CTRL_SID) {          // phone accepted our file: now the data
            if (o.getInt("result") != 0) { Log.e(T, "SAFT_W2P_FAIL refused " + j); return; }
            byte[] file = saftPayload("w2p", 3000), frame = new byte[file.length + 1]; frame[0] = 1; System.arraycopy(file, 0, frame, 1, file.length);
            saftSend(FT_DATA_SID, frame);
        } else if (id.equals("filetransfer-complete-req") && sid == FT_CTRL_SID) {
            saftSend(FT_CTRL_SID, ("{\"msgId\":\"filetransfer-complete-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"" + SAFT_W2P_NAME + "\"}").getBytes(StandardCharsets.UTF_8));
            saftW2P = SAFT_W2P_NAME.equals(o.optString("fileName")); Log.i(T, (saftW2P ? "SAFT_W2P_OK" : "SAFT_W2P_FAIL") + " complete-req " + j);
            // the watch's sender closes ITS file-transfer connection (Samsung: after complete); the phone must keep its own
            framed(0, SapProtocol.DEFAULT_SESSION, SapMessages.termRequest(ftConsumerAgent, WATCH_FT_PROVIDER, "/system/filetransfer"));
            Log.i(T, "SIM terminated its filetransfer connection");
        } else if (id.equals("filetransfer-setup-req")) {                         // phone sends us a file
            p2wSize = o.getLong("fileSize"); p2wName = o.getString("fileName"); p2wData.reset();
            boolean keys = o.has("transId") && o.has("filePath") && o.has("peerId") && o.has("containerId") && o.has("accId");
            if (p2wName.startsWith("tizenapp_")) {                                  // the package of an install: from the host manager's agent
                instFile = instPath != null && instPath.endsWith("/" + p2wName) && String.valueOf(WATCH_HM_CONSUMER).equals(o.optString("peerId"));
                Log.i(T, (instFile ? "INSTALL_SAFT_SETUP_OK" : "INSTALL_SAFT_SETUP_FAIL") + " peerId=" + o.optString("peerId") + " (watch host manager " + WATCH_HM_CONSUMER + ") " + j);
            }
            Log.i(T, (keys && sid == p2wCtrlSid ? "SAFT_SETUP_OK" : "SAFT_SETUP_FAIL") + " " + j);
            saftSend(sid, ("{\"msgId\":\"filetransfer-setup-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"" + p2wName + "\"}").getBytes(StandardCharsets.UTF_8));
        } else if (id.equals("filetransfer-complete-rsp") && p2wName.startsWith("tizenapp_")) {   // the package arrived: "install" it
            boolean same = o.getInt("result") == 0 && Arrays.equals(p2wData.toByteArray(), saftPayload("pkg", (int) p2wSize));
            instOk = instFile && same;
            Log.i(T, (instOk ? "INSTALL_FILE_OK" : "INSTALL_FILE_FAIL") + " " + p2wData.size() + " bytes " + p2wName);
            hm("{\"msgId\":\"mgr_wapps_install_res\",\"deviceid\":\"" + WATCH + "\",\"returncode\":" + (instOk ? 1 : 0) + ",\"reqId\":\"" + instReqId
                + "\",\"packagename\":\"" + INSTALL_PKG + "\",\"isclock\":true,\"errorcode\":\"" + (instOk ? "" : "7001") + "\"}", hmSess);
        } else if (id.equals("filetransfer-complete-rsp")) {
            saftP2W = o.getInt("result") == 0 && Arrays.equals(p2wData.toByteArray(), saftPayload("p2w", (int) p2wSize));
            Log.i(T, (saftP2W ? "SAFT_P2W_OK" : "SAFT_P2W_FAIL") + " " + p2wData.size() + " bytes " + p2wName);
            Log.i(T, (saftPlain && !saftZ ? "SAFT_JPG_UNCOMPRESSED_OK" : "SAFT_JPG_UNCOMPRESSED_FAIL") + " (Samsung sendUncompressed for .jpg)");
        }
    }
    /** Plain message on a SAFT session, split into SAP pieces. */
    private void saftSend(int sid, byte[] msg) throws Exception {
        Sess s = sessions.get(sid); boolean seqOn = SapMessages.hasSeq(s.qos, negVersion, 2);
        List<byte[]> ps = SapFragments.split(msg, SapFragments.pieceSize(SSDU, false));
        for (int i = 0; i < ps.size(); i++) framed(0, sid, SapMessages.wrapData(seqOn, s.outSeq++, SapMessages.withFlags(SapFragments.bits(i, ps.size()), ps.get(i))));
    }

    static String gzipBase64(String s) {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (GZIPOutputStream g = new GZIPOutputStream(o)) { g.write(s.getBytes(StandardCharsets.UTF_8)); }
            return Base64.getEncoder().encodeToString(o.toByteArray());
        } catch (IOException e) { throw new RuntimeException(e); }
    }
    /** Host-manager reply from the watch: 00 00 header + JSON, plain send. */
    private byte[] ecgEnvelope(String message, int seq, String type, JSONObject body) throws Exception {
        EcgProtocol.Envelope e = new EcgProtocol.Envelope();
        e.message = message; e.sender = EcgProtocol.WATCH_ID; e.receiver = EcgProtocol.PHONE_ID;
        e.seq = seq; e.type = type; e.body = body;
        return e.toBytes();
    }
    /** ECG hello on an open ECG session: the watch app's information request. */
    private void ecgHello(int sid) throws Exception {
        ecgSid = sid;
        JSONObject info = EcgProtocol.control("request", "information", new JSONObject()
            .put("device_id", "sim").put("device_name", "Galaxy Watch3 (sim)").put("app_version", "1.3.0").put("tnc", false).put("wrist_position", "").put("system_wrist", "left"));
        ecgSend(ecgEnvelope("REQUEST", 12, "MESSAGE", info));
    }
    /** Health hello on an open health session: capability, then a SYNC_DATA request (seq 5). */
    private void pedoHello(int sid) throws Exception {
        Sess ps = sessions.get(sid); pedoSid = sid;
            // Capability as this watch generation reports it: no wearable_message on older watches, whose
            // health protocol and compression then come from protocol_version / protocol_feature.
            String cap = "{\"capability_type\":\"com.samsung.wearable.app.shealth.REQUEST_CAPABILITY\",\"sender\":\"wearable\",\"receiver\":\"shealth\","
                + "\"protocol_version\":" + pr.healthProtocol + ",\"device_type\":" + pr.healthDeviceType + ",\"device_id\":\"sim\","
                + (pr.healthMessageVersion != null ? "\"wearable_message\":{\"message_version\":" + pr.healthMessageVersion + ",\"message_support\":true,\"message_compression\":false},"
                                                   : "\"protocol_feature\":{\"wearable_messaging\":\"true\",\"compression\":\"true\",\"long_term_sync\":\"true\"},")
                + "\"sync_address\":{\"common_sync\":\"com.samsung.wearable.shealth.syncmanager\"}}";
            // Below protocol 4.51 a request carries no message_info action (Samsung Health reads it as SYNC_DATA).
            String body = "{\"SYNC_REQUEST\":[{\"device_info\":[{\"device\":\"" + pr.model + "\",\"is_last_chunk\":true,\"last_sync_time\":1}]},"
                + (pr.olderHealth() ? "" : "{\"message_info\":[{\"action\":\"SYNC_DATA\"}]},")
                + "{\"com.samsung.shealth.tracker.pedometer_step_count\":[{\"datauuid\":\"sim-s1\",\"start_time\":1795000000000,\"end_time\":1795000059999,\"time_offset\":0,\"count\":123}]}]}";
            double mv = pr.healthMessage();
            String sentBody = mv < 5.01 ? gzipBase64(body) : body;                 // below 5.01 bodies are compressed
            String msgName = Math.abs(mv - 4.01) < 1e-4 ? "com.samsung.tizengear.shealth.REMOTE_REQUEST" : "REQUEST";
            String env = "{\"message\":\"" + msgName + "\",\"sender\":\"com.samsung.wearable.shealth.syncmanager\",\"receiver\":\"com.samsung.android.app.shealth.wearable.syncmanager\","
                + "\"version\":" + mv + ",\"device\":\"" + pr.healthDeviceType + "\",\"sequence_num\":5,\"type\":\"DATA\",\"body\":" + AlarmCodec.quote(sentBody) + "}";
            for (String m2 : new String[]{ cap, env })
                framed(0, pedoSid, SapMessages.wrapData(false, 0, SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, ps.cipher.encrypt(m2.getBytes(StandardCharsets.UTF_8)))));
            Log.i(T, "sent health capability + SYNC_DATA (seq 5)");
    }
    private void ecgSend(byte[] m) throws Exception {
        Sess es = sessions.get(ecgSid);                                   // a recording takes several pieces, each encrypted
        List<byte[]> ps = SapFragments.split(m, SapFragments.pieceSize(SSDU, true));
        for (int i = 0; i < ps.size(); i++)
            framed(0, ecgSid, SapMessages.wrapData(false, 0, SapMessages.withFlags(SapFragments.bits(i, ps.size()) | SapProtocol.MSGFLAG_ENCRYPTED, es.cipher.encrypt(ps.get(i)))));
    }

    private void hm(String json, Sess s) throws Exception {
        byte[] b = json.getBytes(StandardCharsets.UTF_8), f = new byte[b.length + 2]; System.arraycopy(b, 0, f, 2, b.length);
        framed(0, HM_SID, SapMessages.wrapData(false, 0, SapMessages.withFlags(0, f)));
    }

    private void onControl(byte[] m) throws Exception {
        int type = m[0] & 0xFF;
        if (type == SapProtocol.MSG_SERVICE_CONN_CREATE_REQ) {           // phone -> watch
            ConnRequest q = ConnRequest.parse(m);
            if (SapProtocol.CAP_PROFILE.equals(q.profile) && negVersion >= SapProtocol.CAP_RESERVED_MIN_VERSION) {
                // a real watch (SM-R850, 1025) closes the link on this: capability uses the reserved session
                Log.e(T, "CAP_FAIL the phone opened capability discovery with a connection request at version " + negVersion);
                return;
            }
            ConnResponse r = new ConnResponse(); r.acceptorId = q.acceptorId; r.initiatorId = q.initiatorId; r.profile = q.profile; r.status = 0;
            if (watchLike() && !phoneAnsweredUs) {                       // a real Watch3 refuses these with status 1
                r.status = 1; framed(0, SapProtocol.DEFAULT_SESSION, r.toBytes());
                Log.e(T, "CONN_EARLY_FAIL the phone opened " + q.profile + " before answering our discovery query");
                return;
            }
            boolean clash = false; for (ChannelReq c : q.channels) clash |= sessions.containsKey(c.sessionId);
            boolean firstBcm = "/system/bcmservice".equals(q.profile) && !bcmRejectedOnce;
            if (clash || firstBcm) {                                      // as Samsung: "Session ID collision ... Rejecting"
                if (firstBcm) bcmRejectedOnce = true;                     // once per run, so the phone's retry is always tested
                r.status = 1; framed(0, SapProtocol.DEFAULT_SESSION, r.toBytes());
                Log.i(T, "SIM rejected the phone's " + q.profile + (clash ? " (session number clash)" : " (simulated session clash, once)"));
                return;
            }
            for (ChannelReq c : q.channels) {
                boolean phoneProvides = !"/system/watch_pedometer".equals(q.profile) && !"/app/health/samd/ecg".equals(q.profile) && !"/system/bcmservice".equals(q.profile);   // phone opened one of ITS providers
                CipherChannel cc = SapProtocol.CAP_PROFILE.equals(q.profile) ? null
                        : phoneProvides ? wsm.openChannel(q.initiatorId, q.acceptorId) : wsm.openChannel(q.acceptorId, q.initiatorId);
                Sess ns = new Sess(q.profile, c.qosType, cc); ns.ch = c.channelId; sessions.put(c.sessionId, ns);
                r.sessions.add(c.sessionId);
                if ("/system/filetransfer".equals(q.profile) && c.channelId == 100) p2wCtrlSid = c.sessionId;
            }
            framed(0, SapProtocol.DEFAULT_SESSION, r.toBytes());
            if ("/system/watch_pedometer".equals(q.profile)) pedoHello(q.channels.get(0).sessionId);   // the phone opened it (on demand)
            if ("/app/health/samd/ecg".equals(q.profile)) {               // the phone opened it (on demand)
                Log.i(T, "ECG_PHONE_OPENED acceptor=" + q.acceptorId);
                ecgHello(q.channels.get(0).sessionId);
            }
            if ("/system/filetransfer".equals(q.profile))
                Log.i(T, (q.channels.size() == 2 && q.acceptorId == WATCH_FT_CONSUMER ? "SAFT_CONN_OK" : "SAFT_CONN_FAIL") + " phone opened filetransfer with " + q.channels.size() + " channel(s)");
            if ("/system/alarm".equals(q.profile))
                Log.i(T, (q.acceptorId == WATCH_ALARM_CONSUMER ? "PHONE_OPENED_ALARM" : "PHONE_OPENED_ALARM_FAIL") + " acceptor=" + q.acceptorId + " initiator=" + q.initiatorId);
            else if ("/system/watch_pedometer".equals(q.profile))
                Log.i(T, "PEDO_PHONE_OPENED acceptor=" + q.acceptorId + " initiator=" + q.initiatorId);
            else if ("/system/bcmservice".equals(q.profile))
                Log.i(T, (q.acceptorId == WATCH_BCM_PROVIDER && q.channels.get(0).channelId == 222 ? "BCM_CONN_OK" : "BCM_CONN_FAIL") + " acceptor=" + q.acceptorId);
            else Log.i(T, "accepted phone connection to " + q.profile);
        } else if (type == SapProtocol.MSG_SERVICE_CONN_TERM_RSP) {
            Log.i(T, "SAFT_TERM_RSP status=" + (m[m.length - 1] & 0xFF));
        } else if (type == SapProtocol.MSG_SERVICE_CONN_CREATE_RSP) {    // reply to our requests
            ConnResponse r = ConnResponse.parse(m);
            Log.i(T, "phone answered " + r.profile + " status=" + r.status);
            if (r.status != 0 && reopen(r.profile)) return;
            if (r.status == 0 && SapProtocol.CAP_PROFILE.equals(r.profile))
                framed(0, CAP_SID, SapMessages.capQuery(2, 1, ASKED));
            if (r.status == 0 && "/system/NotificationService".equals(r.profile))
                Log.i(T, "NOTIF_SESSION_OPEN");
            if ("/system/watch_pedometer".equals(r.profile)) {                 // the phone accepted our health connection
                Log.i(T, (r.status == 0 && r.sessions.contains(PEDO_SID) ? "PEDO_CONN_OK" : "PEDO_CONN_FAIL") + " phone accepted the watch's health connection, status " + r.status);
                if (r.status == 0) pedoHello(PEDO_SID);
            }
            if ("/app/health/samd/ecg".equals(r.profile)) {
                Log.i(T, (r.status == 0 && r.sessions.contains(ECG_SID) ? "ECG_CONN_OK" : "ECG_CONN_FAIL") + " phone accepted the watch's ECG connection, status " + r.status);
                if (r.status == 0) ecgHello(ECG_SID);
            }
            if ("/system/filetransfer".equals(r.profile)) {
                Log.i(T, (r.status == 0 && r.sessions.size() == 2 ? "SAFT_ACCEPTED_OK" : "SAFT_ACCEPTED_FAIL") + " phone accepted our 2-channel filetransfer, status " + r.status);
                if (r.status == 0) saftSend(FT_CTRL_SID, ("{\"msgId\":\"filetransfer-setup-req\",\"transId\":42,\"fileName\":\"" + SAFT_W2P_NAME + "\",\"filePath\":\"/opt/usr/media/Recordings/" + SAFT_W2P_NAME
                    + "\",\"fileSize\":3000,\"peerId\":\"0\",\"containerId\":\"" + WATCH_FT_PROVIDER + "\",\"accId\":1}").getBytes(StandardCharsets.UTF_8));
            }
            if (r.status == 0 && "/wearable/cameracontrol".equals(r.profile))   // Camera Controller opened on the watch
                camSend(sessions.get(CAM_SID), "{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"02:00:00:aa:bb:cc\"}");
            if (r.status == 0 && "/system/fmp".equals(r.profile)) {
                Sess f = sessions.get(FMP_SID);
                byte[] req = "{\"msgId\":\"fmp-startalert-req\",\"time\":\"30\"}".getBytes(StandardCharsets.UTF_8);
                framed(0, FMP_SID, SapMessages.wrapData(SapMessages.hasSeq(f.qos, negVersion, 2), f.outSeq++,
                        SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, f.cipher.encrypt(req))));
                Log.i(T, "sent fmp-startalert-req");
            }
        }
    }

    private void simCapQuery(int sid) throws Exception {
        capQuerySent = true;
        framed(0, sid, SapMessages.capQuery(SapProtocol.CAP_QUERY_SYNC, 0, ASKED));
    }

    private void onCapability(int sid, byte[] m) throws Exception {
        int type = m[0] & 0xFF;
        if (type == SapProtocol.CAP_QUERY) {                               // phone asks what we provide
            CapProvider p = new CapProvider(0, "pedometer");
            p.services.add(new CapService(WATCH_PEDO_PROVIDER, "/system/watch_pedometer", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_PROVIDER, 0));
            p.services.add(new CapService(WATCH_ECG_PROVIDER, "/app/health/samd/ecg", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_PROVIDER, 0));
            if (watchLike()) p.services.add(new CapService(WATCH_BCM_PROVIDER, "/system/bcmservice", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_PROVIDER, 0));
            CapProvider cons = new CapProvider(0x1234, "alarm_consumer");     // watch consumers of phone providers
            cons.services.add(new CapService(WATCH_ALARM_CONSUMER, "/system/alarm", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_CONSUMER, 0));
            cons.services.add(new CapService(WATCH_FT_CONSUMER, "/system/filetransfer", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_CONSUMER, 0));
            // From version 774 a real watch ORs flag bits into the role byte (bit 2 socket, bit 3 message
            // exchange): an SM-R850 sends 4 for a provider and 5 for a consumer. Do the same.
            if (negVersion >= SapProtocol.CAP_ROLE_FLAGS_MIN_VERSION)
                for (CapProvider cp : List.of(p, cons))
                    for (int i = 0; i < cp.services.size(); i++) {
                        CapService c = cp.services.get(i);
                        cp.services.set(i, new CapService(c.componentId, c.profile, c.aspVersion, c.role | SapProtocol.CAP_ROLE_SOCKET, c.connTimeout));
                    }
            framed(0, sid, SapMessages.capResponse(3, 1, List.of(p, cons)));
            if (sid == SapProtocol.CAP_RESERVED_SESSION && !capQuerySent) simCapQuery(sid);   // as Samsung: then asks in turn
        } else if (type == SapProtocol.CAP_RESPONSE) {                     // phone's services
            phoneAnsweredUs = true;
            notifAgent = -1; ftConsumer = -1; fmpAgent = -1; hmAgent = -1; camAgent = -1; pedoAgent = -1; ecgAgent = -1;
            for (CapProvider p : SapMessages.parseCapResponse(m))
                for (CapService s : p.services)
                    if (s.profile.equals("/system/NotificationService") && s.role == SapProtocol.ROLE_PROVIDER) notifAgent = s.componentId;
                    else if (s.profile.equals("/system/fmp") && s.role == SapProtocol.ROLE_PROVIDER) fmpAgent = s.componentId;
                    else if (s.profile.equals("/wearable/cameracontrol") && s.role == SapProtocol.ROLE_PROVIDER) camAgent = s.componentId;
                    else if (s.profile.equals("/system/hostmanager") && s.role == SapProtocol.ROLE_PROVIDER) hmAgent = s.componentId;
                    else if (s.profile.equals("/system/watch_pedometer") && s.role == SapProtocol.ROLE_CONSUMER) pedoAgent = s.componentId;
                    else if (s.profile.equals("/app/health/samd/ecg") && s.role == SapProtocol.ROLE_CONSUMER) ecgAgent = s.componentId;
                    else if (s.profile.equals("/system/filetransfer") && s.role == SapProtocol.ROLE_CONSUMER) { ftConsumer = s.componentId; ftConsumerAgent = ftConsumer; }
            // like Samsung: ordinary components must be 256..65279
            if (notifAgent >= 0 && (notifAgent < 256 || notifAgent > 65279)) { Log.e(T, "CAP_FAIL component id out of Samsung range: " + notifAgent); return; }
            Log.i(T, (notifAgent > 0 ? "CAP_OK" : "CAP_FAIL") + " phone NotificationService agent=" + notifAgent);
            if (notifAgent <= 0) return;
            // the watch opens its connections on the phone
            openNotif(); openSaft(); openCam(); openFmp();
            openPedo(); openEcg();                                      // a real Watch3 opens health and ECG itself
            if (watchLike()) hmAfterFe = true; else openHm();          // a real Watch3 waits for the feature exchange
        }
    }

    /** A session number free on this connection: the preferred one, else a random one (as Samsung). */
    private int pick(int preferred, int... notThese) {
        Set<Integer> no = new HashSet<>(); for (int x : notThese) no.add(x);
        int id = preferred; Random rng = new Random();
        while (sessions.containsKey(id) || no.contains(id) || refused.contains(id) || id == CAP_SID) id = rng.nextInt(990) + 17;
        return id;
    }
    /** The phone rejected one of our requests: if it was a session clash, open again with new numbers (twice at most). */
    private boolean reopen(String profile) throws Exception {
        int n = reopened.merge(profile, 1, Integer::sum);
        if (n > 2) return false;
        Log.i(T, "SIM reopening " + profile + " (the phone rejected it: a session number clash), attempt " + (n + 1));
        // a refused number may be one the phone holds (unknown to us): never ask for it again
        switch (profile) {
            case "/system/NotificationService": sessions.remove(NOTIF_SID); refused.add(NOTIF_SID); openNotif(); return true;
            case "/system/hostmanager": sessions.remove(HM_SID); refused.add(HM_SID); openHm(); return true;
            case "/system/filetransfer": sessions.remove(FT_CTRL_SID); sessions.remove(FT_DATA_SID); refused.add(FT_CTRL_SID); refused.add(FT_DATA_SID); openSaft(); return true;
            case "/wearable/cameracontrol": sessions.remove(CAM_SID); refused.add(CAM_SID); openCam(); return true;
            case "/system/watch_pedometer": sessions.remove(PEDO_SID); refused.add(PEDO_SID); openPedo(); return true;
            case "/app/health/samd/ecg": sessions.remove(ECG_SID); refused.add(ECG_SID); openEcg(); return true;
            case "/system/fmp": sessions.remove(FMP_SID); refused.add(FMP_SID); openFmp(); return true;
            default: return false;
        }
    }
    private int pedoAgent = -1, ecgAgent = -1, PEDO_SID = 61, ECG_SID = 62;
    private void openPedo() throws Exception {
        if (pedoAgent <= 0) { Log.e(T, "PEDO_CONN_FAIL phone advertised no /system/watch_pedometer consumer"); return; }
        PEDO_SID = pick(PEDO_SID);
        sessions.put(PEDO_SID, new Sess("/system/watch_pedometer", SapProtocol.QOS_RELIABILITY_DISABLE, wsm.openChannel(WATCH_PEDO_PROVIDER, pedoAgent)));
        ConnRequest q = new ConnRequest(); q.acceptorId = pedoAgent; q.initiatorId = WATCH_PEDO_PROVIDER; q.profile = "/system/watch_pedometer";
        q.channels.add(new ChannelReq(PEDO_SID, 999, SapProtocol.QOS_RELIABILITY_DISABLE, SapProtocol.RATE_LOW, SapProtocol.PRIO_LOW, 1));
        framed(0, SapProtocol.DEFAULT_SESSION, q.toBytes());
    }
    private void openEcg() throws Exception {
        if (ecgAgent <= 0) return;                                       // ECG off on the phone: not advertised
        ECG_SID = pick(ECG_SID, PEDO_SID);
        sessions.put(ECG_SID, new Sess("/app/health/samd/ecg", SapProtocol.QOS_RELIABILITY_DISABLE, wsm.openChannel(WATCH_ECG_PROVIDER, ecgAgent)));
        ConnRequest q = new ConnRequest(); q.acceptorId = ecgAgent; q.initiatorId = WATCH_ECG_PROVIDER; q.profile = "/app/health/samd/ecg";
        q.channels.add(new ChannelReq(ECG_SID, 992, SapProtocol.QOS_RELIABILITY_DISABLE, SapProtocol.RATE_LOW, SapProtocol.PRIO_LOW, 1));
        framed(0, SapProtocol.DEFAULT_SESSION, q.toBytes());
    }
    private void openNotif() throws Exception {
        NOTIF_SID = pick(NOTIF_SID);
        sessions.put(NOTIF_SID, new Sess("/system/NotificationService", SapProtocol.QOS_RELIABILITY_ENABLE,
                wsm.openChannel(notifAgent, WATCH_NOTIF_CONSUMER)));
        ConnRequest q = new ConnRequest(); q.acceptorId = notifAgent; q.initiatorId = WATCH_NOTIF_CONSUMER; q.profile = "/system/NotificationService";
        q.channels.add(new ChannelReq(NOTIF_SID, 104, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
        framed(0, SapProtocol.DEFAULT_SESSION, q.toBytes());
    }
    private void openHm() throws Exception {
        if (hmAgent > 0) {                                           // open the host manager (QoS 4, ch 103)
            HM_SID = pick(HM_SID);
            sessions.put(HM_SID, new Sess("/system/hostmanager", SapProtocol.QOS_RELIABILITY_DISABLE, wsm.openChannel(hmAgent, WATCH_HM_CONSUMER)));
            ConnRequest h = new ConnRequest(); h.acceptorId = hmAgent; h.initiatorId = WATCH_HM_CONSUMER; h.profile = "/system/hostmanager";
            h.channels.add(new ChannelReq(HM_SID, 103, SapProtocol.QOS_RELIABILITY_DISABLE, 0, 1, 2));
            framed(0, SapProtocol.DEFAULT_SESSION, h.toBytes());
        }
    }
    private void openSaft() throws Exception {
        if (ftConsumer > 0) {                                        // watch sends a file: open the phone's SAFT consumer, ch 100 + 101
            FT_CTRL_SID = pick(FT_CTRL_SID); FT_DATA_SID = pick(FT_DATA_SID, FT_CTRL_SID);
            Sess c1 = new Sess("/system/filetransfer", SapProtocol.QOS_RELIABILITY_ENABLE, wsm.openChannel(WATCH_FT_PROVIDER, ftConsumer)); c1.ch = 100;
            Sess c2 = new Sess("/system/filetransfer", SapProtocol.QOS_RELIABILITY_ENABLE, wsm.openChannel(WATCH_FT_PROVIDER, ftConsumer)); c2.ch = 101;
            sessions.put(FT_CTRL_SID, c1); sessions.put(FT_DATA_SID, c2);
            ConnRequest f = new ConnRequest(); f.acceptorId = ftConsumer; f.initiatorId = WATCH_FT_PROVIDER; f.profile = "/system/filetransfer";
            f.channels.add(new ChannelReq(FT_CTRL_SID, 100, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 1, 1));
            f.channels.add(new ChannelReq(FT_DATA_SID, 101, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
            framed(0, SapProtocol.DEFAULT_SESSION, f.toBytes());
        } else Log.e(T, "SAFT_FAIL phone advertised no /system/filetransfer consumer");
    }
    private void openCam() throws Exception {
        if (camAgent > 0) {                                          // the camera remote, as the watch's Camera Controller
            CAM_SID = pick(CAM_SID);
            sessions.put(CAM_SID, new Sess("/wearable/cameracontrol", SapProtocol.QOS_RELIABILITY_ENABLE, wsm.openChannel(camAgent, WATCH_CAM_CONSUMER)));
            ConnRequest k = new ConnRequest(); k.acceptorId = camAgent; k.initiatorId = WATCH_CAM_CONSUMER; k.profile = "/wearable/cameracontrol";
            k.channels.add(new ChannelReq(CAM_SID, 127, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
            framed(0, SapProtocol.DEFAULT_SESSION, k.toBytes());
        } else Log.e(T, "CAM_FAIL phone advertised no /wearable/cameracontrol provider");
    }
    private void openFmp() throws Exception {
        if (fmpAgent > 0) {                                          // also open find-my-phone
            FMP_SID = pick(FMP_SID);
            sessions.put(FMP_SID, new Sess("/system/fmp", SapProtocol.QOS_RELIABILITY_ENABLE, wsm.openChannel(fmpAgent, WATCH_FMP_CONSUMER)));
            ConnRequest f = new ConnRequest(); f.acceptorId = fmpAgent; f.initiatorId = WATCH_FMP_CONSUMER; f.profile = "/system/fmp";
            f.channels.add(new ChannelReq(FMP_SID, 103, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 1));
            framed(0, SapProtocol.DEFAULT_SESSION, f.toBytes());
        }
    }

    /** One camera-remote message to the phone, plain (Samsung's camera service doesn't use secureSend). */
    private void camSend(Sess k, String json) throws Exception {
        framed(0, CAM_SID, SapMessages.wrapData(SapMessages.hasSeq(k.qos, negVersion, 2), k.outSeq++,
            SapMessages.withFlags(0, json.getBytes(StandardCharsets.UTF_8))));
        Log.i(T, "sent " + json);
    }
}
