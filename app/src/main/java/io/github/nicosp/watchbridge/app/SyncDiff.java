package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.services.CalendarCodec;
import io.github.nicosp.watchbridge.services.ContactsCodec.LogRow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** What changed since the last sync, and what may be done with it (calls, contacts, calendar), as plain rules. */
final class SyncDiff {
    private SyncDiff() {}

    // ---- call log (SAContactB2LogsModelLoader.fetchData(false))
    static final class Calls {
        final List<LogRow> insert = new ArrayList<>(), update = new ArrayList<>(); final List<Long> delete = new ArrayList<>();
        /** The newest call the watch has now. */
        long lastTs;
        boolean isEmpty() { return insert.isEmpty() && update.isEmpty() && delete.isEmpty(); }
    }
    private static String name(LogRow r) { return r.name == null ? "" : r.name; }
    /**
     * newer: the calls after lastTs, newest first. Without any, all calls are compared: calls logged late,
     * deleted ones and new names. Null from all (the call log didn't answer): null, nothing is known to have changed.
     * onWatch (call id -> name on the watch) is brought up to date.
     */
    static Calls calls(Map<Long, String> onWatch, long lastTs, List<LogRow> newer, Supplier<List<LogRow>> all) {
        Calls c = new Calls(); c.lastTs = lastTs;
        if (!newer.isEmpty()) {
            c.lastTs = newer.get(0).date;
            for (LogRow r : newer) { (onWatch.containsKey(r.id) ? c.update : c.insert).add(r); onWatch.put(r.id, name(r)); }
            return c;
        }
        List<LogRow> now = all.get(); if (now == null) return null;
        Set<Long> ids = new HashSet<>();
        for (LogRow r : now) {
            ids.add(r.id); String had = onWatch.put(r.id, name(r));
            if (had == null) c.insert.add(r);                            // logged late: it started before lastTs
            else if (!had.equals(name(r))) c.update.add(r);
        }
        for (Long id : new ArrayList<>(onWatch.keySet())) if (!ids.contains(id)) { c.delete.add(id); onWatch.remove(id); }
        return c;
    }

    // ---- texts
    static final class Texts { final List<Long> gone = new ArrayList<>(), read = new ArrayList<>(); }
    /** onWatch, now: text id -> read. The texts deleted on the phone, and those read there since. */
    static Texts texts(Map<Long, Boolean> onWatch, Map<Long, Boolean> now) {
        Texts t = new Texts();
        for (Map.Entry<Long, Boolean> e : onWatch.entrySet()) {
            Boolean r = now.get(e.getKey());
            if (r == null) t.gone.add(e.getKey()); else if (r && !e.getValue()) t.read.add(e.getKey());
        }
        return t;
    }

    // ---- contacts
    static final class Contacts { final Set<Long> insert = new HashSet<>(), update = new HashSet<>(); final List<Long> delete = new ArrayList<>(); }
    /** now: raw contact id -> when its contact last changed. initial: everything is new. */
    static Contacts contacts(boolean initial, Set<Long> onWatch, long lastTs, Map<Long, Long> now) {
        Contacts c = new Contacts();
        for (Map.Entry<Long, Long> e : now.entrySet()) {
            if (initial || !onWatch.contains(e.getKey())) c.insert.add(e.getKey());
            else if (e.getValue() > lastTs) c.update.add(e.getKey());
        }
        if (!initial) for (Long id : onWatch) if (!now.containsKey(id)) c.delete.add(id);
        return c;
    }
    /** The first max favourites: pinned ones in their pinned order, then the others by name. rows: {contact id, pinned position (0: not)}. */
    static List<Long> favourites(List<long[]> rows, Map<Long, String> names, int max) {
        List<long[]> l = new ArrayList<>(rows);
        l.sort((x, y) -> {
            boolean px = x[1] > 0, py = y[1] > 0;
            if (px != py) return px ? -1 : 1;
            if (px && x[1] != y[1]) return Long.compare(x[1], y[1]);
            return names.get(x[0]).compareToIgnoreCase(names.get(y[0]));
        });
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < l.size() && i < max; i++) ids.add(l.get(i)[0]);
        return ids;
    }

    // ---- calendar
    /** Samsung's overlap test. All-day events are stored at UTC midnight: offset is the local one from UTC. */
    static boolean overlaps(long begin, long end, boolean allDay, long from, long to, long offset) {
        long s = allDay ? from + offset : from, e = allDay ? to + offset : to;
        return end > s && begin < e;
    }
    private static final int CAN_CONTRIBUTE = 500;                       // CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
    static boolean deletable(int access, boolean exchange) { return access >= CAN_CONTRIBUTE && !exchange; }
    static boolean editable(int access, boolean exchange, boolean organizer, boolean guestsCanModify) { return deletable(access, exchange) && (organizer || guestsCanModify); }

    /** What to do with an edit made on the watch. */
    enum Do { INSERT, UPDATE, DELETE,
        /** Change or cancel this one instance of a repeating event. */
        EXCEPTION,
        /** The event changed on the phone since the last sync: the phone wins. */
        PHONE_WINS,
        /** A new event without an end: it would fail the whole batch. */
        NO_END, NOTHING }
    static Do edit(CalendarCodec.Edit e, boolean changedOnPhone) {
        if (e.uid <= 0) return e.deleted || e.start < 0 ? Do.NOTHING : e.end < 0 ? Do.NO_END : Do.INSERT;
        if (changedOnPhone) return Do.PHONE_WINS;
        return e.repeat ? Do.EXCEPTION : e.deleted ? Do.DELETE : Do.UPDATE;
    }
    /** The same reminders ({method, minutes}), in any order. */
    static boolean sameAlarms(List<int[]> a, List<int[]> b) {
        if (a.size() != b.size()) return false;
        Set<String> x = new HashSet<>(), y = new HashSet<>();
        for (int[] i : a) x.add(i[0] + ":" + i[1]);
        for (int[] i : b) y.add(i[0] + ":" + i[1]);
        return x.equals(y);
    }

    /** Lets each key through once within windowMs. */
    static final class Once {
        private final Map<String, Long> seen = new HashMap<>(); private final long windowMs;
        Once(long windowMs) { this.windowMs = windowMs; }
        synchronized boolean first(String key, long now) {
            seen.values().removeIf(t -> now - t >= windowMs);
            return seen.putIfAbsent(key, now) == null;
        }
    }
}
