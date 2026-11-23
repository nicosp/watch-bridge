// SPDX-License-Identifier: GPL-3.0-or-later
// Tests for FrameDecoder: a synthetic recording built with the transport's own
// message builders, decoded back.

import io.github.nicosp.watchbridge.services.FrameDecoder;
import io.github.nicosp.watchbridge.transport.*;
import io.github.nicosp.watchbridge.transport.SapMessages.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class FrameDecoderTests {
    static int pass, fail;
    static void check(String name, boolean ok) { if (ok) pass++; else fail++; System.out.println((ok ? "  PASS " : "  FAIL ") + name); }

    static final List<String> rec = new ArrayList<>();
    static long ms = 1_700_000_000_000L;
    static void frame(boolean out, byte[] b) {
        StringBuilder h = new StringBuilder(); for (byte x : b) h.append(String.format("%02x", x));
        rec.add((ms += 10) + (out ? " out " : " in  ") + b.length + " " + h);
    }
    static byte[] cat(byte[]... ps) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] p : ps) o.write(p, 0, p.length); return o.toByteArray();
    }
    static byte[] data(int sid, byte[] body) { return cat(SapFrame.header(0, SapProtocol.FRAME_DATA, 0, sid), body); }
    static byte[] ctrl(int sid, byte[] body) { return cat(SapFrame.header(0, SapProtocol.FRAME_CONTROL, 0, sid), body); }
    static byte[] authPacket(int ver, int type, int len) { byte[] p = new byte[len]; p[0] = (byte) ver; p[1] = (byte) type; p[2] = (byte) len; return p; }
    static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static byte[] watchPd() {
        PeerDescription p = new PeerDescription();
        p.type = 5; p.protocolVersion = 1544; p.softwareVersion = 7; p.configCode = 0;
        p.apdu = 65536; p.ssdu = 512; p.sessions = 5; p.timeout = 30; p.tlMode = 2; p.tlWindow = 8; p.clMode = 1;
        p.product = "SM-R840"; p.manufacturer = "Samsung"; p.name = "Galaxy Watch3 (ABCD)"; p.profile = "SWatch";
        p.uniqueId = "0123456789abcdef0123456789abcdef0123"; p.devCategory = 0; p.compression = 1; p.serviceCount = 12;
        return p.toBytes();
    }

    public static void main(String[] a) throws Exception {
        // Raw phase: peer description, success, WSM v2 authentication.
        frame(false, watchPd());
        PeerDescription reply = PeerDescription.parse(watchPd()); reply.type = 6; reply.status = 0;
        frame(true, reply.toBytes());
        frame(false, new byte[]{ 9 });
        frame(true, SapMessages.securityFrame(0x20, 0, authPacket(2, 6, 67)));
        frame(false, SapMessages.securityFrame(0x10, 0, authPacket(2, 0, 136)));
        frame(true, SapMessages.securityFrame(0x11, 0, authPacket(2, 1, 200)));
        frame(false, SapMessages.securityFrame(0x12, 0, authPacket(2, 2, 67)));

        // Capability discovery on session 5.
        ConnRequest cq = new ConnRequest(); cq.acceptorId = 0xFFFF; cq.initiatorId = 0xFFFF; cq.profile = SapProtocol.CAP_PROFILE;
        cq.channels.add(new ChannelReq(5, 255, SapProtocol.QOS_RESTRICTED, 1, 2, 1));
        frame(true, data(SapProtocol.DEFAULT_SESSION, cq.toBytes()));
        ConnResponse cr = new ConnResponse(); cr.acceptorId = 0xFFFF; cr.initiatorId = 0xFFFF; cr.profile = SapProtocol.CAP_PROFILE; cr.status = 0; cr.sessions.add(5);
        frame(false, data(SapProtocol.DEFAULT_SESSION, cr.toBytes()));
        CapProvider prov = new CapProvider(1, "Weather"); prov.services.add(new CapService(200, "/system/weather", 0x0100, SapProtocol.ROLE_CONSUMER, 10));
        frame(false, data(5, SapMessages.capResponse(3, 1, Collections.singletonList(prov))));

        // The watch opens weather (reliable QoS: sequence numbers on), session 7.
        ConnRequest wq = new ConnRequest(); wq.acceptorId = 300; wq.initiatorId = 200; wq.profile = "/system/weather";
        wq.channels.add(new ChannelReq(7, 103, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 2));
        frame(false, data(SapProtocol.DEFAULT_SESSION, wq.toBytes()));
        ConnResponse wr = new ConnResponse(); wr.acceptorId = 300; wr.initiatorId = 200; wr.profile = "/system/weather"; wr.status = 0; wr.sessions.add(7);
        frame(true, data(SapProtocol.DEFAULT_SESSION, wr.toBytes()));

        byte[] req = utf8("{\"msgId\":\"weather_req\",\"unit\":\"C\"}");
        frame(false, data(7, SapMessages.wrapData(true, 1, SapMessages.withFlags(0, req))));
        frame(false, data(7, SapMessages.wrapData(true, 1, SapMessages.withFlags(0, req))));     // retransmission
        frame(true, ctrl(7, SapMessages.blockAck(1)));
        frame(false, data(7, SapMessages.wrapData(true, 2, SapMessages.withFlags(SapProtocol.MSGFLAG_ENCRYPTED, new byte[101]))));
        StringBuilder big = new StringBuilder("{\"msgId\":\"weather_res\",\"days\":[");
        for (int i = 0; i < 60; i++) big.append(i > 0 ? "," : "").append("{\"temp\":20,\"code\":\"sunny\"}");
        byte[] bigJson = utf8(big.append("]}").toString());
        frame(true, data(7, SapMessages.wrapData(true, 1, SapMessages.withFlags(SapProtocol.MSGFLAG_COMPRESSED, SapCompression.deflate(bigJson)))));
        byte[] p1 = utf8("{\"msgId\":\"frag"), p2 = utf8("mented\"}");
        frame(true, data(7, SapMessages.wrapData(true, 2, SapMessages.withFlags(SapFragments.MORE, p1))));
        frame(true, data(7, SapMessages.wrapData(true, 3, SapMessages.withFlags(SapFragments.LAST, p2))));
        // Two connections on one profile (file transfer, one per direction); the watch
        // closes its own, and the phone's keeps working.
        ConnRequest fa = new ConnRequest(); fa.acceptorId = 401; fa.initiatorId = 501; fa.profile = "/system/filetransfer";
        fa.channels.add(new ChannelReq(20, 100, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 2));
        frame(true, data(SapProtocol.DEFAULT_SESSION, fa.toBytes()));
        ConnRequest fb = new ConnRequest(); fb.acceptorId = 502; fb.initiatorId = 402; fb.profile = "/system/filetransfer";
        fb.channels.add(new ChannelReq(21, 100, SapProtocol.QOS_RELIABILITY_ENABLE, 0, 0, 2));
        frame(false, data(SapProtocol.DEFAULT_SESSION, fb.toBytes()));
        frame(false, data(SapProtocol.DEFAULT_SESSION, SapMessages.termRequest(502, 402, "/system/filetransfer")));
        frame(true, data(SapProtocol.DEFAULT_SESSION, SapMessages.termResponse(502, 402, "/system/filetransfer", 0)));
        frame(false, data(20, SapMessages.wrapData(true, 1, SapMessages.withFlags(0, utf8("{\"msgId\":\"still-open\"}")))));
        // What Watch Bridge does with watch messages: a call command it handles, a
        // service it doesn't know, and a never-send message coming from the phone.
        ConnRequest call = new ConnRequest(); call.acceptorId = 600; call.initiatorId = 700; call.profile = "/system/callhandler";
        call.channels.add(new ChannelReq(30, 104, SapProtocol.QOS_UNRESTRICTED_INORDER, 0, 0, 2));
        frame(false, data(SapProtocol.DEFAULT_SESSION, call.toBytes()));
        frame(false, data(30, SapMessages.withFlags(0, utf8("{\"identifier\":\"identifier_call_control_command\",\"call_control_command\":\"answer_call\"}"))));
        ConnRequest odd = new ConnRequest(); odd.acceptorId = 601; odd.initiatorId = 701; odd.profile = "/system/unknownservice";
        odd.channels.add(new ChannelReq(31, 105, SapProtocol.QOS_UNRESTRICTED_INORDER, 0, 0, 2));
        frame(false, data(SapProtocol.DEFAULT_SESSION, odd.toBytes()));
        frame(false, data(31, SapMessages.withFlags(0, utf8("{\"msgId\":\"mystery\"}"))));
        ConnRequest hm = new ConnRequest(); hm.acceptorId = 602; hm.initiatorId = 702; hm.profile = "/system/hostmanager";
        hm.channels.add(new ChannelReq(32, 103, SapProtocol.QOS_UNRESTRICTED_INORDER, 0, 0, 2));
        frame(false, data(SapProtocol.DEFAULT_SESSION, hm.toBytes()));
        frame(true, data(32, SapMessages.withFlags(0, cat(new byte[]{ 0, 0 }, utf8("{\"msgId\":\"mgr_factory_reset_device_req\"}")))));
        frame(false, data(9, new byte[]{ 0, 1, 2 }));                                               // unknown session
        rec.add(3, "# a comment");
        rec.add("garbage line");

        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        List<String> warnings = new ArrayList<>();
        List<FrameDecoder.Frame> fs = FrameDecoder.parse(rec, warnings);
        FrameDecoder d = new FrameDecoder(new PrintStream(buf, true, "UTF-8"));
        int rc = d.decode(fs);
        String out = buf.toString("UTF-8");
        System.out.println(out);

        check("exit code 0", rc == 0);
        check("bad line reported, comment ignored", warnings.size() == 1 && warnings.get(0).startsWith("line " + rec.size()));
        check("peer handshake replayed", out.contains("watch \"Galaxy Watch3 (ABCD)\" SM-R840, SAP version 1544 -> negotiated 1025"));
        check("auth frames named", out.contains("INIT (commitment) 67 B") && out.contains("CONFIRM (client response) 67 B") && out.contains("protocol v2"));
        check("capability listing", out.contains("watch lists 1 services") && out.contains("consumer /system/weather"));
        check("service connection", out.contains("watch opens /system/weather: channel 103 (session 7, reliable)") && out.contains("phone accepts /system/weather"));
        check("JSON message shown", out.contains("W->P /system/weather ch 103 " + req.length + " B  {\"msgId\":\"weather_req\",\"unit\":\"C\"}"));
        check("retransmission counted once", out.split("weather_req", -1).length == 2 && out.contains("duplicates/held 1"));
        check("encrypted message marked", out.contains("[encrypted, 101 B: not decodable offline]"));
        check("compressed message inflated", out.contains("P->W /system/weather ch 103 " + bigJson.length + " B  {\"msgId\":\"weather_res\""));
        check("long payload shortened", out.contains("(" + bigJson.length + " B, -x for all)"));
        check("QoS named", out.contains("session 5, restricted)"));
        check("fragments reassembled", out.contains("{\"msgId\":\"fragmented\"}"));
        check("unknown session reported", out.contains("data on unknown session 9"));
        check("closing one connection keeps the other on the same profile",
              out.contains("closes /system/filetransfer [402 <-> 502, 1 session]") && out.contains("{\"msgId\":\"still-open\"}"));
        check("acks counted", out.contains("acks 1, NAKs 0"));
        check("router: handled watch command shown", out.contains("-> Watch Bridge: answerCall(false)"));
        check("router: unknown service reported as unhandled", out.contains("-> Watch Bridge: unhandled(\"/system/unknownservice\", \"no handler for this service\""));
        check("never-send message from the phone flagged", out.contains("!! mgr_factory_reset_device_req is on Watch Bridge's never-send list") && out.contains("the PHONE sent it"));
        check("summary counts unhandled and never-send", out.contains("doesn't handle: 2, never-send host-manager messages: 1"));
        check("summary per service", out.matches("(?s).*/system/weather\\s+2\\s+2\\s+1.*"));

        // Privacy mode (reports shared from the app): structure stays, contents go.
        ByteArrayOutputStream rb = new ByteArrayOutputStream();
        FrameDecoder rd = new FrameDecoder(new PrintStream(rb, true, "UTF-8")); rd.redact = true;
        rd.decode(FrameDecoder.parse(rec, new ArrayList<>()));
        String ro = rb.toString("UTF-8");
        check("privacy: watch name withheld, model kept", !ro.contains("Galaxy Watch3 (ABCD)") && ro.contains("<name withheld> SM-R840"));
        check("privacy: msgId kept, values masked", ro.contains("\"msgId\":\"weather_req\"") && ro.contains("\"unit\":\"<text 1>\"") && !ro.contains("\"unit\":\"C\""));
        check("privacy: services, sessions and auth steps kept", ro.contains("watch opens /system/weather: channel 103") && ro.contains("INIT (commitment) 67 B")
            && ro.contains("consumer /system/weather"));
        check("privacy: handler names without arguments", ro.contains("-> Watch Bridge: answerCall(…)") && !ro.contains("answerCall(false)"));
        check("privacy: no hex dumps of unknown data", ro.contains("data on unknown session 9 (opened before the recording?): <3 B>") && !ro.contains(": 000102"));
        check("privacy: never-send flag still shown", ro.contains("!! mgr_factory_reset_device_req is on Watch Bridge's never-send list"));

        // A recording that isn't from a Tizen watch fails gracefully.
        ByteArrayOutputStream b2 = new ByteArrayOutputStream();
        int rc2 = new FrameDecoder(new PrintStream(b2, true, "UTF-8"))
                .decode(FrameDecoder.parse(Collections.singletonList("1 in  3 300102"), new ArrayList<>()));
        check("non-Tizen peer description rejected gracefully", rc2 == 1 && b2.toString("UTF-8").contains("could not be replayed"));

        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
