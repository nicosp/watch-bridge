package io.github.nicosp.watchbridge.app;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Tells everyone listening what the watch did (WatchListener), from any thread; each hears it where
 * it asked to. Screens listen while they are on (Screen does it). Anything else that listens must
 * remove itself when done.
 */
final class WatchEvents {
    private WatchEvents() {}
    private static final class Entry {
        final WatchListener listener; final Executor on; volatile boolean removed;
        Entry(WatchListener l, Executor on) { listener = l; this.on = on; }
    }
    private static final CopyOnWriteArrayList<Entry> ENTRIES = new CopyOnWriteArrayList<>();

    /** From now on l hears every event, run by on. Adding it again only changes where. */
    static synchronized void add(WatchListener l, Executor on) { remove(l); ENTRIES.add(new Entry(l, on)); }
    /** l hears nothing more, not even what was on its way. The others aren't affected. */
    static synchronized void remove(WatchListener l) {
        for (Entry e : ENTRIES) if (e.listener == l) { e.removed = true; ENTRIES.remove(e); }
    }
    static void send(Consumer<WatchListener> event) {
        for (Entry e : ENTRIES) e.on.execute(() -> { if (!e.removed) event.accept(e.listener); });
    }
}
