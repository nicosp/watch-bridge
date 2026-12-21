package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdatesTests {
    @Test public void readsTheVersionFromTheReleasePage() {
        assertEquals("0.1.3", Updates.versionOf("https://github.com/nicosp/watch-bridge/releases/tag/v0.1.3"));
        assertNull("no release yet", Updates.versionOf("https://github.com/nicosp/watch-bridge/releases"));
        assertNull("not a release version", Updates.versionOf("https://github.com/nicosp/watch-bridge/releases/tag/v1.0-rc1"));
        assertNull(Updates.versionOf(null));
    }

    @Test public void comparesNumbersNotText() {
        assertTrue(Updates.newer("0.1.10", "0.1.9"));
        assertTrue(Updates.newer("1.0.0", "0.9.9"));
        assertTrue(Updates.newer("0.2", "0.1.9"));
        assertFalse(Updates.newer("0.1.3", "0.1.3"));
        assertFalse(Updates.newer("0.1.3", "0.1.4"));
        assertFalse(Updates.newer("0.2", "0.2.0"));
    }

    @Test public void testBuilds() {
        assertTrue(Updates.newer("0.1.3", "0.1.2-dev5"));
        assertFalse(Updates.newer("0.1.3", "0.1.3-dev1"));
        assertTrue(Updates.newer("0.1.3", "dev"));
    }
}
