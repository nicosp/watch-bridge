package io.github.nicosp.watchbridge.app;

import java.util.Set;

/**
 * When to give a call's sound back to the watch: it was on the watch, the watch's hands-free link
 * dropped, and the watch is back within BACK_MS while nobody chose another place for the sound.
 * Android moves the sound to the phone when the link drops, and leaves it there: it never picks a
 * watch by itself, and refuses the watch's own request to take the sound.
 */
final class CallAudioKeeper {
    /** Later than this the user is probably talking on the phone, and the sound must not jump away. */
    static final long BACK_MS = 30_000;
    /** The link's end and the move to the phone are told separately, in either order, and the sound can move twice. */
    static final long SETTLE_MS = 2_000;

    private enum State { ELSEWHERE, ON_WATCH, LEFT, DROPPED }
    private State state = State.ELSEWHERE;
    private long since;                                                  // LEFT, DROPPED: when
    private String fallback;                                             // DROPPED: where Android put the sound

    /**
     * The call's sound or the devices it can go to changed. route: where it is now, a Bluetooth
     * device's address or another name. devices: the Bluetooth devices it could go to.
     * True: ask for the watch now.
     */
    boolean changed(String watch, String route, Set<String> devices, long now) {
        boolean here = devices.contains(watch);
        if (watch.equals(route) && here) { state = State.ON_WATCH; return false; }
        switch (state) {
            case ON_WATCH:
                state = here ? State.LEFT : State.DROPPED; since = now; fallback = route; return false;
            case LEFT:                                                   // moved by the user, or the link's end is told next
                if (now - since > SETTLE_MS) state = State.ELSEWHERE;
                else if (!here) { state = State.DROPPED; fallback = route; }
                return false;
            case DROPPED:
                if (now - since > BACK_MS) { state = State.ELSEWHERE; return false; }
                if (!route.equals(fallback) && !watch.equals(route)) {
                    if (now - since > SETTLE_MS) { state = State.ELSEWHERE; return false; }   // the user chose this one
                    fallback = route;
                }
                if (!here) return false;
                state = State.ELSEWHERE; return true;                    // once
            default: return false;
        }
    }
    /** No call any more. */
    void ended() { state = State.ELSEWHERE; }
}
