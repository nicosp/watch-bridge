package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.CalendarContract;
import android.util.Log;

import io.github.nicosp.watchbridge.services.CalendarCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/** Calendar for the watch on the public CalendarContract API (docs/services/calendar/CALENDAR.md). */
final class CalendarBridge {
    private static final String TAG = "CalendarBridge";
    static final CalendarCodec.Sync SYNC = new CalendarCodec.Sync();
    private static final long RETRY_MS = 5000; private static final int MAX_RETRY = 3;
    private static HandlerThread thread; private static Handler h;
    private static byte[] pendingUpdate; private static int retries;
    private CalendarBridge() {}

    private static final String[] PROJ = {
        CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
        CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.TITLE, CalendarContract.Instances.DESCRIPTION,
        CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.EVENT_TIMEZONE, CalendarContract.Instances.DISPLAY_COLOR,
        CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.RRULE, CalendarContract.Instances.RDATE,
        CalendarContract.Instances.ORGANIZER, CalendarContract.Instances.OWNER_ACCOUNT, CalendarContract.Instances.GUESTS_CAN_MODIFY,
        CalendarContract.Instances.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Instances.HAS_ALARM,
        CalendarContract.Instances.VISIBLE };

    /** Instances overlapping [start,end] (all-day instances are stored at UTC midnight: shift by the local offset). */
    static List<CalendarCodec.Instance> instances(Context ctx, long start, long end) {
        List<CalendarCodec.Instance> out = new ArrayList<>();
        long off = TimeZone.getDefault().getOffset(start);
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, start - 86_400_000L); ContentUris.appendId(b, end + 86_400_000L);
        Map<Long, List<int[]>> rem = new HashMap<>();
        try (Cursor c = ctx.getContentResolver().query(b.build(), PROJ, CalendarContract.Instances.VISIBLE + "=1", null, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                CalendarCodec.Instance i = new CalendarCodec.Instance();
                i.eventId = c.getLong(0); i.begin = c.getLong(1); i.end = c.getLong(2); i.allDay = c.getInt(3) == 1;
                long s = i.allDay ? start + off : start, e = i.allDay ? end + off : end;
                if (!(i.end > s && i.begin < e)) continue;            // Samsung's overlap test
                i.title = c.getString(4); i.description = c.getString(5); i.location = c.getString(6); i.timezone = c.getString(7);
                i.color = c.getInt(8); i.selfAttendeeStatus = c.getInt(9);
                i.repeat = notEmpty(c.getString(10)) || notEmpty(c.getString(11));
                i.organizer = c.getString(12);
                String owner = c.getString(13), type = c.getString(16);
                boolean organizer = owner != null && owner.equalsIgnoreCase(i.organizer), eas = type != null && type.contains("exchange");
                int access = c.getInt(15);
                i.editable = access >= 500 && (organizer || c.getInt(14) == 1) && !eas;
                i.deletable = access >= 500 && !eas;
                if (c.getInt(17) == 1) i.reminders.addAll(rem.computeIfAbsent(i.eventId, id -> reminders(ctx, id)));
                i.watchUid = watchUid(ctx, i.eventId);
                out.add(i);
            }
        } catch (SecurityException e) { Log.w(TAG, "needs calendar permission: " + e.getMessage()); }
        return out;
    }
    private static List<int[]> reminders(Context ctx, long eventId) {
        List<int[]> r = new ArrayList<>();
        try (Cursor c = CalendarContract.Reminders.query(ctx.getContentResolver(), eventId,
                new String[]{ CalendarContract.Reminders.METHOD, CalendarContract.Reminders.MINUTES })) {
            while (c != null && c.moveToNext()) r.add(new int[]{ c.getInt(0), c.getInt(1) });
        } catch (Exception ignored) {}
        return r;
    }

    /** Watch calendar changes and push diffs (Samsung: PROVIDER_CHANGED / content trigger). */
    static synchronized void start(Context ctx, WatchRouter.Actions actions) {
        pushActions = actions;
        if (thread == null) { thread = new HandlerThread("calendar-sync"); thread.start(); h = new Handler(thread.getLooper()); }
        if (observing) return;
        // Retried on every call: without calendar permission the registration fails, and the
        // permission may be granted later while the app keeps running.
        ContentObserver obs = new ContentObserver(h) {
            @Override public void onChange(boolean self) { h.removeCallbacks(push); h.postDelayed(push, 1000); }   // 1 s, as Samsung's job
        };
        try { ctx.getContentResolver().registerContentObserver(CalendarContract.CONTENT_URI, true, obs); observing = true; }
        catch (SecurityException e) { Log.w(TAG, "calendar observer: " + e.getMessage()); }
    }
    private static boolean observing;
    private static WatchRouter.Actions pushActions;
    private static final Runnable push = () -> {
        checkAlertsHandledOnPhone();
        if (pushActions == null || !SYNC.hasWindow()) return;
        byte[] u = SYNC.diff(WatchRouter.vcsFor(pushActions, SYNC, SYNC.start, SYNC.end));
        if (u != null) sendWithRetry(u);
    };

    /** Diff and push now (after applying watch edits). */
    static void pushNow() { if (h != null) { h.removeCallbacks(push); h.post(push); } else push.run(); }

    /** update-ind: resend every 5 s, at most 3 times, until calendar-update-ack. */
    static synchronized void sendWithRetry(byte[] update) {
        pendingUpdate = update; retries = 0; send(update);
        Log.i(TAG, "pushed a calendar change to the watch (" + update.length + " bytes)");
        if (h != null) { h.removeCallbacks(retry); h.postDelayed(retry, RETRY_MS); }
    }
    private static final Runnable retry = () -> {
        synchronized (CalendarBridge.class) {
            if (pendingUpdate == null || ++retries > MAX_RETRY) { pendingUpdate = null; return; }
            send(pendingUpdate); h.postDelayed(CalendarBridge.retry, RETRY_MS);
        }
    };
    static synchronized void acked() {
        if (pendingUpdate != null) Log.i(TAG, "the watch acknowledged the calendar change");
        pendingUpdate = null; if (h != null) h.removeCallbacks(retry);
    }

    private static void send(byte[] m) {
        ServiceChannel ch = WatchService.calendarChannel();
        if (ch == null) return;
        try { ch.send(m); } catch (Exception e) { Log.d(TAG, "send: " + e.getMessage()); }
    }

    static void open(Context ctx, long eventId, long start, long end) {
        Intent i = new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(i); } catch (Exception e) { Log.w(TAG, "open event: " + e.getMessage()); }
    }
    private static boolean notEmpty(String s) { return s != null && !s.isEmpty(); }

    // ------------------------------------------------------------- watch-side edits (§2.10)
    /** Phone event _id -> the watch's id for events created on the watch (Samsung's UidMatching table). */
    private static String watchUid(Context ctx, long id) { return ctx.getSharedPreferences("cal_uid", Context.MODE_PRIVATE).getString(Long.toString(id), null); }
    private static void mapWatchUid(Context ctx, long id, String w) { ctx.getSharedPreferences("cal_uid", Context.MODE_PRIVATE).edit().putString(Long.toString(id), w).apply(); }

    /** Apply the watch's edits as Samsung's EventContentProviderRepository, on the public API. */
    static void applyEdits(Context ctx, WatchRouter.Actions actions, List<CalendarCodec.Edit> edits) {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "watch edited the calendar but WRITE_CALENDAR is not granted: ignored (as Samsung without permission)"); return;
        }
        List<String> current = SYNC.hasWindow() ? WatchRouter.vcsFor(actions, SYNC, SYNC.start, SYNC.end) : new ArrayList<>();
        boolean anyInsert = false; for (CalendarCodec.Edit e : edits) if (e.uid <= 0 && !e.deleted) anyInsert = true;
        long cal = anyInsert ? defaultCalendar(ctx) : -1;                     // only touch the default calendar when inserting
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        List<Object[]> inserted = new ArrayList<>();                         // {op index, watch uid}
        for (CalendarCodec.Edit e : edits) {
            if (e.uid > 0 && SYNC.phoneChanged(e.uid, current)) { Log.i(TAG, "watch edit of " + e.uid + " dropped: changed on the phone since the last sync"); continue; }
            if (e.uid <= 0) {                                                // new event
                if (e.deleted || e.start < 0) continue;
                if (e.end < 0) { Log.w(TAG, "watch created an event without an end time: skipped (would fail the whole batch)"); continue; }
                int idx = ops.size();
                ops.add(ContentProviderOperation.newInsert(CalendarContract.Events.CONTENT_URI).withValues(values(e, cal, true)).build());
                for (int[] a : e.alarms) ops.add(ContentProviderOperation.newInsert(CalendarContract.Reminders.CONTENT_URI)
                    .withValueBackReference(CalendarContract.Reminders.EVENT_ID, idx)
                    .withValue(CalendarContract.Reminders.METHOD, a[0]).withValue(CalendarContract.Reminders.MINUTES, a[1]).build());
                if (e.watchUid != null) inserted.add(new Object[]{ idx, e.watchUid });
            } else if (e.repeat) {                                           // one instance of a recurring event: an exception
                ContentValues v = e.deleted ? new ContentValues() : values(e, cal, false);
                v.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, e.originalStart);
                if (e.deleted) v.put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED);
                v.remove(CalendarContract.Events.CALENDAR_ID);
                int exIdx = ops.size();
                ops.add(ContentProviderOperation.newInsert(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, e.uid)).withValues(v).build());
                if (!e.deleted) for (int[] a : e.alarms) ops.add(ContentProviderOperation.newInsert(CalendarContract.Reminders.CONTENT_URI)   // the instance's own alarms
                    .withValueBackReference(CalendarContract.Reminders.EVENT_ID, exIdx)
                    .withValue(CalendarContract.Reminders.METHOD, a[0]).withValue(CalendarContract.Reminders.MINUTES, a[1]).build());
            } else if (e.deleted) {
                ops.add(ContentProviderOperation.newDelete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.uid)).build());
            } else {
                ContentValues v = values(e, cal, false); v.remove(CalendarContract.Events.CALENDAR_ID);
                ops.add(ContentProviderOperation.newUpdate(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.uid)).withValues(v).build());
                List<int[]> old = reminders(ctx, e.uid);
                if (!sameAlarms(old, e.alarms)) {                            // replace reminders only if they differ
                    ops.add(ContentProviderOperation.newDelete(CalendarContract.Reminders.CONTENT_URI)
                        .withSelection(CalendarContract.Reminders.EVENT_ID + "=?", new String[]{ Long.toString(e.uid) }).build());
                    for (int[] a : e.alarms) ops.add(ContentProviderOperation.newInsert(CalendarContract.Reminders.CONTENT_URI)
                        .withValue(CalendarContract.Reminders.EVENT_ID, e.uid).withValue(CalendarContract.Reminders.METHOD, a[0]).withValue(CalendarContract.Reminders.MINUTES, a[1]).build());
                }
            }
        }
        if (ops.isEmpty()) return;
        try {
            ContentProviderResult[] r = ctx.getContentResolver().applyBatch(CalendarContract.AUTHORITY, ops);
            for (Object[] x : inserted) { Uri u = r[(Integer) x[0]].uri; if (u != null) mapWatchUid(ctx, ContentUris.parseId(u), (String) x[1]); }
            Log.i(TAG, "applied " + edits.size() + " watch calendar edit(s)");
        } catch (Exception ex) { Log.w(TAG, "apply watch edits: " + ex); }
    }
    private static ContentValues values(CalendarCodec.Edit e, long cal, boolean insert) {
        ContentValues v = new ContentValues();
        v.put(CalendarContract.Events.CALENDAR_ID, cal);
        if (e.summary != null) v.put(CalendarContract.Events.TITLE, e.summary);
        if (e.location != null) v.put(CalendarContract.Events.EVENT_LOCATION, e.location);
        if (e.description != null) v.put(CalendarContract.Events.DESCRIPTION, e.description);
        if (e.organizer != null) v.put(CalendarContract.Events.ORGANIZER, e.organizer);
        if (e.start >= 0) v.put(CalendarContract.Events.DTSTART, e.start);
        if (e.end >= 0) v.put(CalendarContract.Events.DTEND, e.end);
        v.put(CalendarContract.Events.ALL_DAY, e.allDay ? 1 : 0);
        v.put(CalendarContract.Events.EVENT_TIMEZONE, e.allDay ? "UTC" : e.timezone);   // Android: all-day events are UTC
        v.put(CalendarContract.Events.HAS_ALARM, e.alarms.isEmpty() ? 0 : 1);
        if (insert) { v.put(CalendarContract.Events.HAS_ATTENDEE_DATA, 1); v.put(CalendarContract.Events.STATUS, 0); }   // as Samsung
        return v;
    }
    private static boolean sameAlarms(List<int[]> a, List<int[]> b) {
        if (a.size() != b.size()) return false;
        Set<String> x = new HashSet<>(), y = new HashSet<>();
        for (int[] i : a) x.add(i[0] + ":" + i[1]); for (int[] i : b) y.add(i[0] + ":" + i[1]);
        return x.equals(y);
    }
    /** Samsung DefaultAccountHelper on the public API: a writable calendar, primary first; made visible. */
    private static long defaultCalendar(Context ctx) {
        long id = 1;
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI,
                new String[]{ CalendarContract.Calendars._ID }, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=500", null,
                CalendarContract.Calendars.IS_PRIMARY + " DESC, " + CalendarContract.Calendars._ID)) {
            if (c != null && c.moveToFirst()) id = c.getLong(0);
        } catch (Exception e) { Log.w(TAG, "default calendar: " + e); }
        try {
            ContentValues v = new ContentValues(); v.put(CalendarContract.Calendars.VISIBLE, 1);
            ctx.getContentResolver().update(ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, id), v, null, null);
        } catch (Exception ignored) {}
        return id;
    }

    // ------------------------------------------------------------- reminder alerts (§2.11-2.13)
    /** Reminder (CalendarAlerts _id, instance begin, alarm time) -> when it was sent. Android can
     *  broadcast the same reminder again seconds later (seen 5 s apart on a Xiaomi phone), so each
     *  goes to the watch once within REPEAT_MS; Samsung's 1 s window per event is too short for that.
     *  The begin and alarm time are in the key so that an edited event's new reminder always goes
     *  through, even if Android reuses a row id. Snoozes don't pass here. */
    private static final Map<String, Long> recentAlert = new HashMap<>();
    static final long REPEAT_MS = 10 * 60_000L;
    private static final Map<Long, Long> sentAlerts = new HashMap<>();       // CalendarAlerts _id -> event id, awaiting handling

    /** The platform's reminder broadcast (instead of Samsung Calendar's SEND_ALERTINFO_ACTION). */
    static void onReminder(Context ctx, long alarmTime) {
        if (!Features.enabled(ctx, WatchRouter.P_CALENDAR)) return;
        String[] proj = { CalendarContract.CalendarAlerts._ID, CalendarContract.CalendarAlerts.EVENT_ID,
                          CalendarContract.CalendarAlerts.BEGIN, CalendarContract.CalendarAlerts.END };
        String sel = CalendarContract.CalendarAlerts.ALARM_TIME + "=? AND " + CalendarContract.CalendarAlerts.STATE + "!=" + CalendarContract.CalendarAlerts.STATE_DISMISSED;
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.CalendarAlerts.CONTENT_URI, proj, sel, new String[]{ Long.toString(alarmTime) }, null)) {
            while (c != null && c.moveToNext()) {
                long alertId = c.getLong(0), eventId = c.getLong(1), begin = c.getLong(2), end = c.getLong(3);
                synchronized (CalendarBridge.class) {
                    long now = System.currentTimeMillis();
                    recentAlert.values().removeIf(t -> now - t >= REPEAT_MS);
                    String key = alertId + "/" + begin + "/" + alarmTime;
                    if (recentAlert.containsKey(key)) { Log.i(TAG, "reminder for event " + eventId + " broadcast again: already sent"); continue; }
                    recentAlert.put(key, now);
                }
                sendAlert(ctx, alertId, eventId, begin, end, "reminder fired");
            }
        } catch (SecurityException e) { Log.w(TAG, "reminder: needs calendar permission"); }
    }

    /** calendar-action-ind for one instance (vcs without VALARM), if the event is still there and visible. */
    private static void sendAlert(Context ctx, long alertId, long eventId, long begin, long end, String why) {
        CalendarCodec.Instance in = null;
        for (CalendarCodec.Instance i : instances(ctx, begin, end)) if (i.eventId == eventId && i.begin == begin) { in = i; break; }
        if (in == null) { Log.d(TAG, why + ": hidden/unknown event " + eventId); return; }
        String vcs = CalendarCodec.vcs(in, false, TimeZone.getDefault());   // no VALARM in alerts
        synchronized (CalendarBridge.class) { sentAlerts.put(alertId, eventId); }
        Log.i(TAG, why + ": event " + eventId + " -> watch");
        send(CalendarCodec.actionInd(eventId, (int) alertId, vcs));
    }

    /** Snooze from the watch. Samsung hands it to Samsung Calendar; elsewhere Watch Bridge alerts the watch
     *  again itself after SNOOZE_MS (AOSP Calendar's default snooze). Inexact alarm (no exact-alarm
     *  permission): it can come a little late. The phone's own calendar notification is left alone. */
    static final long SNOOZE_MS = 5 * 60_000L;
    private static final String EXTRA_ALERT = "alert", EXTRA_EVENT = "event", EXTRA_BEGIN = "begin", EXTRA_END = "end";

    private static void snooze(Context ctx, long eventId, int notifyId) {
        long begin, end;
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.CalendarAlerts.CONTENT_URI,
                new String[]{ CalendarContract.CalendarAlerts.BEGIN, CalendarContract.CalendarAlerts.END },
                CalendarContract.CalendarAlerts._ID + "=?", new String[]{ Integer.toString(notifyId) }, null)) {
            if (c == null || !c.moveToFirst()) { Log.i(TAG, "watch snoozed event " + eventId + ": alert " + notifyId + " is gone"); return; }
            begin = c.getLong(0); end = c.getLong(1);
        } catch (Exception e) { Log.w(TAG, "snooze: " + e); return; }
        Intent i = new Intent(ctx, SnoozeReceiver.class).putExtra(EXTRA_ALERT, (long) notifyId).putExtra(EXTRA_EVENT, eventId)
            .putExtra(EXTRA_BEGIN, begin).putExtra(EXTRA_END, end);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, notifyId, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am == null) return;
        am.setWindow(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + SNOOZE_MS, 60_000L, pi);
        Log.i(TAG, "watch snoozed event " + eventId + ": alerting the watch again in " + SNOOZE_MS / 60_000 + " min");
    }

    /** The snooze ran out: alert the watch again, unless the alert was dismissed on the phone meanwhile. */
    static void onSnoozeOver(Context ctx, long alertId, long eventId, long begin, long end) {
        if (!Features.enabled(ctx, WatchRouter.P_CALENDAR)) return;
        try (Cursor c = ctx.getContentResolver().query(CalendarContract.CalendarAlerts.CONTENT_URI, new String[]{ CalendarContract.CalendarAlerts.STATE },
                CalendarContract.CalendarAlerts._ID + "=?", new String[]{ Long.toString(alertId) }, null)) {
            if (c != null && c.moveToFirst() && c.getInt(0) == CalendarContract.CalendarAlerts.STATE_DISMISSED) {
                Log.i(TAG, "snooze over: event " + eventId + " was dismissed on the phone"); return;
            }
            sendAlert(ctx, alertId, eventId, begin, end, "snooze over");
        } catch (SecurityException e) { Log.w(TAG, "snooze over: needs calendar permission"); }
    }

    /** The watch dismissed the alert: mark it dismissed so the phone stops alerting too. Or snoozed it. */
    static void alertAction(Context ctx, long eventId, int notifyId, boolean dismiss) {
        synchronized (CalendarBridge.class) { sentAlerts.remove((long) notifyId); }
        if (!dismiss) { snooze(ctx, eventId, notifyId); return; }
        try {
            ContentValues v = new ContentValues();
            v.put(CalendarContract.CalendarAlerts.STATE, CalendarContract.CalendarAlerts.STATE_DISMISSED);
            int n = ctx.getContentResolver().update(CalendarContract.CalendarAlerts.CONTENT_URI, v,
                CalendarContract.CalendarAlerts._ID + "=?", new String[]{ Integer.toString(notifyId) });
            Log.i(TAG, "watch dismissed event " + eventId + " (alert " + notifyId + "): " + n + " row(s)");
        } catch (Exception e) { Log.w(TAG, "dismiss alert: " + e); }
    }

    /** An alert we sent was dismissed on the phone: tell the watch (calendar-actionupdate-ind, no id). */
    private static void checkAlertsHandledOnPhone() {
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        List<Long> ids; synchronized (CalendarBridge.class) { if (sentAlerts.isEmpty()) return; ids = new ArrayList<>(sentAlerts.keySet()); }
        boolean handled = false;
        for (long id : ids) {
            try (Cursor c = ctx.getContentResolver().query(CalendarContract.CalendarAlerts.CONTENT_URI, new String[]{ CalendarContract.CalendarAlerts.STATE },
                    CalendarContract.CalendarAlerts._ID + "=?", new String[]{ Long.toString(id) }, null)) {
                if (c == null || !c.moveToFirst() || c.getInt(0) == CalendarContract.CalendarAlerts.STATE_DISMISSED) {
                    synchronized (CalendarBridge.class) { sentAlerts.remove(id); } handled = true;
                }
            } catch (Exception ignored) {}
        }
        if (handled) send(CalendarCodec.actionUpdateInd());
    }

    /** Manifest receiver for android.intent.action.EVENT_REMINDER (exempt from implicit-broadcast limits). */
    public static final class ReminderReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent i) {
            long t = i.getLongExtra(CalendarContract.CalendarAlerts.ALARM_TIME, -1);
            if (t < 0 && i.getData() != null) try { t = Long.parseLong(i.getData().getLastPathSegment()); } catch (Exception ignored) {}
            if (t < 0) return;
            final long at = t; PendingResult pr = goAsync();
            new Thread(() -> { try { onReminder(ctx.getApplicationContext(), at); } finally { pr.finish(); } }).start();
        }
    }

    /** Our own alarm for a snoozed alert (not exported). */
    public static final class SnoozeReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent i) {
            long alert = i.getLongExtra(EXTRA_ALERT, -1), event = i.getLongExtra(EXTRA_EVENT, -1);
            long begin = i.getLongExtra(EXTRA_BEGIN, -1), end = i.getLongExtra(EXTRA_END, -1);
            if (alert < 0 || event < 0) return;
            PendingResult pr = goAsync();
            new Thread(() -> { try { onSnoozeOver(ctx.getApplicationContext(), alert, event, begin, end); } finally { pr.finish(); } }).start();
        }
    }
}
