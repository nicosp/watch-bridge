// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.json.JSONObject;

import io.github.nicosp.watchbridge.services.ReminderSync;
import io.github.nicosp.watchbridge.services.ReminderTask;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * Watch reminders kept as tasks in Tasks.org (org.tasks), through its API (content://org.tasks.api/v0,
 * Tasks.org 15.12 or later), in a task list of their own, "Watch reminders"
 * (docs/services/reminder/REMINDER.md). The watch's own format of each reminder is kept in the app's
 * files (reminders.json), so what Tasks.org has no field for (colour, alarm ids, place alerts) goes
 * back to the watch unchanged. Reminders kept in OpenTasks by earlier versions are copied over once.
 */
final class ReminderBridge {
    private static final String TAG = "ReminderBridge";
    static final String PROFILE = WatchRouter.P_REMINDER;
    static final String PKG = "org.tasks", AUTHORITY = "org.tasks.api";
    static final String READ = "org.tasks.permission.READ_TASKS", WRITE = "org.tasks.permission.WRITE_TASKS";
    private static final Uri API = Uri.parse("content://" + AUTHORITY + "/v0"),
        TASKS = Uri.withAppendedPath(API, "tasks"), LISTS = Uri.withAppendedPath(API, "lists"), ACCOUNTS = Uri.withAppendedPath(API, "accounts");
    private static final String LIST_NAME = "Watch reminders", NO_TITLE = "Reminder", BACKEND = "tasks.org";

    private static ReminderSync sync; private static Store store;
    private static ContentObserver observer; private static Handler h;
    private ReminderBridge() {}

    /** Tasks.org with its API (15.12 or later) is installed. */
    static boolean installed(Context c) {
        ProviderInfo p = c.getPackageManager().resolveContentProvider(AUTHORITY, 0);
        return p != null;
    }
    static boolean permitted(Context c) {
        return c.checkSelfPermission(READ) == PackageManager.PERMISSION_GRANTED && c.checkSelfPermission(WRITE) == PackageManager.PERMISSION_GRANTED;
    }
    /** On, with Tasks.org installed and allowed: otherwise the watch hears "not supported". */
    static boolean ready(Context c) { return Features.enabled(c, PROFILE) && installed(c) && permitted(c); }

    /** The one sync shared by the router's replies and our pushes; null when reminders are off. */
    static synchronized ReminderSync sync(Context c) {
        if (!ready(c)) return null;
        if (sync == null) { store = new Store(c.getApplicationContext()); sync = new ReminderSync(store); }
        return sync;
    }

    /** The watch is connected: before the first sync, tell it the phone syncs reminders; watch Tasks.org. */
    static void onConnected(Context c, ServiceChannel ch) {
        ReminderSync s = sync(c);
        if (s == null) return;
        ReminderSync.Out o = s.onConnected();
        if (o != null) { ch.send(o.payload); Log.i(TAG, "told the watch the phone syncs reminders"); }
        else Log.i(TAG, "already syncing with the watch: it starts each sync");
        startObserver(c.getApplicationContext(), ch);
    }
    static synchronized void onDisconnected(Context c) {
        if (observer != null) { c.getContentResolver().unregisterContentObserver(observer); observer = null; }
    }
    private static synchronized void startObserver(Context c, ServiceChannel ch) {
        if (observer != null) c.getContentResolver().unregisterContentObserver(observer);
        if (h == null) { HandlerThread t = new HandlerThread("reminders-obs"); t.start(); h = new Handler(t.getLooper()); }
        Runnable push = () -> {
            ReminderSync s = sync(c); if (s == null) return;
            ReminderSync.Out o = s.mobileUpdateInd(System.currentTimeMillis());
            if (o != null) { ch.send(o.payload); Log.i(TAG, "phone: " + o.note); }
        };
        observer = new ContentObserver(h) { @Override public void onChange(boolean self) { h.removeCallbacks(push); h.postDelayed(push, 3000); } };
        try { c.getContentResolver().registerContentObserver(TASKS, true, observer); }   // Tasks.org notifies the collection only
        catch (SecurityException e) { Log.w(TAG, "observer: " + e.getMessage()); observer = null; }
    }

