import io.github.nicosp.watchbridge.transport.SapCompression;
import io.github.nicosp.watchbridge.transport.SapFragments;
import io.github.nicosp.watchbridge.transport.SapProtocol;

import java.util.*;

/** Samsung SDK fragmentation: header bits, piece size, reassembly, error handling. */
public class SapFragmentsTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static void eq(String n, long g, long e) { ok(n + " (got=" + g + " exp=" + e + ")", g == e); }
    static byte[] data(int n) { byte[] d = new byte[n]; for (int i = 0; i < n; i++) d[i] = (byte) (i * 31 + 7); return d; }

    public static void main(String[] a) {
        System.out.println("Header bits (SAServiceConnection.generateHeader):");
        eq("single piece -> 00", SapFragments.bits(0, 1), 0);
        eq("first of 3 -> 01", SapFragments.bits(0, 3), 1); eq("middle -> 01", SapFragments.bits(1, 3), 1); eq("last -> 11", SapFragments.bits(2, 3), 3);
        eq("encrypted last = 0x07", SapFragments.bits(2, 3) | SapProtocol.MSGFLAG_ENCRYPTED, 0x07);

        System.out.println("Piece size (SDK configure: SSDU - padding):");
        eq("encrypted: SSDU - 100", SapFragments.pieceSize(512, true), 412);
        eq("plain: SSDU", SapFragments.pieceSize(512, false), 512);
        eq("phone default SSDU encrypted", SapFragments.pieceSize(SapProtocol.PHONE_SSDU, true), 65431);

        System.out.println("Split:");
        List<byte[]> p = SapFragments.split(data(1000), 412);
        ok("1000 B / 412 -> 412,412,176", p.size() == 3 && p.get(0).length == 412 && p.get(1).length == 412 && p.get(2).length == 176);
        ok("fits -> one piece (same array)", SapFragments.split(data(412), 412).size() == 1);
        ok("exact multiple -> no empty tail", SapFragments.split(data(824), 412).size() == 2);

        System.out.println("Reassembly (SAReassembler data mode):");
        SapFragments.Reassembler r = new SapFragments.Reassembler(100000);
        byte[] whole = data(1000); List<byte[]> ps = SapFragments.split(whole, 412);
        byte[] got = null;
        for (int i = 0; i < ps.size(); i++) { got = r.accept(SapFragments.bits(i, ps.size()) | 0x04, ps.get(i)); if (i < ps.size() - 1) ok("piece " + i + " in progress", got == null && r.inProgress()); }
        ok("reassembled == original (encrypted bit ignored)", Arrays.equals(got, whole) && !r.inProgress());
        ok("whole message passes straight through", Arrays.equals(r.accept(0x00, data(5)), data(5)));
        ok("header 0x10 (compressed, whole) -> whole", Arrays.equals(r.accept(0x10, data(3)), data(3)));
        r.accept(0x01, data(10));
        byte[] w2 = r.accept(0x00, data(4));
        ok("whole during reassembly -> partial dropped, whole delivered", Arrays.equals(w2, data(4)) && r.lastError != null && !r.inProgress());
        ok("last without first -> dropped", r.accept(0x03, data(4)) == null && r.lastError != null);
        SapFragments.Reassembler small = new SapFragments.Reassembler(500);
        small.accept(0x01, data(300));
        ok("exceeding APDU -> dropped, state reset", small.accept(0x03, data(300)) == null && small.lastError.contains("APDU") && !small.inProgress());
        ok("header 0x02 (bits 10) treated as whole, as Samsung", Arrays.equals(new SapFragments.Reassembler(10).accept(0x02, data(2)), data(2)));

        System.out.println("End-to-end pipeline (split -> compress -> [encrypt] -> decrypt -> inflate -> reassemble):");
        byte[] text = new byte[5000]; for (int i = 0; i < text.length; i++) text[i] = (byte) "notification body text ".charAt(i % 23);
        List<byte[]> pieces = SapFragments.split(text, SapFragments.pieceSize(1024, true));
        SapFragments.Reassembler rx = new SapFragments.Reassembler(SapProtocol.PHONE_APDU);
        byte[] out = null; int wire = 0, compressed = 0;
        for (int i = 0; i < pieces.size(); i++) {
            int h = SapFragments.bits(i, pieces.size()); byte[] d = pieces.get(i);
            if (SapCompression.shouldCompress(true, d.length)) { byte[] z = SapCompression.deflate(d); if (z != null) { d = z; h |= SapProtocol.MSGFLAG_COMPRESSED; compressed++; } }
            wire += d.length + 1;
            byte[] in = (h & SapProtocol.MSGFLAG_COMPRESSED) != 0 ? SapCompression.inflate(d) : d;
            out = rx.accept(h, in);
        }
        ok("5000 B -> " + pieces.size() + " pieces, " + compressed + " compressed, " + wire + " B on wire, intact",
                pieces.size() == 6 && compressed == 5 && Arrays.equals(out, text));

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
