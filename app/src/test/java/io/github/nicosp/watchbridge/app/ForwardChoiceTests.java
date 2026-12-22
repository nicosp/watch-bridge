package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Per app: whether its notifications go to the watch, chosen on the phone or on the watch. */
public class ForwardChoiceTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    private static final String CHAT = "com.example.chat", MAIL = "com.example.mail";
    @Before public void context() { c = new FakeContext(dir.getRoot()); }
    /** The watch's list of blocked apps, as its messages are stored. */
    private void watchBlocks(String... pkgs) {
        Set<String> ids = new java.util.HashSet<>(); for (String p : pkgs) ids.add(Integer.toString(NotificationForwarder.appId(p)));
        c.prefs("noti").map.put("blocked", ids);
    }

    @Test public void everythingGoesUntilTurnedOff() {
        assertFalse(NotificationForwarder.isBlocked(c, CHAT));
        NotificationForwarder.setForwarded(c, CHAT, false);
        assertTrue(NotificationForwarder.isBlocked(c, CHAT)); assertFalse("only that app", NotificationForwarder.isBlocked(c, MAIL));
        NotificationForwarder.setForwarded(c, CHAT, true); assertFalse(NotificationForwarder.isBlocked(c, CHAT));
    }

    @Test public void thePhoneMayOverruleTheWatch() {
        watchBlocks(CHAT, MAIL);
        assertTrue(NotificationForwarder.isBlocked(c, CHAT)); assertTrue(NotificationForwarder.blockedOnWatch(c, CHAT));
        NotificationForwarder.setForwarded(c, CHAT, true);
        assertFalse("turned back on here", NotificationForwarder.isBlocked(c, CHAT)); assertTrue("the watch's list is its own", NotificationForwarder.blockedOnWatch(c, CHAT));
        assertTrue(NotificationForwarder.isBlocked(c, MAIL));
        watchBlocks(CHAT, MAIL); assertFalse("the watch repeats its list on every connection", NotificationForwarder.isBlocked(c, CHAT));
        NotificationForwarder.setForwarded(c, CHAT, false); assertTrue(NotificationForwarder.isBlocked(c, CHAT));
    }

    @Test public void damagedListBlocksNobody() {
        c.prefs("noti").map.put("blocked", Set.of("x", "")); assertFalse(NotificationForwarder.isBlocked(c, CHAT));
    }

    @Test public void appNumbersStayApart() {
        assertEquals(NotificationForwarder.appId(CHAT), NotificationForwarder.appId(CHAT)); assertNotEquals(NotificationForwarder.appId(CHAT), NotificationForwarder.appId(MAIL));
        assertEquals("AaAa".hashCode(), "BBBB".hashCode());              // two names Java gives the same hash
        assertNotEquals(NotificationForwarder.appId("AaAa"), NotificationForwarder.appId("BBBB"));
    }

    @Test public void appsSeenNewestFirst() {
        c.prefs("noti_apps").map.put(MAIL, 100L); c.prefs("noti_apps").map.put(CHAT, 300L); c.prefs("noti_apps").map.put("com.old", 1L); c.prefs("noti_apps").map.put("odd", "text");
        List<String> l = new ArrayList<>(NotificationForwarder.seenApps(c).keySet());
        assertEquals(List.of(CHAT, MAIL, "com.old"), l);
    }
}
