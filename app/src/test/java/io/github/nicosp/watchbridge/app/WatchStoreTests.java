package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Set;

/** What is remembered about watches between connections. */
public class WatchStoreTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    private static final String A = "AA:BB:CC:DD:EE:01", B = "AA:BB:CC:DD:EE:02";
    @Before public void context() { c = new FakeContext(dir.getRoot()); }

    @Test public void forgettingOneWatchKeepsTheOther() {
        assertFalse(WatchStore.hasRemembered(c));
        WatchStore.remember(c, A); WatchStore.remember(c, B); WatchStore.setLastUsed(c, A); WatchStore.setNewWatch(c, A);
        c.prefs("wsm_session_keys").map.put(A, "old key");
        assertEquals(Set.of(A, B), WatchStore.remembered(c));
        WatchStore.forget(c, A);
        assertEquals(Set.of(B), WatchStore.remembered(c));
        assertNull("not the one in use any more", WatchStore.lastUsed(c)); assertNull("nor being set up", WatchStore.newWatchAddress(c));
        assertTrue(c.prefs("wsm_session_keys").map.isEmpty());
        WatchStore.setLastUsed(c, B); WatchStore.setNewWatch(c, B); WatchStore.forget(c, A);
        assertEquals(B, WatchStore.lastUsed(c)); assertEquals(B, WatchStore.newWatchAddress(c)); assertTrue(WatchStore.hasRemembered(c));
    }

    @Test public void newWatchAddressIsUpperCase() {
        WatchStore.setNewWatch(c, A.toLowerCase(java.util.Locale.ROOT)); assertEquals(A, WatchStore.newWatchAddress(c));
        WatchStore.setNewWatch(c, null); assertNull(WatchStore.newWatchAddress(c));
    }
}