    /** Test hook (DebugInject): our Tasks.org list as log lines, and what we remember of each task. */
    static void dump(Context c) {
        try {
            long list = store != null ? store.list() : new Store(c.getApplicationContext()).list();
            try (Cursor cu = c.getContentResolver().query(tasksIn(list), new String[]{ "_id", "list_id", "title", "notes", "due_date", "due_all_day", "recurrence", "completed_at", "modified_at" }, null, null, null)) {
                while (cu != null && cu.moveToNext()) {
                    StringBuilder b = new StringBuilder("task");
                    for (int i = 0; i < cu.getColumnCount(); i++) b.append(' ').append(cu.getColumnName(i)).append('=').append(cu.getString(i).replace("\n", "|"));
                    Log.i(TAG, b.toString());
                }
            }
        } catch (Exception e) { Log.w(TAG, "dump: " + e); }
        File f = new File(c.getFilesDir(), "reminders.json");
        try { Log.i(TAG, "kept: " + (f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "nothing")); } catch (Exception e) { Log.w(TAG, "kept: " + e); }
    }
    /** Every task of a list (the API pages at 100 by default). */
    private static Uri tasksIn(long list) {
        return TASKS.buildUpon().appendQueryParameter("list_id", Long.toString(list)).appendQueryParameter("limit", "100000").build();
    }
    private static Uri task(long id) { return Uri.withAppendedPath(TASKS, Long.toString(id)); }

    /**
     * The reminders: uuid -> {task id, the watch item, the task's modified_at as last seen,
     * when it last changed on our side}. A task changed in Tasks.org since it was last seen is a
     * phone change; a task gone from Tasks.org is a phone deletion.
     */
    static final class Store implements ReminderSync.Store {
        private final Context c; private final File file; private final SharedPreferences p;
        private final Map<String, JSONObject> recs = new HashMap<>();
        private final Map<Integer, String> temps = new HashMap<>();
        private long listId = -1;

        Store(Context c) {
            this.c = c; this.file = new File(c.getFilesDir(), "reminders.json"); this.p = c.getSharedPreferences("reminders", Context.MODE_PRIVATE);
            try {
                if (file.exists()) {
                    JSONObject all = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                    for (Iterator<String> it = all.keys(); it.hasNext(); ) { String k = it.next(); recs.put(k, all.getJSONObject(k)); }
                }
            } catch (Exception e) { Log.w(TAG, "reading " + file.getName() + ": " + e); }
        }
        private void save() {
            try {
                JSONObject all = new JSONObject(); for (Map.Entry<String, JSONObject> e : recs.entrySet()) all.put(e.getKey(), e.getValue());
                File tmp = new File(file.getPath() + ".tmp"); Files.write(tmp.toPath(), all.toString().getBytes(StandardCharsets.UTF_8));
                if (!tmp.renameTo(file)) Log.w(TAG, "could not save " + file.getName());
            } catch (Exception e) { Log.w(TAG, "saving: " + e); }
        }
        private ContentResolver cr() { return c.getContentResolver(); }

        /** Our task list in Tasks.org, found by name (the user may have moved it to a synced account) or made in the local account. */
        synchronized long list() {
            if (listId >= 0) return listId;
            try (Cursor cu = cr().query(LISTS.buildUpon().appendQueryParameter("limit", "100000").build(), new String[]{ "_id", "title", "access" }, null, null, null)) {
                while (cu != null && cu.moveToNext())
                    if (LIST_NAME.equals(cu.getString(1)) && !"read_only".equals(cu.getString(2))) return listId = cu.getLong(0);
            }
            long account = -1;
            try (Cursor cu = cr().query(ACCOUNTS, new String[]{ "_id", "type" }, null, null, null)) {
                while (cu != null && cu.moveToNext()) {
                    if ("local".equals(cu.getString(1))) { account = cu.getLong(0); break; }
                    if (account < 0) account = cu.getLong(0);
                }
            }
            if (account < 0) throw new IllegalStateException("Tasks.org has no account to make the task list in");
            ContentValues v = new ContentValues();
            v.put("account_id", account); v.put("title", LIST_NAME); v.put("color", 0xFF3CA1FF); v.put("icon", "watch");
            Uri made = cr().insert(LISTS, v);
            if (made == null) throw new IllegalStateException("Tasks.org did not make the task list");
            Log.i(TAG, "made the Tasks.org list \"" + LIST_NAME + "\"");
            return listId = Long.parseLong(made.getLastPathSegment());
        }

