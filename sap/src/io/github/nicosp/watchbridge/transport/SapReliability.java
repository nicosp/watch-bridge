package io.github.nicosp.watchbridge.transport;

import java.util.*;

/**
 * Reliable-session (QoS 5 + tlMode retransmission) logic, mirroring Samsung's
 * SASmartAcknowledger/SASmartAckFsm (receive) and SASmartRetransmitter/
 * SASmartRetransmitFsm (send). Pure logic: the caller owns the wire and timers.
 *
 * Wire (SAProtocolFrameUtils.composeControlFrame / parseControlPayload):
 *   0 immediate ack / 1 BlockAck: [type][u16 seq]  - everything up to seq received
 *   2 NAK: [2][count][count x (u16 start, u16 end)] - these ranges are missing
 * Sequence numbers start at 1 and wrap 65535 -> 1.
 */
public final class SapReliability {
    public static final int WINDOW = 10;                    // both sides (isWindowFull: size >= 10)
    public static final long RX_ACK_DELAY_MS = 1500, RX_NAK_RETRY_MS = 1000, TX_ACK_TIMEOUT_MS = 10000;
    public static final int RX_MAX_NAK = 100, TX_MAX_RETRY = 10;
    public static final int WRAP = 65535;
    private SapReliability() {}

    static int next(int s) { return s >= WRAP ? 1 : s + 1; }
    static int prev(int s) { return s <= 1 ? WRAP : s - 1; }
    /** Forward distance from a to b in sequence space (0 = same). */
    static int dist(int a, int b) { return ((b - a) % WRAP + WRAP) % WRAP; }

