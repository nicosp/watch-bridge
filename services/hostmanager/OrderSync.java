package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Gets a new order of one of the watch's lists (apps, tiles, faces) to the watch (HOSTMANAGER.md §5.1).
 * The list on the phone has the new order at once; tick sends it once the user pauses. One order at a
 * time: one that comes while the watch still works on another is overwritten, so the next waits for the
 * watch's report, and one that got lost is sent again. The watch is asked for its order only when it
 * doesn't report by itself: a question right after an order can wipe the order out.
 * Used under HostManagerSession's lock.
 */
abstract class OrderSync {
    static final int TRIES = 3, ASKS = 3;
    static final long PAUSE_MS = 1_500, ASK_AGAIN_MS = 60_000;
    private final long askMs;
    private List<String> want, sent;                             // the order wanted; the one sent and not reported yet
    private int tries, asks; private boolean waits; private long at;

    /** askMs: how long after sending the watch is asked. */
    OrderSync(long askMs) { this.askMs = askMs; }

    /** The keys in the order the phone's list has now. */
    abstract List<String> now();
    /** Puts the phone's list in this order (exactly its keys). */
    abstract void show(List<String> order);
    /** The messages that send this order (exactly the list's keys); empty when it can't be sent. */
    abstract List<HostManagerSession.Out> send(List<String> order);
    /** The question for the watch's order. */
    abstract HostManagerSession.Out ask();

    /** A new order, which the caller checked. */
    void set(List<String> order) {
        if (want == null) { sent = null; tries = 0; }
        want = new ArrayList<>(order); if (sent == null) waits = false;
        show(want);                                              // so that the next move starts from this order
    }
    /** Forgets an order that wasn't sent yet. */
    void cancel() { if (sent == null) want = null; }
    boolean pending() { return want != null; }
    /** Sent, and waiting for the watch's report. */
    boolean sent() { return want != null && sent != null; }
    /** Whether another question could get in the way: tick asks by itself. */
    boolean quiet() { return want != null && !(sent != null && asks >= ASKS); }

    /** What to send now (time: any clock in ms). */
    List<HostManagerSession.Out> tick(long time) {
        if (want == null) return List.of();
        if (!waits) { waits = true; at = time; return List.of(); }
        if (sent == null) {
            if (time - at < PAUSE_MS) return List.of();
            want = withCurrent(want);
            List<HostManagerSession.Out> out = send(want);
            if (out.isEmpty()) { want = null; return out; }
            sent = new ArrayList<>(want); tries++; asks = 0; at = time;
            return out;
        }
        if (!askNow(time - at, asks)) return List.of();
        asks++;
        return List.of(ask());
    }
    private boolean askNow(long ms, int asked) { return askNow(ms, asked, askMs); }
    static boolean askNow(long ms, int asked, long askMs) { return asked < ASKS && ms >= askMs + ASK_AGAIN_MS * asked; }

    /** The watch reported an order, which the list has now: true ours was taken, false given up, null nothing to say yet (the list keeps ours). */
    Boolean reported() {
        if (want == null) return null;
        want = withCurrent(want);
        List<String> now = now(); boolean same = now.equals(want);
        if (sent == null) { if (same) { want = null; return true; } }
        else {
            sent = withCurrent(sent);
            boolean last = sent.equals(want);
            if (last && same) { want = sent = null; return true; }
            if (last && tries >= TRIES) { want = sent = null; return false; }
            if (now.equals(sent)) tries = 0;                     // taken; the user has moved more since
            sent = null; waits = false;                          // send what is wanted now
        }
        show(want);
        return null;
    }
    /** These keys without the ones no longer in the list, and with the new ones at the end. */
    private List<String> withCurrent(List<String> keys) {
        Set<String> now = new LinkedHashSet<>(now());
        List<String> out = new ArrayList<>(keys); out.retainAll(now); now.removeAll(out); out.addAll(now);
        return out;
    }
}
