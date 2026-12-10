import io.github.nicosp.watchbridge.transport.SapReliability;
import io.github.nicosp.watchbridge.transport.SapReliability.*;

import java.io.IOException;
import java.util.*;

public class SapReliabilityTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static byte[] m(int i) { return new byte[]{ (byte) i }; }
    static String hex(byte[] b) { if (b == null) return "null"; StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static String got(RxResult r) { StringBuilder s = new StringBuilder(); for (byte[] d : r.deliver) s.append(d[0]).append(','); return s.toString(); }

    public static void main(String[] a) throws Exception {
        System.out.println("Control frames (composeControlFrame / parseControlPayload):");
        ok("BlockAck = [01][seq]", hex(SapReliability.blockAck(0x1234)).equals("011234"));
        ok("NAK = [02][n][start end]...", hex(SapReliability.nak(Arrays.asList(new int[]{3, 4}, new int[]{7, 7}))).equals("020200030004" + "00070007"));
        Control c = SapReliability.parseControl(SapReliability.nak(Arrays.asList(new int[]{3, 4})));
        ok("parse NAK", c != null && c.type == 2 && c.ranges.get(0)[0] == 3 && c.ranges.get(0)[1] == 4);
        ok("parse BlockAck + immediate ack", SapReliability.parseControl(new byte[]{1, 0, 9}).ackSeq == 9 && SapReliability.parseControl(new byte[]{0, 0, 5}).ackSeq == 5);
        ok("malformed -> null", SapReliability.parseControl(new byte[]{2, 2, 0, 1}) == null && SapReliability.parseControl(new byte[]{1, 0}) == null && SapReliability.parseControl(new byte[]{7}) == null);

        System.out.println("Receiver (SASmartAckFsm):");
        Receiver rx = new Receiver();
        RxResult r = rx.onData(1, m(1));
        ok("in order: deliver, no immediate ack, arm 1.5 s ack timer", got(r).equals("1,") && r.control == null && r.armAckTimer);
        r = rx.onAckTimer(); ok("ack timer -> BlockAck(1)", hex(r.control).equals("010001"));
        ok("ack timer with nothing new -> nothing", rx.onAckTimer().control == null);
        for (int i = 2; i <= 10; i++) r = rx.onData(i, m(i));
        ok("9 more: still delayed", r.control == null);
        r = rx.onData(11, m(11)); ok("10th unacked frame -> immediate BlockAck(11)", hex(r.control).equals("01000b"));
        r = rx.onData(11, m(11)); ok("duplicate -> not delivered, BlockAck(last) now", r.deliver.isEmpty() && hex(r.control).equals("01000b"));
        r = rx.onData(5, m(5)); ok("old duplicate -> not delivered", r.deliver.isEmpty() && r.control != null);
        r = rx.onData(14, m(14));
        ok("gap (12,13 missing) -> hold, NAK [12..13], NAK timer", r.deliver.isEmpty() && hex(r.control).equals("0201000c000d") && r.armNakTimer && rx.held() == 1);
        r = rx.onData(16, m(16)); ok("second gap -> NAK [12..13],[15..15]", hex(r.control).equals("0202000c000d000f000f"));
        r = rx.onData(12, m(12)); ok("12 arrives -> deliver 12, still NAK 13,15", got(r).equals("12,") && hex(r.control).equals("0202000d000d000f000f"));
        r = rx.onData(13, m(13)); ok("13 -> deliver 13,14 (hole filled)", got(r).equals("13,14,") && rx.lastValid() == 14);
        r = rx.onData(15, m(15)); ok("15 -> deliver 15,16, no NAK", got(r).equals("15,16,") && rx.held() == 0 && !r.armNakTimer);
        r = rx.onNakTimer(); ok("NAK timer with no holes -> plain ack", hex(r.control).equals("010010"));
        Receiver lost = new Receiver(); lost.onData(1, m(1)); lost.onData(3, m(3));
        RxResult g = null; for (int i = 0; i <= SapReliability.RX_MAX_NAK; i++) g = lost.onNakTimer();
        ok("hole never filled -> give up after 100 NAKs", g.gaveUp && lost.held() == 0);
        Receiver w = new Receiver(); w.onData(65534, m(1)); w.onData(65535, m(2)); r = w.onData(1, m(3));
        ok("wraps 65535 -> 1", got(r).equals("3,") && w.lastValid() == 1);
        ok("baseline from first frame (watch starting at 7)", got(new Receiver().onData(7, m(7))).equals("7,"));

        System.out.println("Sender (SASmartRetransmitter):");
        Sender tx = new Sender();
        for (int i = 0; i < 10; i++) { int s = tx.allocate(); tx.sent(s, m(s)); }
        ok("seq starts at 1; window of 10 fills", tx.full() && tx.inFlight() == 10);
        boolean blocked = false; try { tx.awaitRoom(50); } catch (IOException e) { blocked = true; }
        ok("full window blocks the next send (then times out)", blocked);
        ok("BlockAck(4) frees 1..4", tx.onAck(4) && tx.inFlight() == 6 && !tx.full());
        ok("stale/duplicate BlockAck ignored", !tx.onAck(3) && tx.inFlight() == 6);
        List<byte[]> again = tx.onNak(Arrays.asList(new int[]{6, 7}));
        ok("NAK [6..7]: 5 acknowledged, resend 6 and 7", tx.inFlight() == 5 && again.size() == 2 && again.get(0)[0] == 6 && again.get(1)[0] == 7);
        again = tx.onTimeout(); ok("timeout -> resend all in flight, in order", again.size() == 5 && again.get(0)[0] == 6);
        boolean failed = false; try { for (int i = 0; i < 20; i++) tx.onTimeout(); } catch (IOException e) { failed = true; }
        ok("> 10 retries -> link failure", failed);
        Sender wrap = new Sender(); int last = 0; for (int i = 0; i < 65536; i++) last = wrap.allocate();
        ok("sender wraps 65535 -> 1", last == 1);
        Sender t2 = new Sender(); new Thread(() -> { try { Thread.sleep(60); } catch (InterruptedException e) {} t2.onAck(1); }).start();
        for (int i = 0; i < 10; i++) { int s = t2.allocate(); t2.sent(s, m(s)); }
        long t0 = System.currentTimeMillis(); t2.awaitRoom(2000);
        ok("blocked sender resumes when an ack arrives", System.currentTimeMillis() - t0 < 1500 && !t2.full());

        System.out.println();
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
