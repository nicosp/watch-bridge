package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Set;

/** When a call's sound goes back to the watch by itself: never when it could surprise the user. */
public class CallAudioKeeperTests {
    private static final String W = "AA:BB:CC:DD:EE:01", CAR = "AA:BB:CC:DD:EE:02", EAR = "EARPIECE", SPEAKER = "SPEAKER";
    private final CallAudioKeeper k = new CallAudioKeeper();
    private boolean at(double s, String route, String... devices) { return k.changed(W, route, Set.of(devices), (long) (s * 1000)); }

    /** As Android told it on 2026-12-22: answered on the watch, the link gone 9 s later, back after 7 s. */
    @Test public void theWatchDropsAndComesBack() {
        assertFalse(at(0, EAR, W)); assertFalse(at(5.5, W, W)); assertFalse(at(6.5, W, W));
        assertFalse("gone", at(14.7, EAR)); assertTrue("back", at(21.7, EAR, W));
        assertFalse("asked once", at(21.8, EAR, W)); assertFalse(at(22, W, W));
    }
    @Test public void againTheNextTime() { theWatchDropsAndComesBack(); assertFalse(at(40, EAR)); assertTrue(at(45, EAR, W)); }

    @Test public void theMoveIsToldBeforeTheLinksEnd() {
        at(0, W, W); assertFalse(at(10, EAR, W)); assertFalse(at(10.3, EAR)); assertTrue(at(16, EAR, W));
    }
    @Test public void androidMovesItTwiceAtFirst() { at(0, W, W); at(10, EAR); assertFalse(at(10.5, SPEAKER)); assertTrue(at(16, SPEAKER, W)); }

    @Test public void movedByTheUser() {
        at(0, W, W); assertFalse(at(10, EAR, W)); assertFalse(at(60, EAR, W));
        assertFalse("the link drops later", at(70, EAR)); assertFalse("the user wanted the phone", at(75, EAR, W));
    }
    @Test public void theUserChoosesTheSpeakerMeanwhile() { at(0, W, W); at(10, EAR); assertFalse(at(14, SPEAKER)); assertFalse(at(17, SPEAKER, W)); }
    @Test public void theUserGetsIntoTheCarMeanwhile() { at(0, W, W); at(10, EAR); assertFalse(at(15, CAR, CAR)); assertFalse(at(17, CAR, CAR, W)); }

    @Test public void tooLate() { at(0, W, W); at(10, EAR); assertFalse("on the phone for a while now", at(41, EAR, W)); assertFalse(at(42, EAR, W)); }
    @Test public void justInTime() { at(0, W, W); at(10, EAR); assertTrue(at(39, EAR, W)); }

    @Test public void neverOnTheWatch() { assertFalse(at(0, EAR, W)); assertFalse(at(10, EAR)); assertFalse(at(15, EAR, W)); }
    @Test public void anotherDevicesDropIsNotOurs() { at(0, CAR, CAR, W); assertFalse(at(5, EAR, W)); assertFalse(at(8, EAR, CAR, W)); }
    @Test public void anotherDeviceComingBackIsNotTheWatch() { at(0, W, W, CAR); at(10, EAR); assertFalse(at(12, EAR, CAR)); assertTrue(at(15, EAR, CAR, W)); }

    @Test public void aNewCallStartsAfresh() { at(0, W, W); at(10, EAR); k.ended(); assertFalse(at(15, EAR, W)); }
}
