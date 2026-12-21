package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;

public class ReportTests {
    private static final long MB = 1L << 20;

    @Test public void takesOnlyTheNewestRecordings() {
        assertEquals(0, Report.recent(new long[0]));
        assertEquals(3, Report.recent(new long[]{ MB, MB, MB }));
        assertEquals("a long newest one is still included, alone", 1, Report.recent(new long[]{ 32 * MB, 1 }));
        assertEquals("stops at the size limit", 2, Report.recent(new long[]{ 4 * MB, 6 * MB, 1 }));
        long[] many = new long[1325]; Arrays.fill(many, 100);
        assertEquals("stops at the number limit", 30, Report.recent(many));
    }
}
