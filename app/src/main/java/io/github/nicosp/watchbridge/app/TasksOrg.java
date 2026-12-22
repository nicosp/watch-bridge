package io.github.nicosp.watchbridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tasks.org's content API (15.12 or later), for our own task list there. */
final class TasksOrg implements Tasks {
    private static final String TAG = "ReminderBridge", LIST_NAME = "Watch reminders";
    private static final Uri API = Uri.parse("content://" + ReminderBridge.AUTHORITY + "/v0");
    static final Uri TASKS = Uri.withAppendedPath(API, "tasks");
    private static final Uri LISTS = Uri.withAppendedPath(API, "lists"), ACCOUNTS = Uri.withAppendedPath(API, "accounts");
    private static final String[] COLS = { "_id", "title", "notes", "due_date", "due_all_day", "completed_at", "recurrence", "modified_at" };
    private final Context c;
    private long listId = -1;
    TasksOrg(Context c) { this.c = c; }
    private ContentResolver cr() { return c.getContentResolver(); }

    /** Our task list in Tasks.org, found by name (the user may have moved it to a synced account) or made in the local account. */
    private synchronized long list() {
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

    private static Uri task(long id) { return Uri.withAppendedPath(TASKS, Long.toString(id)); }
    private static Row row(Cursor cu) {
        Row r = new Row();
        r.id = cu.getLong(0); r.title = cu.getString(1); r.notes = cu.getString(2); r.due = cu.getLong(3); r.allDay = cu.getInt(4) != 0;
        r.completedAt = cu.getLong(5); r.recurrence = cu.getString(6); r.modifiedAt = cu.getLong(7);
        return r;
    }
    @Override public List<Row> all() {
        Uri u = TASKS.buildUpon().appendQueryParameter("list_id", Long.toString(list())).appendQueryParameter("limit", "100000").build();   // the API pages at 100 by default
        try (Cursor cu = cr().query(u, COLS, null, null, null)) {
            if (cu == null) throw new IllegalStateException("Tasks.org did not answer");
            List<Row> out = new ArrayList<>();
            while (cu.moveToNext()) out.add(row(cu));
            return out;
        }
    }
    @Override public Row get(long id) {
        try (Cursor cu = cr().query(task(id), COLS, null, null, null)) { return cu != null && cu.moveToFirst() ? row(cu) : null; }
    }
    @Override public long add(Map<String, Object> values) {
        ContentValues v = values(values); v.put("list_id", list());
        Uri made = cr().insert(TASKS, v);
        return made == null ? -1 : Long.parseLong(made.getLastPathSegment());
    }
    @Override public boolean update(long id, Map<String, Object> values) { return cr().update(task(id), values(values), null, null) != 0; }
    @Override public void delete(long id) { cr().delete(task(id), null, null); }

    private static ContentValues values(Map<String, Object> m) {
        ContentValues v = new ContentValues();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getValue() instanceof Long) v.put(e.getKey(), (Long) e.getValue());
            else if (e.getValue() instanceof Integer) v.put(e.getKey(), (Integer) e.getValue());
            else v.put(e.getKey(), (String) e.getValue());
        }
        return v;
    }
}