        /** Once: reminders kept in OpenTasks by an earlier version become Tasks.org tasks. */
        private void migrate() {
            if (BACKEND.equals(p.getString("backend", ""))) return;
            int n = 0;
            for (Map.Entry<String, JSONObject> e : new ArrayList<>(recs.entrySet())) {
                JSONObject r = e.getValue();
                if (r.optBoolean("deleted") || r.optJSONObject("item") == null) { recs.remove(e.getKey()); continue; }
                r.remove("task");
                if (write(e.getKey(), r.optJSONObject("item"), r.optLong("changed")) != null) n++;
            }
            save();
            p.edit().putString("backend", BACKEND).apply();
            if (n > 0) Log.i(TAG, "copied " + n + " reminder(s) to Tasks.org");
        }

        /** Reads Tasks.org: new and edited tasks get a watch item, missing ones a deletion. */
        private synchronized void refresh(long now) {
            migrate();
            Map<Long, String> byTask = new HashMap<>();
            for (Map.Entry<String, JSONObject> e : recs.entrySet()) if (!e.getValue().optBoolean("deleted")) byTask.put(e.getValue().optLong("task"), e.getKey());
            Set<Long> seen = new HashSet<>(); boolean changed = false;
            String[] cols = { "_id", "title", "notes", "due_date", "due_all_day", "completed_at", "recurrence", "modified_at" };
            try (Cursor cu = cr().query(tasksIn(list()), cols, null, null, null)) {
                if (cu == null) throw new IllegalStateException("Tasks.org did not answer");
                while (cu.moveToNext()) {
                    long id = cu.getLong(0);
                    seen.add(id);
                    long lm = cu.getLong(7);
                    String uuid = byTask.get(id);
                    JSONObject rec = uuid == null ? null : recs.get(uuid);
                    if (rec != null && rec.optLong("seen") >= lm) continue;                  // unchanged since we wrote or read it
                    ReminderTask t = new ReminderTask();
                    JSONObject old = rec == null ? null : rec.optJSONObject("item");
                    t.title = cu.getString(1);
                    if (NO_TITLE.equals(t.title) && old != null && old.optString("title", old.optString("text", "")).isEmpty()) t.title = "";
                    t.setNotes(cu.getString(2));
                    long due = cu.getLong(3); t.due = due == 0 ? -1 : due; t.allDay = cu.getInt(4) != 0;
                    t.done = cu.getLong(5) != 0; String r = cu.getString(6); t.rrule = r.isEmpty() ? null : r; t.modified = lm > 0 ? lm : now;
                    if (rec == null) { uuid = UUID.randomUUID().toString(); rec = new JSONObject().put("task", id); }
                    rec.put("item", t.toWire(old, uuid, now)).put("seen", lm).put("changed", now);
                    recs.put(uuid, rec); changed = true;
                }
            } catch (Exception e) { Log.w(TAG, "reading Tasks.org: " + e); return; }
            for (Map.Entry<Long, String> e : byTask.entrySet()) if (!seen.contains(e.getKey())) {   // deleted on the phone
                try { recs.get(e.getValue()).put("deleted", true).put("changed", now); changed = true; } catch (Exception ignored) {}
            }
            if (changed) save();
        }

        @Override public synchronized List<JSONObject> changedSince(long t) {
            long now = System.currentTimeMillis();
            refresh(now);
            List<JSONObject> out = new ArrayList<>();
            for (Map.Entry<String, JSONObject> e : recs.entrySet()) {
                JSONObject r = e.getValue();
                boolean deleted = r.optBoolean("deleted");
                if (t == 0 ? deleted : r.optLong("changed") <= t) continue;
                try {
                    out.add(deleted ? new JSONObject().put("uuid", e.getKey()).put("is_deleted", true).put("modified_time", r.optLong("changed"))
                                    : r.getJSONObject("item"));
                } catch (Exception ignored) {}
            }
            return out;
        }

