package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AwayDelayTests {
    private static final long MIN = 60_000L;

    @Test public void oftenAtFirstThenRarely() {
        assertEquals(3 * MIN, WatchService.awayDelay(0));
        assertEquals(3 * MIN, WatchService.awayDelay(30 * MIN - 1));
        assertEquals(15 * MIN, WatchService.awayDelay(30 * MIN));
    }
}
