package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The notifications on the watch: each card's number (seq), the phone notification it shows (key) and
 * its buttons. A notification has one card; an update gets a new number, which replaces the old one.
 */
final class SentCards<A> {
    private final Map<Integer, String> keys = new HashMap<>();
    private final Map<String, Integer> seqs = new HashMap<>();
    private final Map<Integer, List<A>> buttons = new HashMap<>();

    /** The number after last that no card has (the numbers start again some day). */
    int next(int last) { do last = NotificationCodec.nextSeq(last); while (keys.containsKey(last)); return last; }
    void sent(int seq, String key, List<A> itsButtons) { drop(key); keys.put(seq, key); seqs.put(key, seq); buttons.put(seq, itsButtons); }

    /** The notification's card, or null. */
    Integer seq(String key) { return seqs.get(key); }
    boolean has(String key) { return seqs.containsKey(key); }
    String key(int seq) { return keys.get(seq); }
    /** The card's buttons, or null when there is no such card. */
    List<A> buttons(int seq) { return buttons.get(seq); }
    /** Copies, so cards can be dropped while going through them. */
    List<String> keys() { return new ArrayList<>(seqs.keySet()); }
    /** The keys of an app's notifications ("user|package|id|tag|uid"). */
    List<String> keysOf(String pkg) { List<String> l = keys(); l.removeIf(k -> !k.contains("|" + pkg + "|")); return l; }

    /** The card is gone; returns its number, or null when there was none. */
    Integer drop(String key) { Integer s = seqs.remove(key); if (s != null) { keys.remove(s); buttons.remove(s); } return s; }
    void clear() { keys.clear(); seqs.clear(); buttons.clear(); }
}
