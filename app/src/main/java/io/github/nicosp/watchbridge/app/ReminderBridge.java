// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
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
import java.util.TimeZone;
import java.util.UUID;

import org.json.JSONObject;

import io.github.nicosp.watchbridge.services.ReminderSync;
import io.github.nicosp.watchbridge.services.ReminderTask;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * Watch reminders kept as tasks in OpenTasks (org.dmfs.tasks), in a task list of their own,
 * "Watch reminders" (services/reminder/REMINDER.md). The watch's own format of each reminder is
 * kept in the app's files (reminders.json), so what OpenTasks has no field for (colour, alarm
 * ids, place alerts) goes back to the watch unchanged.
 */
final class ReminderBridge {
    private static final String TAG = "ReminderBridge";
    static final String PROFILE = WatchRouter.P_REMINDER;
    static final String PKG = "org.dmfs.tasks";
    static final String READ = "org.dmfs.permission.READ_TASKS", WRITE = "org.dmfs.permission.WRITE_TASKS";
    private static final Uri TASKS = Uri.parse("content://org.dmfs.tasks/tasks"), LISTS = Uri.parse("content://org.dmfs.tasks/tasklists");
    private static final String LOCAL_TYPE = "org.dmfs.account.LOCAL", LOCAL_NAME = "Local", LIST_NAME = "Watch reminders";

    private static ReminderSync sync; private static Store store;
    private static ContentObserver observer; private static Handler h;
    private ReminderBridge() {}