        @Override public synchronized String apply(JSONObject item) {
            migrate();
            String uuid = item.optString("uuid", "");
            if (uuid.isEmpty()) uuid = UUID.randomUUID().toString();
            JSONObject rec = recs.get(uuid);
            if (rec != null && !rec.optBoolean("deleted") && rec.optLong("seen") > item.optLong("modified_time", 0)) {   // changed later on the phone: the phone wins
                Log.i(TAG, "kept the phone's newer version of a reminder"); return uuid;
            }
            return write(uuid, item, 0);   // changed 0: the watch has it already
        }

        /** The watch item as our task: updated in place, or made when it has none (or it was deleted). */
        private String write(String uuid, JSONObject item, long changed) {
            try {
                JSONObject rec = recs.get(uuid);
                ReminderTask t = ReminderTask.fromWire(item);
                long id = rec == null || rec.optBoolean("deleted") ? -1 : rec.optLong("task", -1);
                long[] now = id < 0 ? null : current(id);                                       // {completed_at, has recurrence}
                if (now == null) id = -1;
                ContentValues v = new ContentValues();
                v.put("title", t.title.trim().isEmpty() ? NO_TITLE : t.title);
                if (!t.checks.isEmpty()) v.put("notes", t.notes());
                if (t.due >= 0) { v.put("due_date", t.due); v.put("due_all_day", t.allDay ? 1 : 0); }
                else v.put("due_date", 0);
                v.put("recurrence", t.rrule == null ? "" : t.rrule);
                // Completing a repeating task moves it to its next date in Tasks.org: the watch does that itself and
                // sends the new date, so only a change of state is written, and never for a repeating reminder.
                boolean wasDone = now != null && now[0] != 0;
                if (t.rrule == null && t.done != wasDone) v.put("completed_at", t.done ? (t.modified > 0 ? t.modified : System.currentTimeMillis()) : 0);
                if (id < 0 || cr().update(task(id), v, null, null) == 0) {
                    v.put("list_id", list());
                    Uri made = cr().insert(TASKS, v);
                    if (made == null) return null;
                    id = Long.parseLong(made.getLastPathSegment());
                }
                JSONObject stored = new JSONObject(item.toString()).put("uuid", uuid); stored.remove("temp_repeat_id");
                recs.put(uuid, new JSONObject().put("task", id).put("item", stored).put("seen", current(id) == null ? System.currentTimeMillis() : modifiedAt(id)).put("changed", changed));
                save();
                return uuid;
            } catch (Exception e) { Log.w(TAG, "storing a reminder from the watch: " + e); return null; }
        }
        /** {completed_at, 1 if it repeats}, or null when the task is gone. */
        private long[] current(long id) {
            try (Cursor cu = cr().query(task(id), new String[]{ "completed_at", "recurrence" }, null, null, null)) {
                return cu != null && cu.moveToFirst() ? new long[]{ cu.getLong(0), cu.getString(1).isEmpty() ? 0 : 1 } : null;
            }
        }
        private long modifiedAt(long id) {
            try (Cursor cu = cr().query(task(id), new String[]{ "modified_at" }, null, null, null)) {
                return cu != null && cu.moveToFirst() ? cu.getLong(0) : System.currentTimeMillis();
            }
        }

        @Override public synchronized void delete(String uuid, long modifiedTime) {
            JSONObject rec = recs.remove(uuid); save();
            if (rec == null || rec.optBoolean("deleted") || !rec.has("task")) return;
            try { cr().delete(task(rec.optLong("task")), null, null); }
            catch (Exception e) { Log.w(TAG, "deleting a task: " + e); }
        }

        @Override public long lastSyncTime() { return p.getLong("last_sync", 0); }
        @Override public synchronized void setLastSyncTime(long t) {
            p.edit().putLong("last_sync", t).apply();
            boolean drop = recs.values().removeIf(r -> r.optBoolean("deleted") && r.optLong("changed") <= t);   // the watch has the deletion
            if (drop) save();
        }
        @Override public synchronized String uuidForTemp(int id) { return temps.get(id); }
        @Override public synchronized void rememberTemp(int id, String uuid) { temps.put(id, uuid); }
        @Override public synchronized void clearTemps() { temps.clear(); }
    }
}
