import io.github.nicosp.watchbridge.transport.*;
import io.github.nicosp.watchbridge.transport.SapMessages.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Byte-exact tests for the corrected transport (layouts from sapd + Samsung code). */
public class SapMessagesTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static void eq(String n, long g, long e) { ok(n + " (got=" + g + " exp=" + e + ")", g == e); }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] b(int... v) { byte[] r = new byte[v.length]; for (int i = 0; i < v.length; i++) r[i] = (byte) v[i]; return r; }

    /** A watch peer description (type 5) byte-for-byte in Samsung's classic layout (h0.b.F). */
    static byte[] watchPeer(int version, int clMode, boolean trailer) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(5); o.write(version >> 8); o.write(version); o.write(0); o.write(7);   // type, ver, sw=7
        o.write(0);                                                                       // configCode
        o.write(0); o.write(0); o.write(0x10); o.write(0);                                // APDU u32 = 4096
        o.write(0x02); o.write(0); o.write(0); o.write(5); o.write(0); o.write(30);      // SSDU=512 sessions=5 timeout=30
        o.write(2); o.write(0); o.write(8); o.write(clMode);                              // tlMode=2 tlWindow=8 clMode
        byte[] s = "SM-R840;Samsung;Galaxy Watch3 (1A2B);SWatch;".getBytes(StandardCharsets.UTF_8);
        o.write(s, 0, s.length);
        if (trailer) {
            byte[] id = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0".getBytes(StandardCharsets.UTF_8);
            o.write(id, 0, 36); o.write(3); o.write(1); o.write(9);                      // devCategory, compression, svc count
        }
        return o.toByteArray();
    }

    public static void main(String[] a) throws Exception {
        System.out.println("Framing (raw pre-auth / CRC / 1-byte length):");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        SapFrame.write(o, b(0xAA, 0xBB, 0xCC), 2, false);
        ok("raw = [00 03][aa bb cc]", hex(o.toByteArray()).equals("0003aabbcc"));
        ok("raw round-trip", Arrays.equals(SapFrame.read(new ByteArrayInputStream(o.toByteArray()), 2, false), b(0xAA, 0xBB, 0xCC)));
        o = new ByteArrayOutputStream(); SapFrame.write(o, b(1, 2, 3, 4), 2, true);
        eq("crc 2B frame size 2+2+4+2", o.size(), 10);
        ok("crc 2B round-trip", Arrays.equals(SapFrame.read(new ByteArrayInputStream(o.toByteArray()), 2, true), b(1, 2, 3, 4)));
        ok("crc 2B == legacy writePayload", Arrays.equals(o.toByteArray(), legacy(b(1, 2, 3, 4))));
        o = new ByteArrayOutputStream(); SapFrame.write(o, b(9, 8), 1, true);
        ok("crc 1B = [02][02][09 08][crc]", hex(o.toByteArray()).startsWith("02020908") && o.size() == 6);
        ok("crc 1B round-trip", Arrays.equals(SapFrame.read(new ByteArrayInputStream(o.toByteArray()), 1, true), b(9, 8)));
        boolean threw = false; try { SapFrame.write(new ByteArrayOutputStream(), new byte[300], 1, false); } catch (IOException e) { threw = true; }
        ok("1B length rejects >255", threw);
        byte[] bad = o.toByteArray(); bad[2] ^= 1; threw = false;
        try { SapFrame.read(new ByteArrayInputStream(bad), 1, true); } catch (IOException e) { threw = true; }
        ok("1B payload CRC mismatch detected", threw);

        System.out.println("Link rules (Samsung SAConnection / reconfigureConnection):");
        ok("crc on if clMode==1", SapProtocol.crcEnabled(1544, 1));
        ok("crc on if version==513", SapProtocol.crcEnabled(513, 0));
        ok("crc off otherwise", !SapProtocol.crcEnabled(1544, 0));
        eq("length 2 if version<1025", SapProtocol.lengthSize(773, 100), 2);
        eq("length 1 if v>=1025 & CSDU<=256", SapProtocol.lengthSize(1025, 256), 1);
        eq("length 2 if CSDU unknown", SapProtocol.lengthSize(1544, -1), 2);
        eq("aspVersion(2,0)=0x0200", SapProtocol.aspVersion(2, 0), 0x0200);

        System.out.println("Peer description (Samsung classic layout h0.b.F / h0.b.j):");
        PeerDescription p = PeerDescription.parse(watchPeer(1544, 1, true));
        eq("type 5", p.type, 5); eq("protocolVersion", p.protocolVersion, 1544); eq("apdu", p.apdu, 4096);
        eq("ssdu", p.ssdu, 512); eq("sessions", p.sessions, 5); eq("timeout", p.timeout, 30);
        eq("tlWindow", p.tlWindow, 8); eq("clMode", p.clMode, 1); eq("configCode", p.configCode, 0);
        ok("strings", p.product.equals("SM-R840") && p.name.equals("Galaxy Watch3 (1A2B)") && p.profile.equals("SWatch"));
        ok("trailer: unique id", "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0".equals(p.uniqueId));
        ok("trailer: devCategory/compression/count", p.devCategory == 3 && p.compression == 1 && p.serviceCount == 9);
        PeerDescription pn = PeerDescription.parse(watchPeer(1544, 1, false));
        ok("trailer optional (absent ok)", pn.uniqueId == null && pn.compression == -1 && pn.profile.equals("SWatch"));
        PeerDescription po = PeerDescription.parse(watchPeer(517, 0, true));
        ok("v<518: 36-byte id not read", po.uniqueId == null && po.devCategory == -1);
        PeerDescription r = p.reply("WatchBridge", "generic", "WatchBridge", "SWatch", "11111111-2222-3333-4444-555555555555", 8);
        byte[] rb = r.toBytes();
        eq("reply type 6", rb[0], 6); eq("reply version 1025", ((rb[1] & 0xFF) << 8) | (rb[2] & 0xFF), 1025);
        eq("reply sw 513", ((rb[3] & 0xFF) << 8) | (rb[4] & 0xFF), 513);
        eq("reply status 0", rb[5], 0); eq("reply configCode 2", rb[6], 2);
        PeerDescription rp = PeerDescription.parse(rb);
        ok("reply negotiated mins", rp.apdu == 4096 && rp.ssdu == 512 && rp.sessions == 5 && rp.timeout == 30 && rp.tlWindow == 8);
        ok("reply tlMode kept when equal, clMode=min", rp.tlMode == 2 && rp.clMode == 1);
        ok("reply trailer: id, compression ON (watch offered 1), count", "11111111-2222-3333-4444-555555555555".equals(rp.uniqueId) && rp.compression == 1 && rp.serviceCount == 8);
        ok("reply compression OFF when watch offers 0/absent", PeerDescription.parse(PeerDescription.parse(watchPeer(1544, 1, false)).reply("a", "b", "c", "SWatch", "x", 1).toBytes()).compression == 0);
        ok("reply strings", rp.profile.equals("SWatch") && rp.product.equals("WatchBridge"));
        eq("negotiateVersion(1544)=1025", SapProtocol.negotiateVersion(1544), 1025);
        eq("negotiateVersion(771)=771", SapProtocol.negotiateVersion(771), 771);
        ok("auth skipped only if v<=512 or (v>=1025 & authMode 0)", SapProtocol.skipAuth(512, 3) && !SapProtocol.skipAuth(771, 0) && !SapProtocol.skipAuth(1025, 3));
        eq("classic RFCOMM lengths = 2 (CSDU 65531)", SapProtocol.lengthSize(1025, SapProtocol.PHONE_CSDU), 2);

        System.out.println("Security frame:");
        byte[] sf = SapMessages.securityFrame(0x11, 0, b(2, 5, 6, 0xAB, 0xCD, 0xEF));
        ok("[type][authType][AuthPacket]", hex(sf).equals("1100020506abcdef"));
        eq("authType", SapMessages.securityAuthType(b(0x10, 1, 9)), 1);
        ok("payload", Arrays.equals(SapMessages.securityPayload(sf), b(2, 5, 6, 0xAB, 0xCD, 0xEF)));

        System.out.println("Service connection (session 0x3FF):");
        ConnRequest q = new ConnRequest(); q.acceptorId = 0xFFFF; q.initiatorId = 0xFFFF; q.profile = SapProtocol.CAP_PROFILE;
        q.channels.add(new ChannelReq(1, 255, 3, 1, 2, 1));
        byte[] qb = q.toBytes();
        String expect = "01ffffffff" + hex((SapProtocol.CAP_PROFILE + ";").getBytes(StandardCharsets.UTF_8)) + "0001" + "0001" + "00ff" + "030102" + "01";
        ok("capability request bytes == sapd layout", hex(qb).equals(expect));
        ConnRequest qp = ConnRequest.parse(qb);
        ok("request round-trip", qp.acceptorId == 0xFFFF && qp.profile.equals(SapProtocol.CAP_PROFILE)
                && qp.channels.get(0).channelId == 255 && qp.channels.get(0).qosType == 3 && qp.channels.get(0).payloadType == 1);
        ConnResponse rs = new ConnResponse(); rs.acceptorId = 2; rs.initiatorId = 77; rs.profile = "/system/NotificationService"; rs.status = 0; rs.sessions.add(4);
        ConnResponse rsp = ConnResponse.parse(rs.toBytes());
        ok("response round-trip", rsp.acceptorId == 2 && rsp.initiatorId == 77 && rsp.status == 0 && rsp.sessions.get(0) == 4);
        eq("response type byte", rs.toBytes()[0], 2);

        System.out.println("Capability discovery:");
        byte[] cq = SapMessages.capQuery(2, 1, List.of("/system/NotificationService", "/system/hostmanager"));
        ok("query header [01][02][00000001][02]", hex(cq).startsWith("01020000000102"));
        ok("query profiles", SapMessages.parseCapQueryProfiles(cq).equals(List.of("/system/NotificationService", "/system/hostmanager")));
        CapProvider pr = new CapProvider(0, "NotificationService");
        pr.services.add(new CapService(2, "/system/NotificationService", SapProtocol.aspVersion(2, 0), SapProtocol.ROLE_PROVIDER, 0));
        byte[] cr = SapMessages.capResponse(3, 1, List.of(pr));
        List<CapProvider> crp = SapMessages.parseCapResponse(cr);
        ok("response round-trip", crp.size() == 1 && crp.get(0).services.get(0).aspVersion == 0x0200
                && crp.get(0).services.get(0).componentId == 2 && crp.get(0).services.get(0).profile.equals("/system/NotificationService"));
        ok("response header [02][03][00000001][0001]", hex(cr).startsWith("0203000000010001"));
        // A real SM-R850 (version 1025) ORs flag bits into the role byte: 4 = provider + socket, 5 = consumer + socket.
        CapProvider fl = new CapProvider(0x5759, "x");
        fl.services.add(new CapService(219, "/system/watch_pedometer", SapProtocol.aspVersion(1, 0), 4, 0));
        fl.services.add(new CapService(21369, "/system/hostmanager", SapProtocol.aspVersion(1, 0), 5, 0));
        fl.services.add(new CapService(65280, "/wearable/cameracontrol", SapProtocol.aspVersion(1, 0), 64, 0));
        List<CapService> fs = SapMessages.parseCapResponse(SapMessages.capResponse(3, 1, List.of(fl))).get(0).services;
        ok("role byte 4 reads as provider, 5 as consumer, 64 as provider (role is bits 0-1)",
                fs.get(0).role == SapProtocol.ROLE_PROVIDER && fs.get(1).role == SapProtocol.ROLE_CONSUMER && fs.get(2).role == SapProtocol.ROLE_PROVIDER);
        // Query types 2 and 3 carry a checksum; other types don't (Samsung SACapexFrameUtils).
        byte[] q1 = {1, 1, 1, '/', 'a', ';'};
        ok("query type 1 has no checksum", SapMessages.parseCapQueryProfiles(q1).equals(List.of("/a")));

        System.out.println("Data body (Samsung parseDataPayload / determineFrameProcedure) + acks + header:");
        int Q5 = SapProtocol.QOS_RELIABILITY_ENABLE, Q4 = SapProtocol.QOS_RELIABILITY_DISABLE, Q3 = SapProtocol.QOS_RESTRICTED;
        ok("seq only for QoS 5 with tlMode retransmission bit", SapMessages.hasSeq(Q5, 1025, 2) && SapMessages.hasSeq(Q5, 1025, 3)
                && !SapMessages.hasSeq(Q5, 1025, 0) && !SapMessages.hasSeq(Q5, 1025, 1) && !SapMessages.hasSeq(Q4, 1025, 2) && !SapMessages.hasSeq(Q3, 1025, 2));
        ok("v513 always sequences QoS 5", SapMessages.hasSeq(Q5, 513, 0));
        ok("reliable = [seq][msg] (no fragment byte)", hex(SapMessages.wrapData(true, 7, b(0x04, 0xEE))).equals("000704ee"));
        ok("unreliable = [msg] (no fragment byte)", hex(SapMessages.wrapData(false, 7, b(0x00, 0xEE))).equals("00ee"));
        byte[][] out = new byte[1][];
        int sq = SapMessages.unwrapData(true, b(0, 9, 0x04, 1, 2), out);
        ok("unwrap reliable", sq == 9 && Arrays.equals(out[0], b(0x04, 1, 2)));
        ok("unwrap unreliable", SapMessages.unwrapData(false, b(0x00, 5), out) == -1 && Arrays.equals(out[0], b(0x00, 5)));
        ok("blockAck = [01][seq]", hex(SapMessages.blockAck(0x1234)).equals("011234"));
        ok("flags byte prefix", hex(SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, b(0x99))).equals("0499"));

        System.out.println("Service registry:");
        SapService n = null; for (SapService s : SapService.defaults()) if (s.profile.equals("/system/NotificationService")) n = s;
        ok("notification ch104 reliable provider", n != null && n.channelId == 104 && n.qosType == 5 && n.role == SapProtocol.ROLE_PROVIDER);
        ok("capability agent 0xFFFF ch255", SapService.capability(0).agentId == 0xFFFF && SapService.capability(0).channelId == 255);

        System.out.println("Component-ID convention (Samsung getCandidateUid):");
        Set<Integer> ids = new HashSet<>(); boolean inRange = true;
        for (SapService sv : SapService.defaults()) { ids.add(sv.agentId); inRange &= sv.agentId >= 256 && sv.agentId <= 65279; }
        ok("all ids in 256..65279", inRange);
        eq("ids unique", ids.size(), SapService.defaults().size());
        boolean stable = true; List<SapService> d1 = SapService.defaults(), d2 = SapService.defaults();
        for (int i = 0; i < d1.size(); i++) stable &= d1.get(i).agentId == d2.get(i).agentId;
        ok("ids stable across runs", stable);
        eq("aleId = hashCode & 0xFFFF", SapService.aleId("io.github.nicosp.watchbridge"), "io.github.nicosp.watchbridge".hashCode() & 0xFFFF);
        Set<Integer> tk = new HashSet<>(); int ca = SapService.componentId("/x", 0, tk), cb = SapService.componentId("/x", 0, tk);
        ok("collision resolved", ca != cb && cb >= 256 && cb <= 65279);

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    static byte[] legacy(byte[] p) throws IOException { ByteArrayOutputStream o = new ByteArrayOutputStream(); SapFrame.writePayload(o, p); return o.toByteArray(); }
}
