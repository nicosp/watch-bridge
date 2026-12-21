package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public class WatchAssociationsTests {
    private static final String A = "02:00:00:00:00:01", B = "02:00:00:00:00:02";

    @Test public void keepsTheNewestOfEachWatch() {
        assertEquals(List.of(), WatchAssociations.older(Map.of()));
        assertEquals(List.of(), WatchAssociations.older(Map.of(2, A)));
        assertEquals(List.of(2, 3, 4), WatchAssociations.older(Map.of(2, A, 3, A, 4, A, 5, A)));
        assertEquals("another watch keeps its own", List.of(), WatchAssociations.older(Map.of(2, A, 3, B)));
        assertEquals(List.of(2, 3), WatchAssociations.older(Map.of(2, A, 3, B, 4, A, 5, B)));
    }
}
