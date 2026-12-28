package io.github.nicosp.watchbridge.app;

/** The user tapped Try now: attempts close together for a minute, then "couldn't reach the watch".
 *  The automatic attempts go on as before after that. Times are SystemClock.elapsedRealtime(). */
final class TryNow {
    static final long FOR_MS = 60_000, EVERY_MS = 5_000;
    private static final long LONGEST_ATTEMPT_MS = 15_000;               // one started just before the end; a stuck one must not show "Trying" forever
    private enum State { IDLE, TRYING, MISSED }
    private State state = State.IDLE;
    private long until;

    synchronized void tapped(long now) { state = State.TRYING; until = now + FOR_MS; }
    /** Connected, or trying makes no sense (not paired, an unsupported watch). */
    synchronized void clear() { state = State.IDLE; }
    /** An attempt failed: how long to wait before the next, or -1 when the user isn't waiting (any more). */
    synchronized long afterFailure(long now) {
        if (state != State.TRYING) return -1;
        if (now + EVERY_MS <= until) return EVERY_MS;
        state = State.MISSED;
        return -1;
    }
    synchronized boolean trying(long now) { return state == State.TRYING && now <= until + LONGEST_ATTEMPT_MS; }
    synchronized boolean missed(long now) { return state == State.MISSED || state == State.TRYING && !trying(now); }
}
