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

    /** The numbers start again some day, or after a restart: one still on the watch is skipped. */
    @Test public void aNumberInUseIsNotGivenAgain() {
        int first = NotificationCodec.nextSeq(-1); assertEquals(first, cards.next(-1));
        cards.sent(first, A, List.of()); cards.sent(first + 1, B, List.of());
        assertEquals(first + 2, cards.next(-1));
        int last = first; while (NotificationCodec.nextSeq(last) != first) last = NotificationCodec.nextSeq(last);
        assertEquals("after the last one", first + 2, cards.next(last));
    }
}