    public static byte[] blockAck(int seq) { return new byte[]{ 1, (byte) (seq >> 8), (byte) seq }; }
    public static byte[] nak(List<int[]> ranges) {
        byte[] b = new byte[2 + 4 * ranges.size()];
        b[0] = 2; b[1] = (byte) ranges.size();
        for (int i = 0; i < ranges.size(); i++) {
            int s = ranges.get(i)[0], e = ranges.get(i)[1], o = 2 + 4 * i;
            b[o] = (byte) (s >> 8); b[o + 1] = (byte) s; b[o + 2] = (byte) (e >> 8); b[o + 3] = (byte) e;
        }
        return b;
    }
    /** Parsed control frame: type (0/1 ack, 2 nak), ackSeq, nak ranges. null if malformed. */
    public static final class Control { public int type, ackSeq = -1; public List<int[]> ranges = new ArrayList<>(); }
    public static Control parseControl(byte[] b) {
        if (b == null || b.length < 1) return null;
        Control c = new Control(); c.type = b[0] & 0xFF;
        if (c.type == 0 || c.type == 1) {
            if (b.length < 3) return null;
            c.ackSeq = ((b[1] & 0xFF) << 8) | (b[2] & 0xFF); return c;
        }
        if (c.type == 2) {
            if (b.length < 2) return null;
            int n = b[1] & 0xFF; if (b.length != 2 + 4 * n || n == 0) return null;
            for (int i = 0; i < n; i++) {
                int o = 2 + 4 * i;
                c.ranges.add(new int[]{ ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF), ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF) });
            }
            return c;
        }
        return null;
    }

    // =================================================================== receive
    /** What to do after a received frame or a timer. */
    public static final class RxResult {
        public final List<byte[]> deliver = new ArrayList<>();   // in order
        public byte[] control;                                   // ack / nak to send now, or null
        public boolean armAckTimer, armNakTimer, cancelTimers, gaveUp;
    }

    public static final class Receiver {
        private int last = 0;                                    // last in-order seq (0 = none yet)
        private int pending = 0;                                 // delivered since our last ack
        private final TreeMap<Integer, byte[]> held = new TreeMap<>(); // out-of-order, keyed by distance
        private int nakAttempts = 0;

        public int lastValid() { return last; }
        public int held() { return held.size(); }

        public RxResult onData(int seq, byte[] msg) {
            RxResult r = new RxResult();
            if (last == 0) last = prev(seq);                    // first frame sets the baseline (Samsung starts at 1)
            int expect = next(last);
            int d = dist(expect, seq);
            if (d == 0) {                                        // expected
                accept(seq, msg, r);
                fillHoles(r);
                if (!held.isEmpty()) { r.control = nak(missing()); r.armNakTimer = true; }
                else if (pending >= WINDOW) { r.control = blockAck(last); pending = 0; r.cancelTimers = true; }
                else r.armAckTimer = true;
                return r;
            }
            if (d > WRAP / 2) {                                  // behind = duplicate (a retransmission)
                r.control = blockAck(last); pending = 0;
                return r;
            }
            if (d < WINDOW) held.put(d, msg);                    // ahead within the window: hold it
            r.control = nak(missing());
            r.armNakTimer = true;
            return r;
        }
        public RxResult onAckTimer() {
            RxResult r = new RxResult();
            if (pending > 0 && last != 0) { r.control = blockAck(last); pending = 0; }
            return r;
        }
        public RxResult onNakTimer() {
            RxResult r = new RxResult();
            if (held.isEmpty()) return onAckTimer();
            if (++nakAttempts > RX_MAX_NAK) { held.clear(); nakAttempts = 0; r.gaveUp = true; return r; }
            r.control = nak(missing()); r.armNakTimer = true;
            return r;
        }

        private void accept(int seq, byte[] msg, RxResult r) {
            last = seq; pending++; r.deliver.add(msg);
        }
        /** Held entries are keyed by distance from the expected seq at the time; rebase as we advance. */
        private void fillHoles(RxResult r) {
            if (held.isEmpty()) return;
            TreeMap<Integer, byte[]> rebased = new TreeMap<>();
            for (Map.Entry<Integer, byte[]> e : held.entrySet()) if (e.getKey() > 0) rebased.put(e.getKey() - 1, e.getValue());
            held.clear(); held.putAll(rebased);
            while (held.containsKey(0)) {
                byte[] m = held.remove(0);
                accept(next(last), m, r);
                TreeMap<Integer, byte[]> shift = new TreeMap<>();
                for (Map.Entry<Integer, byte[]> e : held.entrySet()) shift.put(e.getKey() - 1, e.getValue());
                held.clear(); held.putAll(shift);
            }
            if (held.isEmpty()) nakAttempts = 0;
        }
        /** Missing ranges between last and the held frames (SASmartAcknowledger.doSendNak). */
        private List<int[]> missing() {
            List<int[]> out = new ArrayList<>();
            int start = next(last), cursor = 0;
            for (int k : held.keySet()) {
                if (k > cursor) out.add(new int[]{ add(start, cursor), add(start, k - 1) });
                cursor = k + 1;
            }
            if (out.isEmpty()) out.add(new int[]{ start, start });
            return out;
        }
        private static int add(int s, int n) { int v = s; for (int i = 0; i < n; i++) v = next(v); return v; }
    }

    // ====================================================================== send
    public static final class Sender {
        private final LinkedHashMap<Integer, byte[]> window = new LinkedHashMap<>();   // seq -> data body, in send order
        private final Map<Integer, Integer> retries = new HashMap<>();
        private int nextSeq = 1;

        public synchronized boolean full() { return window.size() >= WINDOW; }
        public synchronized boolean empty() { return window.isEmpty(); }
        public synchronized int inFlight() { return window.size(); }
        /** Allocate the next seq and remember the body built for it (for retransmission). */
        public synchronized int allocate() { int s = nextSeq; nextSeq = next(nextSeq); return s; }
        public synchronized void sent(int seq, byte[] body) { window.put(seq, body); }

        /** BlockAck: drop everything up to and including seq. Ignored if seq isn't in flight
         *  (duplicate/stale ack, as isBlockAckDuplicate). @return true if window advanced. */
        public synchronized boolean onAck(int seq) {
            if (!window.containsKey(seq)) return false;
            Iterator<Integer> it = window.keySet().iterator();
            while (it.hasNext()) { int k = it.next(); it.remove(); retries.remove(k); if (k == seq) break; }
            notifyAll();
            return true;
        }
        /** NAK: frames before the first missing seq are acknowledged; return the bodies to resend.
         *  @throws java.io.IOException when a frame exceeded TX_MAX_RETRY. */
        public synchronized List<byte[]> onNak(List<int[]> ranges) throws java.io.IOException {
            if (ranges.isEmpty()) return Collections.emptyList();
            int first = ranges.get(0)[0];
            if (window.containsKey(first)) onAck(prevInWindow(first));
            List<byte[]> out = new ArrayList<>();
            for (Map.Entry<Integer, byte[]> e : window.entrySet())
                for (int[] r : ranges) if (dist(r[0], e.getKey()) <= dist(r[0], r[1])) { bump(e.getKey()); out.add(e.getValue()); break; }
            return out;
        }
        /** Ack timeout: resend everything still in flight, in order. */
        public synchronized List<byte[]> onTimeout() throws java.io.IOException {
            List<byte[]> out = new ArrayList<>();
            for (Map.Entry<Integer, byte[]> e : window.entrySet()) { bump(e.getKey()); out.add(e.getValue()); }
            return out;
        }
        /** Block until there's room in the window (or timeout). */
        public synchronized void awaitRoom(long ms) throws java.io.IOException, InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (full()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new java.io.IOException("watch is not acknowledging (window of " + WINDOW + " full)");
                wait(left);
            }
        }
        public synchronized void fail() { window.clear(); retries.clear(); notifyAll(); }

        private int prevInWindow(int seq) {
            int p = -1;
            for (int k : window.keySet()) { if (k == seq) break; p = k; }
            return p;
        }
        private void bump(int seq) throws java.io.IOException {
            int n = retries.getOrDefault(seq, 0) + 1;
            if (n > TX_MAX_RETRY) throw new java.io.IOException("frame " + seq + " not acknowledged after " + TX_MAX_RETRY + " retries");
            retries.put(seq, n);
        }
    }
}
