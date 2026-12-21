package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SelfStartTests {
    private static final long SOON = SelfStart.GRACE_MS - 1, LATE = SelfStart.GRACE_MS;

    @Test public void aMissingStartCountsOnlyAfterTheGraceTime() {
        assertFalse(SelfStart.blocked(true, LATE, true, LATE));
        assertFalse("update just installed", SelfStart.blocked(false, SOON, true, 0));
        assertTrue("update's start never came", SelfStart.blocked(false, LATE, true, 0));
        assertFalse("restart just noticed", SelfStart.blocked(true, LATE, false, SOON));
        assertTrue("restart's start never came", SelfStart.blocked(true, LATE, false, LATE));
    }
}
