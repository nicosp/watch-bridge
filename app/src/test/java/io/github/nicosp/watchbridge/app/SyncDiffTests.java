package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.nicosp.watchbridge.services.CalendarCodec;
import io.github.nicosp.watchbridge.services.ContactsCodec.LogRow;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the watch is told to add, change and delete: a mistake here loses people's calls, contacts or events. */
public class SyncDiffTests {
    private static LogRow call(long id, long date, String name) { LogRow r = new LogRow(); r.id = id; r.date = date; r.name = name; return r; }
    private static List<Long> ids(List<LogRow> l) { List<Long> out = new ArrayList<>(); for (LogRow r : l) out.add(r.id); return out; }
    private static Map<Long, String> watch(Object... kv) { Map<Long, String> m = new HashMap<>(); for (int i = 0; i < kv.length; i += 2) m.put(((Integer) kv[i]).longValue(), (String) kv[i + 1]); return m; }

    // ---- calls
    @Test public void newCallsOnly() {
        Map<Long, String> m = watch(1, "Anna");
        SyncDiff.Calls c = SyncDiff.calls(m, 100, List.of(call(3, 300, null), call(2, 200, "Bob")), () -> { throw new AssertionError("no need to read them all"); });
        assertEquals(List.of(3L, 2L), ids(c.insert)); assertTrue(c.update.isEmpty() && c.delete.isEmpty()); assertEquals(300, c.lastTs);
        assertEquals(Map.of(1L, "Anna", 2L, "Bob", 3L, ""), m);
    }
    @Test public void nothingNew() {
        Map<Long, String> m = watch(1, "Anna", 2, "");
        SyncDiff.Calls c = SyncDiff.calls(m, 200, List.of(), () -> List.of(call(2, 200, null), call(1, 100, "Anna")));
        assertTrue(c.isEmpty()); assertEquals(200, c.lastTs); assertEquals(2, m.size());
    }
    @Test public void deletedRenamedAndLoggedLate() {
        Map<Long, String> m = watch(1, "Anna", 2, "", 3, "Gone");
        SyncDiff.Calls c = SyncDiff.calls(m, 300, List.of(), () -> List.of(call(4, 150, "Late"), call(2, 200, "Bob"), call(1, 100, "Anna")));
        assertEquals(List.of(4L), ids(c.insert)); assertEquals(List.of(2L), ids(c.update)); assertEquals(List.of(3L), c.delete);
        assertEquals(Map.of(1L, "Anna", 2L, "Bob", 4L, "Late"), m);
    }
    @Test public void callLogThatDoesNotAnswerIsNotEmpty() {
        Map<Long, String> m = watch(1, "Anna", 2, "");
        assertNull(SyncDiff.calls(m, 200, List.of(), () -> null)); assertEquals("as before", 2, m.size());
        assertEquals("a cleared one is", 2, SyncDiff.calls(m, 200, List.of(), List::of).delete.size());
    }

    // ---- texts
    @Test public void textsDeletedOrReadOnThePhone() {
        SyncDiff.Texts t = SyncDiff.texts(Map.of(1L, false, 2L, false, 3L, true, 4L, true), Map.of(1L, true, 2L, false, 3L, true));
        assertEquals(List.of(1L), t.read); assertEquals(List.of(4L), t.gone);
        assertTrue("new ones aren't its business", SyncDiff.texts(Map.of(), Map.of(9L, true)).read.isEmpty());
    }

    // ---- contacts
    @Test public void contactsSinceTheLastSync() {
        SyncDiff.Contacts c = SyncDiff.contacts(false, Set.of(1L, 2L, 3L), 100, Map.of(1L, 50L, 2L, 101L, 4L, 50L));
        assertEquals("new here, however old", Set.of(4L), c.insert); assertEquals(Set.of(2L), c.update); assertEquals(List.of(3L), c.delete);
        SyncDiff.Contacts same = SyncDiff.contacts(false, Set.of(1L), 100, Map.of(1L, 100L)); assertTrue(same.insert.isEmpty() && same.update.isEmpty() && same.delete.isEmpty());
    }
    @Test public void firstSyncSendsThemAll() {
        SyncDiff.Contacts c = SyncDiff.contacts(true, Set.of(1L, 9L), 100, Map.of(1L, 50L, 2L, 200L));
        assertEquals(Set.of(1L, 2L), c.insert); assertTrue(c.update.isEmpty() && c.delete.isEmpty());
    }
    @Test public void favouritesPinnedFirst() {
        Map<Long, String> n = Map.of(1L, "zoe", 2L, "Adam", 3L, "Mia", 4L, "bill");
        List<long[]> rows = List.of(new long[]{ 1, 2 }, new long[]{ 2, 0 }, new long[]{ 3, 1 }, new long[]{ 4, 0 });
        assertEquals(List.of(3L, 1L, 2L, 4L), SyncDiff.favourites(rows, n, 11)); assertEquals(List.of(3L, 1L), SyncDiff.favourites(rows, n, 2)); assertTrue(SyncDiff.favourites(List.of(), n, 11).isEmpty());
    }

