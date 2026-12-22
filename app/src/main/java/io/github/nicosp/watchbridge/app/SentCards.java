package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The notifications on the watch: each card's number (seq), the phone notification it shows (key) and
 * its buttons. A notification has one card; an update gets a new number, which replaces the old one.
 * Saved without the buttons, so the cards still work after the app restarted.
 */
final class SentCards<A> {
    private final Map<Integer, String> keys = new HashMap<>();
    private final Map<String, Integer> seqs = new HashMap<>();
    private final Map<Integer, List<A>> buttons = new HashMap<>();
    private boolean changed;

    /** The number after last that no card has (the numbers start again some day). */
    int next(int last) { do last = NotificationCodec.nextSeq(last); while (keys.containsKey(last)); return last; }
    void sent(int seq, String key, List<A> itsButtons) { changed = true; drop(key); keys.put(seq, key); seqs.put(key, seq); buttons.put(seq, itsButtons); }

    /** The notification's card, or null. */
    Integer seq(String key) { return seqs.get(key); }
    boolean has(String key) { return seqs.containsKey(key); }
    String key(int seq) { return keys.get(seq); }
    /** The card's buttons; null when there is no such card, or it is from before a restart. */
    List<A> buttons(int seq) { return buttons.get(seq); }
    /** Copies, so cards can be dropped while going through them. */
    List<String> keys() { return new ArrayList<>(seqs.keySet()); }
    /** The keys of an app's notifications ("user|package|id|tag|uid"). */
    List<String> keysOf(String pkg) { List<String> l = keys(); l.removeIf(k -> !k.contains("|" + pkg + "|")); return l; }

    /** The card is gone; returns its number, or null when there was none. */
    Integer drop(String key) { Integer s = seqs.remove(key); if (s != null) { changed = true; keys.remove(s); buttons.remove(s); } return s; }
    void clear() { changed = true; keys.clear(); seqs.clear(); buttons.clear(); }
    /**
     * After restore: forgets the cards the watch can't have. newWatch: it is being set up, so it has none.
     * lastSeq: the last number it says it got; cards after that never arrived. A Watch3 always says 0: unknown.
     */
    void dropMissing(boolean newWatch, int lastSeq) {
        if (newWatch) clear();
        else if (lastSeq > 0) for (int s : new ArrayList<>(keys.keySet())) if (s > lastSeq) drop(keys.get(s));
    }

    /** Whether the cards changed since the last time this was asked. */
    boolean changed() { boolean c = changed; changed = false; return c; }
    /** The cards on this watch, to save; last: when the newest of their notifications was posted. */
    String save(String watch, long last) {
        JSONObject c = new JSONObject();
        try {
            for (Map.Entry<Integer, String> e : keys.entrySet()) c.put(Integer.toString(e.getKey()), e.getValue());
            return new JSONObject().put("watch", watch).put("last", last).put("cards", c).toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    /** Replaces the cards with the saved ones; returns last. None (and 0) when they are another watch's, or saved is null or damaged. */
    long restore(String saved, String watch) {
        clear(); changed = false;
        if (saved == null) return 0;
        try {
            JSONObject o = new JSONObject(saved);
            if (!watch.equals(o.getString("watch"))) return 0;
            long last = o.getLong("last"); JSONObject c = o.getJSONObject("cards");
            for (Iterator<String> i = c.keys(); i.hasNext(); ) { String s = i.next(), key = c.getString(s); int seq = Integer.parseInt(s); keys.put(seq, key); seqs.put(key, seq); }
            return last;
        } catch (Exception e) { clear(); changed = false; return 0; }
    }
}
