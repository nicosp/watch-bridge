package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import org.junit.Test;

import java.util.List;
import java.util.Set;

/** Which card on the watch shows which phone notification: a button must never act on another one. */
public class SentCardsTests {
    private static final String A = "0|com.chat|1|null|10", B = "0|com.mail|7|x|11", A2 = "0|com.chat|2|null|10";
    private final SentCards<String> cards = new SentCards<>();

    @Test public void anUpdateReplacesTheCard() {
        int one = cards.next(-1); cards.sent(one, A, List.of("Reply", "Read"));
        int two = cards.next(one); assertTrue(two != one); cards.sent(two, A, List.of("Reply"));
        assertEquals(Integer.valueOf(two), cards.seq(A)); assertEquals(A, cards.key(two)); assertEquals(List.of("Reply"), cards.buttons(two));
        assertNull("the old card does nothing", cards.key(one)); assertNull(cards.buttons(one)); assertEquals(1, cards.keys().size());
    }

    @Test public void droppingOneKeepsTheOthers() {
        cards.sent(10, A, List.of("a")); cards.sent(11, B, List.of("b"));
        assertEquals(Integer.valueOf(10), cards.drop(A)); assertNull("already gone", cards.drop(A));
        assertFalse(cards.has(A)); assertNull(cards.key(10)); assertNull(cards.buttons(10));
        assertTrue(cards.has(B)); assertEquals(List.of("b"), cards.buttons(11));
        cards.clear(); assertTrue(cards.keys().isEmpty()); assertNull(cards.key(11)); assertNull(cards.buttons(11));
    }

    @Test public void clearingAnAppKeepsOtherApps() {
        cards.sent(1, A, List.of()); cards.sent(2, A2, List.of()); cards.sent(3, B, List.of());
        assertEquals(Set.of(A, A2), Set.copyOf(cards.keysOf("com.chat")));
        assertTrue("a whole package name only", cards.keysOf("com.cha").isEmpty()); assertTrue(cards.keysOf("chat").isEmpty());
        for (String k : cards.keys()) cards.drop(k);                     // while going through them
        assertTrue(cards.keys().isEmpty());
    }

    private static final String W = "AA:BB:CC:DD:EE:01";
    private static SentCards<String> restarted(String saved, String watch, long last) { SentCards<String> c = new SentCards<>(); assertEquals(last, c.restore(saved, watch)); return c; }

    @Test public void afterARestart() {
        int n = cards.next(-1); cards.sent(n, A, List.of("Reply")); cards.sent(n + 1, B, List.of());
        SentCards<String> c = restarted(cards.save(W, 777), W, 777);
        assertEquals(A, c.key(n)); assertEquals(Integer.valueOf(n + 1), c.seq(B)); assertNull("buttons aren't saved", c.buttons(n)); assertFalse("nothing to save yet", c.changed());
        assertEquals("numbers in use stay in use", n + 2, c.next(-1));
        c.sent(n + 2, A, List.of("Reply")); assertNull(c.key(n)); assertEquals(A, c.key(n + 2));
        assertEquals(Integer.valueOf(n + 1), c.drop(B)); assertEquals(1, c.keys().size());
    }
    @Test public void anotherWatchHasNoneOfThem() {
        cards.sent(10, A, List.of());
        assertTrue(restarted(cards.save(W, 777), "AA:BB:CC:DD:EE:02", 0).keys().isEmpty());
        cards.restore(null, W); assertTrue("nor does a new one", cards.keys().isEmpty()); assertNull(cards.key(10));
    }
    @Test public void damagedFile() {
        for (String s : new String[]{ "", "x", "{}", "{\"watch\":\"" + W + "\"}", "{\"watch\":\"" + W + "\",\"last\":5,\"cards\":{\"1\":\"k\",\"x\":\"y\"}}" })
            assertTrue(s, restarted(s, W, 0).keys().isEmpty());
    }
    /** The watch says which card it got last. */
    @Test public void cardsThatNeverArrived() {
        cards.sent(10, A, List.of()); cards.sent(11, B, List.of()); cards.sent(12, A2, List.of());
        cards.dropMissing(false, 0); assertEquals("a Watch3 always says 0", 3, cards.keys().size());
        cards.dropMissing(false, 11); assertEquals(Set.of(A, B), Set.copyOf(cards.keys()));
        cards.dropMissing(true, 0); assertTrue("a watch being set up has none", cards.keys().isEmpty());
    }
    @Test public void savedOnlyWhenChanged() {
        assertFalse(cards.changed()); cards.sent(10, A, List.of()); assertTrue(cards.changed()); assertFalse(cards.changed());
        cards.drop(B); assertFalse("wasn't there", cards.changed()); cards.drop(A); assertTrue(cards.changed()); cards.clear(); assertTrue(cards.changed());
    }

    /** The numbers start again some day, or after a restart: one still on the watch is skipped. */
    @Test public void aNumberInUseIsNotGivenAgain() {
        int first = NotificationCodec.nextSeq(-1); assertEquals(first, cards.next(-1));
        cards.sent(first, A, List.of()); cards.sent(first + 1, B, List.of());
        assertEquals(first + 2, cards.next(-1));
        int last = first; while (NotificationCodec.nextSeq(last) != first) last = NotificationCodec.nextSeq(last);
        assertEquals("after the last one", first + 2, cards.next(last));
    }
}