    // ---- calendar
    private static CalendarCodec.Edit edit(long uid, long start, long end) { CalendarCodec.Edit e = new CalendarCodec.Edit(); e.uid = uid; e.start = start; e.end = end; return e; }
    @Test public void editsMadeOnTheWatch() {
        CalendarCodec.Edit e = edit(-1, 10, 20); assertEquals(SyncDiff.Do.INSERT, SyncDiff.edit(e, false));
        assertEquals(SyncDiff.Do.NO_END, SyncDiff.edit(edit(-1, 10, -1), false)); assertEquals(SyncDiff.Do.NOTHING, SyncDiff.edit(edit(-1, -1, 20), false));
        e.deleted = true; assertEquals("made and deleted on the watch", SyncDiff.Do.NOTHING, SyncDiff.edit(e, false));
        e = edit(5, 10, 20); assertEquals(SyncDiff.Do.UPDATE, SyncDiff.edit(e, false)); assertEquals(SyncDiff.Do.PHONE_WINS, SyncDiff.edit(e, true));
        e.deleted = true; assertEquals(SyncDiff.Do.DELETE, SyncDiff.edit(e, false)); assertEquals("changed here: not deleted", SyncDiff.Do.PHONE_WINS, SyncDiff.edit(e, true));
        e.repeat = true; assertEquals("one of a series: never the whole series", SyncDiff.Do.EXCEPTION, SyncDiff.edit(e, false));
        e.deleted = false; assertEquals(SyncDiff.Do.EXCEPTION, SyncDiff.edit(e, false));
    }
    @Test public void whoMayChangeAnEvent() {
        assertTrue(SyncDiff.editable(700, false, true, false)); assertTrue("guests may", SyncDiff.editable(500, false, false, true));
        assertFalse(SyncDiff.editable(700, false, false, false)); assertTrue(SyncDiff.deletable(700, false));
        assertFalse("read only", SyncDiff.editable(200, false, true, true)); assertFalse(SyncDiff.deletable(200, false));
        assertFalse("Exchange", SyncDiff.editable(700, true, true, true)); assertFalse(SyncDiff.deletable(700, true));
    }
    @Test public void eventsInTheWindow() {
        assertTrue(SyncDiff.overlaps(5, 15, false, 10, 20, 0)); assertTrue(SyncDiff.overlaps(15, 25, false, 10, 20, 0)); assertTrue(SyncDiff.overlaps(5, 25, false, 10, 20, 0));
        assertFalse("ends as it starts", SyncDiff.overlaps(5, 10, false, 10, 20, 0)); assertFalse(SyncDiff.overlaps(20, 25, false, 10, 20, 0));
        long h = 3_600_000, day = 24 * h, off = 2 * h;                   // UTC+2: the local day starts at 22:00 UTC
        assertTrue("today, all day", SyncDiff.overlaps(day, 2 * day, true, day - off, 2 * day - off, off));
        assertFalse("tomorrow, all day", SyncDiff.overlaps(2 * day, 3 * day, true, day - off, 2 * day - off, off)); assertFalse("yesterday", SyncDiff.overlaps(0, day, true, day - off, 2 * day - off, off));
    }
    @Test public void remindersCompare() {
        assertTrue(SyncDiff.sameAlarms(List.of(new int[]{ 1, 10 }, new int[]{ 1, 60 }), List.of(new int[]{ 1, 60 }, new int[]{ 1, 10 }))); assertTrue(SyncDiff.sameAlarms(List.of(), List.of()));
        assertFalse(SyncDiff.sameAlarms(List.of(new int[]{ 1, 10 }), List.of(new int[]{ 1, 15 }))); assertFalse(SyncDiff.sameAlarms(List.of(new int[]{ 1, 10 }), List.of())); assertFalse(SyncDiff.sameAlarms(List.of(new int[]{ 1, 10 }), List.of(new int[]{ 2, 10 })));
    }
    @Test public void aReminderAlertsOnce() {
        SyncDiff.Once o = new SyncDiff.Once(1000);
        assertTrue(o.first("a", 0)); assertFalse("Android broadcast it again", o.first("a", 5)); assertTrue(o.first("b", 5)); assertFalse(o.first("a", 999)); assertTrue(o.first("a", 1000));
    }
}