    static boolean installed(Context c) {
        try { c.getPackageManager().getPackageInfo(PKG, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }
    static boolean permitted(Context c) {
        return c.checkSelfPermission(READ) == PackageManager.PERMISSION_GRANTED && c.checkSelfPermission(WRITE) == PackageManager.PERMISSION_GRANTED;
    }
    /** On, with OpenTasks installed and allowed: otherwise the watch hears "not supported". */
    static boolean ready(Context c) { return Features.enabled(c, PROFILE) && installed(c) && permitted(c); }

    /** The one sync shared by the router's replies and our pushes; null when reminders are off. */
    static synchronized ReminderSync sync(Context c) {
        if (!ready(c)) return null;
        if (sync == null) { store = new Store(c.getApplicationContext()); sync = new ReminderSync(store); }
        return sync;
    }

    /** The watch is connected: before the first sync, tell it the phone syncs reminders; watch OpenTasks. */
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
        try { c.getContentResolver().registerContentObserver(TASKS, true, observer); }
        catch (SecurityException e) { Log.w(TAG, "observer: " + e.getMessage()); observer = null; }
    }

    /** Test hook (DebugInject): our OpenTasks list as log lines, and what we remember of each task. */
    static void dump(Context c) {
        try (Cursor cu = c.getContentResolver().query(TASKS, new String[]{ "_id", "list_id", "title", "description", "due", "is_allday", "tz", "rrule", "status", "last_modified", "_deleted", "dtstart" }, null, null, "_id")) {
            while (cu != null && cu.moveToNext()) {
                StringBuilder b = new StringBuilder("task");
                for (int i = 0; i < cu.getColumnCount(); i++) b.append(' ').append(cu.getColumnName(i)).append('=').append(cu.isNull(i) ? "null" : cu.getString(i).replace("\n", "|"));
                Log.i(TAG, b.toString());
            }
        }
        File f = new File(c.getFilesDir(), "reminders.json");
        try { Log.i(TAG, "kept: " + (f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "nothing")); } catch (Exception e) { Log.w(TAG, "kept: " + e); }
    }

    /**
     * The reminders: uuid -> {task id, the watch item, the task's last_modified as last seen,
     * when it last changed on our side}. A task changed in OpenTasks since it was last seen is a
     * phone change; a task gone from OpenTasks is a phone deletion.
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
        private static Uri asSyncAdapter(Uri u) {
            return u.buildUpon().appendQueryParameter("caller_is_syncadapter", "true")
                .appendQueryParameter("account_name", LOCAL_NAME).appendQueryParameter("account_type", LOCAL_TYPE).build();
        }

        /** Our task list in OpenTasks, made the first time. */
        private long list() {
            if (listId >= 0) return listId;
            try (Cursor cu = cr().query(LISTS, new String[]{ "_id" }, "account_type=? AND list_name=?", new String[]{ LOCAL_TYPE, LIST_NAME }, null)) {
                if (cu != null && cu.moveToFirst()) return listId = cu.getLong(0);
            }
            ContentValues v = new ContentValues();
            v.put("list_name", LIST_NAME); v.put("list_color", 0xFF3CA1FF); v.put("visible", 1); v.put("sync_enabled", 1);
            Uri made = cr().insert(asSyncAdapter(LISTS), v);
            if (made == null) throw new IllegalStateException("OpenTasks did not make the task list");
            Log.i(TAG, "made the OpenTasks list \"" + LIST_NAME + "\"");
            return listId = Long.parseLong(made.getLastPathSegment());
        }

        /** Reads OpenTasks: new and edited tasks get a watch item, missing ones a deletion. */
        private synchronized void refresh(long now) {
            Map<Long, String> byTask = new HashMap<>();
            for (Map.Entry<String, JSONObject> e : recs.entrySet()) if (!e.getValue().optBoolean("deleted")) byTask.put(e.getValue().optLong("task"), e.getKey());
            Set<Long> seen = new HashSet<>(); boolean changed = false;
            String[] cols = { "_id", "title", "description", "due", "is_allday", "status", "rrule", "last_modified", "_deleted" };
            try (Cursor cu = cr().query(TASKS, cols, "list_id=?", new String[]{ Long.toString(list()) }, null)) {
                while (cu != null && cu.moveToNext()) {
                    long id = cu.getLong(0);
                    if (!cu.isNull(8) && cu.getInt(8) != 0) continue;                       // deleted, waiting to be purged
                    seen.add(id);
                    long lm = cu.isNull(7) ? 0 : cu.getLong(7);
                    String uuid = byTask.get(id);
                    JSONObject rec = uuid == null ? null : recs.get(uuid);
                    if (rec != null && rec.optLong("seen") >= lm) continue;                  // unchanged since we wrote or read it
                    ReminderTask t = new ReminderTask();
                    t.title = cu.isNull(1) ? "" : cu.getString(1); t.setNotes(cu.isNull(2) ? null : cu.getString(2));
                    t.due = cu.isNull(3) ? -1 : cu.getLong(3); t.allDay = !cu.isNull(4) && cu.getInt(4) != 0;
                    t.done = !cu.isNull(5) && cu.getInt(5) == 2; t.rrule = cu.isNull(6) ? null : cu.getString(6); t.modified = lm > 0 ? lm : now;
                    if (rec == null) { uuid = UUID.randomUUID().toString(); rec = new JSONObject().put("task", id); }
                    rec.put("item", t.toWire(rec.optJSONObject("item"), uuid, now)).put("seen", lm).put("changed", now);
                    recs.put(uuid, rec); changed = true;
                }
            } catch (Exception e) { Log.w(TAG, "reading OpenTasks: " + e); return; }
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
            try {
                String uuid = item.optString("uuid", "");
                if (uuid.isEmpty()) uuid = UUID.randomUUID().toString();
                JSONObject rec = recs.get(uuid);
                long mod = item.optLong("modified_time", 0);
                if (rec != null && !rec.optBoolean("deleted") && rec.optLong("seen") > mod) {     // changed later on the phone: the phone wins
                    Log.i(TAG, "kept the phone's newer version of a reminder"); return uuid;
                }
                ReminderTask t = ReminderTask.fromWire(item);
                ContentValues v = new ContentValues();
                v.put("title", t.title);
                if (!t.checks.isEmpty()) v.put("description", t.notes());
                v.put("status", t.done ? 2 : 0);
                if (t.due >= 0) {
                    v.put("due", t.due); v.put("is_allday", t.allDay ? 1 : 0); v.put("tz", t.allDay ? null : TimeZone.getDefault().getID());
                    if (t.rrule != null) v.put("dtstart", t.due); else v.putNull("dtstart");   // a repeat needs a start
                } else { v.putNull("due"); v.putNull("dtstart"); }
                v.put("rrule", t.rrule);
                long id = rec == null || rec.optBoolean("deleted") ? -1 : rec.optLong("task", -1);
                if (id < 0 || cr().update(Uri.withAppendedPath(TASKS, Long.toString(id)), v, null, null) == 0) {
                    v.put("list_id", list());
                    Uri made = cr().insert(TASKS, v);
                    if (made == null) return null;
                    id = Long.parseLong(made.getLastPathSegment());
                }
                JSONObject stored = new JSONObject(item.toString()).put("uuid", uuid); stored.remove("temp_repeat_id");
                recs.put(uuid, new JSONObject().put("task", id).put("item", stored).put("seen", lastModified(id)).put("changed", 0));   // the watch has it already
                save();
                return uuid;
            } catch (Exception e) { Log.w(TAG, "storing a reminder from the watch: " + e); return null; }
        }
        private long lastModified(long id) {
            try (Cursor cu = cr().query(Uri.withAppendedPath(TASKS, Long.toString(id)), new String[]{ "last_modified" }, null, null, null)) {
                return cu != null && cu.moveToFirst() && !cu.isNull(0) ? cu.getLong(0) : System.currentTimeMillis();
            }
        }

        @Override public synchronized void delete(String uuid, long modifiedTime) {
            JSONObject rec = recs.remove(uuid); save();
            if (rec == null || rec.optBoolean("deleted")) return;
            try { cr().delete(asSyncAdapter(Uri.withAppendedPath(TASKS, Long.toString(rec.optLong("task")))), null, null); }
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
