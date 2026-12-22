package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** The watch's reminders kept as tasks (ReminderBridge.Store), with a task app of our own instead of Tasks.org. */
public class ReminderStoreTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c; private FakeTasks tasks; private ReminderBridge.Store store;
    @Before public void setUp() { c = new FakeContext(dir.getRoot()); tasks = new FakeTasks(); store = new ReminderBridge.Store(c, tasks); }

    private static final class FakeTasks implements Tasks {
        final Map<Long, Row> rows = new TreeMap<>(); long nextId = 1, clock = 1000; boolean down; int writes;
        private void up() { if (down) throw new IllegalStateException("no answer"); }
        private void set(Row r, Map<String, Object> v) {
            writes++;
            if (v.containsKey("title")) r.title = (String) v.get("title");
            if (v.containsKey("notes")) r.notes = (String) v.get("notes");
            if (v.containsKey("due_date")) r.due = (Long) v.get("due_date");
            if (v.containsKey("due_all_day")) r.allDay = (Integer) v.get("due_all_day") != 0;
            if (v.containsKey("recurrence")) r.recurrence = (String) v.get("recurrence");
            if (v.containsKey("completed_at")) r.completedAt = (Long) v.get("completed_at");
            r.modifiedAt = ++clock;
        }
        @Override public List<Row> all() { up(); return new ArrayList<>(rows.values()); }
        @Override public Row get(long id) { up(); return rows.get(id); }
        @Override public long add(Map<String, Object> v) { up(); Row r = new Row(); r.id = nextId++; set(r, v); rows.put(r.id, r); return r.id; }
        @Override public boolean update(long id, Map<String, Object> v) { up(); Row r = rows.get(id); if (r == null) return false; set(r, v); return true; }
        @Override public void delete(long id) { up(); rows.remove(id); }
        Row only() { assertEquals(1, rows.size()); return rows.values().iterator().next(); }
        /** The user changes a task in the app. */
        void edit(Row r, String title) { r.title = title; r.modifiedAt = System.currentTimeMillis() + 1000; }
    }
    private static JSONObject item(String uuid, String title, long changed) { return new JSONObject(Map.of("uuid", uuid, "title", title, "modified_time", changed)); }
    /** Changed on the watch just now: after everything in the task app so far. */
    private JSONObject item(String uuid, String title) { return item(uuid, title, ++tasks.clock); }
    private static boolean deleted(List<JSONObject> l, String uuid) { for (JSONObject o : l) if (o.optString("uuid").equals(uuid)) return o.optBoolean("is_deleted"); return false; }

    @Test public void aReminderFromTheWatchBecomesATask() {
        assertEquals("u1", store.apply(item("u1", "Milk")));
        assertEquals("Milk", tasks.only().title);
        assertTrue("the watch has it: not sent back", store.changedSince(1).isEmpty());
        assertEquals("a full sync has it", 1, store.changedSince(0).size());
        store.apply(item("u1", "Milk and bread")); assertEquals("changed, not added", "Milk and bread", tasks.only().title);
        store.apply(item("u2", "")); assertEquals("a task needs a title", "Reminder", tasks.rows.get(2L).title);
        assertFalse("a new one gets an id", store.apply(item("", "No id")).isEmpty());
    }

    @Test public void changesOnThePhoneGoToTheWatch() throws Exception {
        store.apply(item("u1", "Milk")); tasks.edit(tasks.only(), "Oat milk");
        List<JSONObject> l = store.changedSince(1);
        assertEquals(1, l.size()); assertEquals("u1", l.get(0).getString("uuid")); assertTrue(l.get(0).toString(), l.get(0).toString().contains("Oat milk"));
        Tasks.Row r = new Tasks.Row(); r.id = 50; r.title = "Made on the phone"; r.modifiedAt = 5000; tasks.rows.put(50L, r);
        assertEquals(2, store.changedSince(1).size()); assertEquals("each once", 2, store.changedSince(1).size());
    }

    @Test public void thePhonesNewerVersionWins() {
        store.apply(item("u1", "Milk")); tasks.edit(tasks.only(), "Oat milk"); store.changedSince(1);
        assertEquals("u1", store.apply(item("u1", "Changed on the watch before that", tasks.clock))); assertEquals("Oat milk", tasks.only().title);
    }

    @Test public void deletedOnThePhone() {
        store.apply(item("u1", "Milk")); store.apply(item("u2", "Eggs")); tasks.rows.remove(1L);
        List<JSONObject> l = store.changedSince(1);
        assertEquals(1, l.size()); assertTrue(deleted(l, "u1"));
        assertEquals("a full sync has what is left", 1, store.changedSince(0).size());
        store.setLastSyncTime(System.currentTimeMillis() + 1000); assertTrue("the watch knows: forgotten", store.changedSince(1).isEmpty());
    }

    /** The most dangerous mistake here: a task app that doesn't answer must not look like an empty one. */
    @Test public void noAnswerDeletesNothing() {
        store.apply(item("u1", "Milk")); store.apply(item("u2", "Eggs"));
        tasks.down = true;
        assertTrue(store.changedSince(1).isEmpty()); assertEquals(2, store.changedSince(0).size());
        assertNull("not stored: the watch isn't told it was", store.apply(item("u3", "Bread")));
        tasks.down = false;
        assertTrue(store.changedSince(1).isEmpty()); assertEquals(2, tasks.rows.size());
    }

    @Test public void deletedOnTheWatch() {
        store.apply(item("u1", "Milk")); store.apply(item("u2", "Eggs")); store.delete("u1", 0);
        assertEquals("Eggs", tasks.only().title); assertTrue("no news for the watch", store.changedSince(1).isEmpty());
        store.delete("unknown", 0); assertEquals(1, tasks.rows.size());
    }

    @Test public void aTaskGoneIsMadeAgain() { store.apply(item("u1", "Milk")); tasks.rows.clear(); store.apply(item("u1", "Milk")); assertEquals("Milk", tasks.only().title); }

    @Test public void rememberedAfterARestart() {
        store.apply(item("u1", "Milk")); store.setLastSyncTime(77);
        ReminderBridge.Store again = new ReminderBridge.Store(c, tasks);
        assertEquals(77, again.lastSyncTime()); assertTrue("known: no copy of it for the watch", again.changedSince(1).isEmpty());
        int w = tasks.writes; again.apply(item("u1", "Tea")); assertEquals("Tea", tasks.only().title); assertEquals(w + 1, tasks.writes);
    }
}
