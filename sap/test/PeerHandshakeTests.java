import io.github.nicosp.watchbridge.transport.PeerHandshake;
import io.github.nicosp.watchbridge.transport.PeerHandshake.Rejected;
import io.github.nicosp.watchbridge.transport.PeerHandshake.Result;
import io.github.nicosp.watchbridge.transport.SapMessages.PeerDescription;
import io.github.nicosp.watchbridge.transport.SapMessages.TlvPd;
import io.github.nicosp.watchbridge.transport.SapProtocol;
import io.github.nicosp.watchbridge.transport.SapCompression;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Every peer-description flavour Samsung supports, against a scripted fake watch. */
public class PeerHandshakeTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static void eq(String n, long g, long e) { ok(n + " (got=" + g + " exp=" + e + ")", g == e); }

    static final String ID = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", PHONE_ID = "11111111-2222-3333-4444-555555555555";

    /** Fake watch: frames it will send (in order) + record of what the phone wrote. */
    static class FakeWatch implements PeerHandshake.Link {
        final Deque<byte[]> toPhone = new ArrayDeque<>(); final List<byte[]> fromPhone = new ArrayList<>();
        FakeWatch send(byte[] f) { toPhone.add(f); return this; }
        @Override public byte[] read(long ms) throws IOException {
            if (toPhone.isEmpty()) { if (ms > 0) return null; throw new IOException("fake watch: nothing more (blocking read)"); }
            return toPhone.poll();
        }
        @Override public void write(byte[] f) { fromPhone.add(f); }
        int sentType(int i) { return fromPhone.get(i)[0] & 0xFF; }
    }

    static PeerHandshake hs() {
        return new PeerHandshake("WatchBridge", "Google", "WatchBridge", PHONE_ID, "AA:BB:CC:DD:EE:FF", 8).setTimeouts(5, 5, 5);
    }
    static byte[] classic(int type, int version, int clMode) {
        PeerDescription p = new PeerDescription();
        p.type = type; p.protocolVersion = version; p.softwareVersion = 7; p.configCode = 0;
        p.apdu = 4096; p.ssdu = 512; p.sessions = 5; p.timeout = 30; p.tlMode = 2; p.tlWindow = 8; p.clMode = clMode;
        p.product = "SM-R840"; p.manufacturer = "Samsung"; p.name = "Galaxy Watch3"; p.profile = "SWatch";
        p.uniqueId = ID; p.devCategory = 0; p.compression = 1; p.serviceCount = 12;
        return p.toBytes();
    }
    static TlvPd tlv(int type, int version, int config, int cl, int tl, int auth) {
        TlvPd t = new TlvPd(); t.type = type; t.version = version; t.sw = 1; t.configCode = config; t.uniqueId = ID;
        t.clMode = cl; t.tlMode = tl; t.authMode = auth; t.apdu = 4096; t.ssdu = 1000; t.csdu = 200; t.sessions = 4; t.timeout = 20;
        t.tlWindow = 4; t.product = "SM-R500"; t.manufacturer = "Samsung"; t.name = "Watch"; t.profile = "SWatch";
        t.compression = 1; t.tlvs = Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 11);
        return t;
    }
    static byte[] probe(int type, int version) { TlvPd t = new TlvPd(); t.type = type; t.version = version; t.uniqueId = ID; return t.toBytes(); }
    static byte[] status(int type, int st) { TlvPd t = new TlvPd(); t.type = type; t.version = 1025; t.sw = 1; t.status = st; return t.toBytes(); }
    static Rejected expectReject(FakeWatch w, boolean weOpened) {
        try { hs().run(w, weOpened); return null; } catch (Rejected r) { return r; } catch (IOException e) { return null; }
    }

    public static void main(String[] a) throws Exception {
        System.out.println("TLV codec:");
        TlvPd o = tlv(20, 1025, 0, 1, 2, 3); TlvPd op = TlvPd.parse(o.toBytes());
        ok("offer round-trip", op.uniqueId.equals(ID) && op.clMode == 1 && op.tlMode == 2 && op.authMode == 3 && op.apdu == 4096
                && op.ssdu == 1000 && op.sessions == 4 && op.timeout == 20 && op.tlWindow == 4 && op.product.equals("SM-R500")
                && op.profile.equals("SWatch") && op.compression == 1);
        ok("modes byte = tl<<4|auth<<2|cl", (o.toBytes()[42] & 0xFF) == ((2 << 4) | (3 << 2) | 1));
        TlvPd ans3 = tlv(3, 1025, 0, 1, 2, 3); ok("type 3 has no id", TlvPd.parse(ans3.toBytes()).uniqueId == null && ans3.toBytes()[6] == ((2 << 4) | (3 << 2) | 1));
        TlvPd lite = tlv(20, 1025, 2, 1, 2, 3); TlvPd lp = TlvPd.parse(lite.toBytes());
        ok("SAP-Lite layout parsed (so it can be refused cleanly)", lp.lite() && lp.csdu == 200 && lp.apdu == 4096 && lp.product.equals("SM-R500") && lp.name.equals("Watch"));
        TlvPd pr = TlvPd.parse(probe(19, 1030)); ok("probe: version + id", pr.version == 1030 && ID.equals(pr.uniqueId));
        eq("result status", TlvPd.parse(status(22, 5)).status, 5);
        TlvPd empty = new TlvPd(); empty.type = 21; empty.version = 1025; empty.uniqueId = ID; TlvPd ep = TlvPd.parse(empty.toBytes());
        ok("absent TLVs -> Samsung defaults", ep.apdu == 2097152 && ep.ssdu == 65531 && ep.csdu == 65531);
        System.out.println("Classic (Gear S2/S3, Galaxy Watch, Watch3) — watch first:");
        FakeWatch w = new FakeWatch().send(classic(5, 1544, 1)).send(new byte[]{9});
        Result r = hs().run(w, false);
        ok("phone replied 6", w.fromPhone.size() == 1 && w.sentType(0) == 6);
        ok("9 consumed, nothing pending", r.pending == null);
        ok("negotiated v1025, secure, 2-byte, crc", r.version == 1025 && r.needsAuth() && r.lengthSize() == 2 && r.crc());
        w = new FakeWatch().send(classic(5, 1544, 1)).send(SapMessagesStub.authInit());
        r = hs().run(w, false);
        ok("no 9 but a security frame -> kept for auth", r.pending != null && (r.pending[0] & 0xFF) == 0x10);
        w = new FakeWatch().send(classic(5, 1544, 1));
        r = hs().run(w, false); ok("no 9 at all -> continues after timeout", r.pending == null && r.needsAuth());
        w = new FakeWatch().send(classic(5, 600, 0)).send(SapMessagesStub.authInit());
        r = hs().run(w, false);
        ok("old classic v600: no confirm wait (auth frame left for auth), no crc", r.version == 600 && r.pending == null && w.toPhone.size() == 1 && !r.crc() && r.needsAuth());
        eq("old classic v600 auth protocol v1", r.version < SapProtocol.AUTH_V2_MIN_VERSION ? 1 : 2, 1);
        Rejected rj = expectReject(new FakeWatch().send(classic(5, 1544, 1)).send(new byte[]{8, 1}), false);
        ok("watch error 8/1 -> transient reject", rj != null && !rj.permanent && rj.getMessage().contains("maximum"));
        rj = expectReject(new FakeWatch().send(classic(5, 1544, 1)).send(new byte[]{8, 0}), false);
        ok("watch error 8/0 -> permanent (category)", rj != null && rj.permanent);

        System.out.println("Classic — phone opened the link, watch silent:");
        PeerDescription w6 = PeerDescription.parse(classic(5, 1544, 1)); w6.type = 6; w6.status = 0;
        w = new FakeWatch() { boolean first = true;
            @Override public byte[] read(long ms) throws IOException { if (first) { first = false; return null; } return super.read(ms); } };
        w.send(w6.toBytes());
        r = hs().run(w, true);
        ok("phone sent 5 then 9", w.fromPhone.size() == 2 && w.sentType(0) == 5 && w.sentType(1) == 9);
        PeerDescription ours = PeerDescription.parse(w.fromPhone.get(0));
        ok("our 5: v1025 cfg2 compression 0 + id", ours.protocolVersion == 1025 && ours.configCode == 2 && ours.compression == 1 && PHONE_ID.equals(ours.uniqueId));
        ok("result negotiated", r.version == 1025 && r.needsAuth() && r.ssdu == 512);
        PeerDescription w6r = PeerDescription.parse(classic(5, 1544, 1)); w6r.type = 6; w6r.status = 1;
        FakeWatch wr = new FakeWatch() { boolean first = true;
            @Override public byte[] read(long ms) throws IOException { if (first) { first = false; return null; } return super.read(ms); } };
        wr.send(w6r.toBytes());
        rj = expectReject(wr, true); ok("watch status 1 -> permanent reject", rj != null && rj.permanent);
        FakeWatch late = new FakeWatch().send(classic(5, 1544, 1)).send(new byte[]{9});
        r = hs().run(late, true); ok("phone opened but watch spoke first -> acts as acceptor", late.sentType(0) == 6 && r.version == 1025);

        System.out.println("TLV 2.x (kept; device unconfirmed):");
        w = new FakeWatch().send(probe(1, 1025)).send(tlv(3, 1025, 0, 1, 2, 3).toBytes());
        r = hs().run(w, false);
        ok("probe -> our offer 2 (with id, all TLVs) -> answer -> 4(0)", w.sentType(0) == 2 && w.sentType(1) == 4 && TlvPd.parse(w.fromPhone.get(1)).status == 0);
        TlvPd ourOffer = TlvPd.parse(w.fromPhone.get(0));
        ok("offer content", PHONE_ID.equals(ourOffer.uniqueId) && ourOffer.authMode == 3 && ourOffer.compression == 1 && ourOffer.profile.equals("SWatch"));
        ok("negotiated mins", r.apdu == 4096 && r.ssdu == 1000 && r.needsAuth() && r.lengthSize() == 2);
        w = new FakeWatch().send(probe(1, 1025)).send(status(4, 0));
        r = hs().run(w, false); ok("probe -> offer -> watch accepts with 4(0)", r.version == 1025 && w.fromPhone.size() == 1);
        rj = expectReject(new FakeWatch().send(probe(1, 1025)).send(status(4, 3)), false); ok("watch 4(3) -> reject", rj != null);
        w = new FakeWatch().send(probe(1, 1025)).send(tlv(3, 1025, 0, 1, 1, 3).toBytes());
        rj = expectReject(w, false);
        ok("answer with incompatible tlMode -> 4(3) + permanent reject", rj != null && rj.permanent && TlvPd.parse(w.fromPhone.get(1)).status == 3);
        w = new FakeWatch().send(tlv(2, 1025, 0, 1, 2, 3).toBytes());
        r = hs().run(w, false); ok("offer 2 -> 4(0)", w.sentType(0) == 4 && TlvPd.parse(w.fromPhone.get(0)).status == 0 && r.needsAuth());
        w = new FakeWatch().send(tlv(2, 1025, 0, 1, 2, 0).toBytes());
        r = hs().run(w, false); ok("offer with authMode 0 (v1025) -> NO auth (Samsung skip)", !r.needsAuth());
        w = new FakeWatch().send(tlv(2, 1025, 2, 1, 2, 3).toBytes());
        rj = expectReject(w, false);
        ok("SAP-Lite offer over 2.x -> 4(3), permanent (as Samsung)", rj != null && rj.permanent && TlvPd.parse(w.fromPhone.get(0)).status == 3);

        System.out.println("TLV 3.3 (late Tizen watches):");
        w = new FakeWatch().send(probe(19, 1025)).send(tlv(20, 1025, 0, 1, 2, 3).toBytes());
        r = hs().run(w, false);
        ok("probe 19 -> 22(3 no cache) -> offer 20 -> answer 21", w.sentType(0) == 22 && TlvPd.parse(w.fromPhone.get(0)).status == 3 && w.sentType(1) == 21);
        TlvPd ans = TlvPd.parse(w.fromPhone.get(1));
        ok("answer has our id; compression negotiated on", PHONE_ID.equals(ans.uniqueId) && r.compression == 1);
        ok("3.3 result (+ watch product)", r.product.equals("SM-R500") && r.flavour.equals("3.3") && r.version == 1025 && r.needsAuth() && r.lengthSize() == 2);
        w = new FakeWatch().send(tlv(20, 1025, 2, 1, 2, 3).toBytes());
        rj = expectReject(w, false);
        ok("SAP-Lite offer (fitness band) -> permanent 'not a Tizen watch', nothing sent", rj != null && rj.permanent
                && rj.getMessage().contains("not a Tizen watch") && w.fromPhone.isEmpty());
        w = new FakeWatch().send(tlv(20, 900, 0, 0, 2, 3).toBytes());
        r = hs().run(w, false); ok("3.3 v900: version lowered, cl 0, no crc", r.version == 900 && r.clMode == 0 && !r.crc());
        rj = expectReject(new FakeWatch().send(probe(19, 400)), false); ok("probe v400 -> 22(1) + permanent", rj != null && rj.permanent);

        System.out.println("Out of scope (not Tizen watches):");
        rj = expectReject(new FakeWatch().send("0x1A0S-Band\u0000Samsung\u0000x\u00000000".getBytes(StandardCharsets.UTF_8)), false);
        ok("legacy '0' (S-Band) -> permanent 'not a Tizen watch'", rj != null && rj.permanent && rj.getMessage().contains("S-Band"));

        System.out.println("Compression negotiation:");
        r = hs().run(new FakeWatch().send(classic(5, 1544, 1)).send(new byte[]{9}), false);
        eq("classic, watch offers 1 -> on", r.compression, 1);
        PeerDescription c0 = PeerDescription.parse(classic(5, 1544, 1)); c0.compression = 0;
        r = hs().run(new FakeWatch().send(c0.toBytes()).send(new byte[]{9}), false); eq("classic, watch offers 0 -> off", r.compression, 0);
        r = hs().run(new FakeWatch().send(classic(5, 700, 1)), false); eq("classic v700 (no field) -> off", r.compression, 0);
        TlvPd t0 = tlv(20, 1025, 0, 1, 2, 3); t0.compression = 0;
        r = hs().run(new FakeWatch().send(t0.toBytes()), false); eq("3.3, watch offers 0 -> off", r.compression, 0);

        System.out.println("Compression codec (Samsung SACodec):");
        byte[] big = new byte[2000]; for (int i = 0; i < big.length; i++) big[i] = (byte) ("notification text ".charAt(i % 18));
        ok("send rule: >512 incl. flags byte, only if negotiated", SapCompression.shouldCompress(true, 512) && !SapCompression.shouldCompress(true, 511) && !SapCompression.shouldCompress(false, 5000));
        byte[] z = SapCompression.deflate(big);
        ok("zlib stream (0x78 header), smaller", z != null && (z[0] & 0xFF) == 0x78 && z.length < big.length);
        ok("round-trip", Arrays.equals(SapCompression.inflate(z), big));
        java.util.zip.Deflater d = new java.util.zip.Deflater(); d.setInput(big); d.finish(); byte[] jz = new byte[4000]; int jn = d.deflate(jz); d.end();
        ok("inflates a plain java.util.zip stream (what the watch side uses)", Arrays.equals(SapCompression.inflate(Arrays.copyOf(jz, jn)), big));
        byte[] rnd = new byte[1000]; new Random(1).nextBytes(rnd);
        ok("incompressible -> null (send uncompressed)", SapCompression.deflate(rnd) == null);
        byte[] bad = z.clone(); bad[bad.length / 2] ^= 0x5A;
        ok("corrupt -> null (message dropped)", SapCompression.inflate(bad) == null);
        ok("truncated -> null", SapCompression.inflate(Arrays.copyOf(z, z.length - 4)) == null);
        byte[] bomb = SapCompression.deflate(new byte[60000]); byte[] huge = new byte[200000];
        java.util.zip.Deflater d2 = new java.util.zip.Deflater(); d2.setInput(huge); d2.finish(); byte[] hz = new byte[4000]; int hn = d2.deflate(hz); d2.end();
        ok("60000 B inflates (under the 65531 cap)", bomb != null && SapCompression.inflate(bomb).length == 60000);
        ok("bomb 200000 B -> null (capped at 65531)", SapCompression.inflate(Arrays.copyOf(hz, hn)) == null);

        System.out.println("Graceful failures:");
        rj = expectReject(new FakeWatch().send(new byte[]{77, 1, 2}), false); ok("unknown first byte -> permanent", rj != null && rj.permanent && rj.getMessage().contains("77"));
        rj = expectReject(new FakeWatch().send(new byte[]{5, 4}), false); ok("truncated classic -> transient reject, no crash", rj != null && !rj.permanent);
        rj = expectReject(new FakeWatch().send(new byte[]{20, 4, 1}), false); ok("truncated offer -> reject, no crash", rj != null);
                FakeWatch nothing = new FakeWatch() { @Override public byte[] read(long ms) { return null; } };
        rj = expectReject(nothing, true); ok("phone opened, watch never answers -> transient reject", rj != null && !rj.permanent);

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    /** A v1 auth REQUEST-looking raw frame (type 0x10). */
    static final class SapMessagesStub { static byte[] authInit() { return new byte[]{0x10, 0, 2, 5, 3}; } }
}
