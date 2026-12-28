package io.github.nicosp.watchbridge.app;

import org.junit.Test;

import static org.junit.Assert.*;

/** How long Try now tries, and what the main screen says meanwhile. */
public class TryNowTests {
    @Test public void nothingAsked() {
        TryNow t = new TryNow();
        assertEquals(-1, t.afterFailure(1000));
        assertFalse(t.trying(1000)); assertFalse(t.missed(1000));
    }
    @Test public void aMinuteOfAttemptsThenMissed() {
        TryNow t = new TryNow(); long now = 1000; t.tapped(now);
        int attempts = 0;
        for (long wait = 0; wait >= 0; attempts++) { now += wait + 5000; wait = t.afterFailure(now); if (wait >= 0) assertTrue(t.trying(now)); }   // an attempt takes about 5 s
        assertEquals("one every 10 s, the last starting at the minute", 7, attempts);
        assertEquals(1000 + TryNow.FOR_MS + 5000, now);
        assertTrue(t.missed(now)); assertFalse(t.trying(now));
        assertEquals("the automatic attempts are not hurried", -1, t.afterFailure(now + 5000));
        assertTrue("still said after an automatic attempt", t.missed(now + 5000));
    }
    @Test public void tappedAgain() {
        TryNow t = new TryNow(); t.tapped(0); t.afterFailure(TryNow.FOR_MS);
        assertTrue(t.missed(TryNow.FOR_MS));
        t.tapped(70_000);
        assertTrue(t.trying(70_000)); assertFalse(t.missed(70_000));
        assertEquals(TryNow.EVERY_MS, t.afterFailure(75_000));
    }
    @Test public void aStuckAttemptDoesNotShowTryingForever() {
        TryNow t = new TryNow(); t.tapped(0);
        assertTrue(t.trying(65_000));
        assertFalse(t.trying(80_000)); assertTrue(t.missed(80_000));
    }
    @Test public void connected() {
        TryNow t = new TryNow(); t.tapped(0); t.clear();
        assertFalse(t.trying(1000)); assertFalse(t.missed(100_000));
        assertEquals(-1, t.afterFailure(1000));
    }
}
