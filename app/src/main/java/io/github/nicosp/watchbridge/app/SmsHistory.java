package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.ContactsContract;
import android.provider.Telephony;
import android.util.Log;

import io.github.nicosp.watchbridge.services.MessagesCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Message history on the watch" (off by default; GitHub build only: Google Play allows READ_SMS
 * outside the default SMS app only with an approved permissions declaration, under its "connected
 * device companion" exception, not filed yet): the phone's texts in the watch's Messages app, as Samsung's
 * phone does on Samsung phones (docs/services/MESSAGES.md §3.1-3.2).
 * <ul>
 *   <li>The watch attaches: the texts (received and sent) of the last {@link #DAYS} days, at most
 *       {@link #MAX} of the latest, or only those newer than what the watch acknowledged before.</li>
 *   <li>While connected, new texts as the phone stores them (3 s after a change, as Samsung).</li>
 * </ul>
 * All go as "already seen" (acquainted): the watch stores them without alerting, as a new text
 * already alerts through its notification. The watch ignores a text it already has (by itemId).
 * Read and deleted texts: the phone tells the watch which of the texts it has were read or deleted
 * on the phone; a text read on the watch is marked read through the SMS app's notification
 * (SmsReadMarker); one deleted on the watch stays on the phone.
 */
final class SmsHistory {
    private static final String TAG = "SmsHistory", PREF = "messages", LAST = "history_last_id",
        RESENT = "history_resent_with_start";   // sent again with the history window's start (see ready)
    static final int DAYS = 30, MAX = 300;
    private static final long SETTLE_MS = 3000;                       // SATelephonyChangedService: let the SMS app store it
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "sms-history"));
    /** Our sendId -> the highest text id in that message; the watch's ack moves LAST forward. */
    private static final Map<Long, Long> pending = new ConcurrentHashMap<>();
    private static volatile long queuedUpTo;                          // highest id sent this connection
    private static volatile boolean attached;
    private static HandlerThread obsThread; private static Handler obsHandler; private static ContentObserver observer; private static Context obsCtx;
    private SmsHistory() {}

    /** This build asks for READ_SMS (the Google Play build doesn't). */
    static boolean declared(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_PERMISSIONS);
            if (pi.requestedPermissions != null) for (String p : pi.requestedPermissions) if (Manifest.permission.READ_SMS.equals(p)) return true;
        } catch (Exception ignored) {}
        return false;
    }
    static boolean permitted(Context c) { return c.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED; }
    static boolean on(Context c) { return Features.messageHistory(c) && permitted(c); }
    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    /** The oldest text sent. */
    static long since() { return System.currentTimeMillis() - DAYS * 24L * 3600_000L; }

    /** The watch has none of the texts: forget which ones it was sent. */
    private static void startOver(Context c) {
        p(c).edit().remove(LAST).remove(SYNCED_PREF).putBoolean(RESENT, true).apply();
        queuedUpTo = 0;
        synchronized (SYNCED) { SYNCED.clear(); }
    }
    /** The watch was reset and set up again. */
    static void watchReset(Context c) {
        startOver(c);
        if (attached && on(c)) turnedOn(c);
    }
    /** Switched on: send the history again from the start, now if the watch is connected. */
    static void turnedOn(Context c) {
        startOver(c);
        if (!attached) return;
        // The watch drops texts older than the InitialSyncTimeInd of the handshake, which was sent while
        // history was off: move it back first (Samsung sends it only on attach; untested whether the watch
        // takes it mid-session; reconnecting sends it anyway).
        Context app = c.getApplicationContext();
        WORK.execute(() -> {                                             // same worker as the texts, so it goes first
            ServiceChannel ch = WatchService.messagesChannel();
            if (ch != null) ch.send(MessagesCodec.initialSyncTime(initialSyncTime(app)));
        });
        ready(c);
    }

    /** The InitialSyncTimeInd to send: the first attach, or the start of the history window when on. */
    static long initialSyncTime(Context c) {
        long t = SmsBridge.initialSyncTime(c);
        return on(c) ? Math.min(t, since()) : t;
    }
    static void turnedOff() { stopObserver(); }

    /** The watch's Messages app attached and has our handshake. */
    static void ready(Context ctx) {
        Context c = ctx.getApplicationContext();
        attached = true;
        if (!on(c)) return;
        if (!p(c).getBoolean(RESENT, false)) {
            // Up to 0.0.4 the handshake's InitialSyncTimeInd was the first attach, so the watch dropped
            // older texts though it acknowledged them: send them all once more (it ignores those it has)
            p(c).edit().remove(LAST).remove(SYNCED_PREF).putBoolean(RESENT, true).apply();
            synchronized (SYNCED) { SYNCED.clear(); }
        }
        queuedUpTo = p(c).getLong(LAST, 0);
        loadSynced(c);
        startObserver(c);
        WORK.execute(() -> { push(c, MessagesCodec.REASON_ATTACH); reconcile(c); });
    }
    static void disconnected() { attached = false; pending.clear(); stopObserver(); }

    /** The watch acknowledged one of our messages. */
    static void acked(Context c, long sendId) {
        Long upTo = pending.remove(sendId);
        if (upTo == null) return;
        SharedPreferences p = p(c);
        if (upTo > p.getLong(LAST, 0)) p.edit().putLong(LAST, upTo).apply();
    }

    private static void push(Context c, int reason) {
        if (!attached || !on(c)) return;
        ServiceChannel ch = WatchService.messagesChannel();
        if (ch == null) return;
        List<MessagesCodec.Sms> texts;
        try { texts = read(c, queuedUpTo); }
        catch (Exception e) { Log.w(TAG, "reading texts: " + e); return; }
        if (texts.isEmpty()) return;
        List<List<MessagesCodec.Sms>> parts = MessagesCodec.split(texts, true, reason);
        queuedUpTo = texts.get(texts.size() - 1).id;
        Log.i(TAG, "sending " + texts.size() + " text(s) to the watch in " + parts.size() + " message(s)"
            + (reason == MessagesCodec.REASON_ATTACH ? " (on connecting)" : ""));
        for (List<MessagesCodec.Sms> part : parts) {
            long sendId = System.nanoTime();
            pending.put(sendId, part.get(part.size() - 1).id);
            ch.send(MessagesCodec.alert(part, true, reason, sendId));
        }
        synchronized (SYNCED) { for (MessagesCodec.Sms m : texts) SYNCED.put(m.id, m.read); saveSynced(c); }
    }

    // ------------------------------------------------------------------ read and deleted

    /** The texts the watch was sent: id -> read. Kept to tell the watch when one is read or deleted on the phone. */
    private static final TreeMap<Long, Boolean> SYNCED = new TreeMap<>();
    private static final String SYNCED_PREF = "history_synced";
    private static void loadSynced(Context c) {
        synchronized (SYNCED) {
            SYNCED.clear();
            for (String e : p(c).getStringSet(SYNCED_PREF, Collections.emptySet())) {
                int k = e.indexOf(':');
                try { SYNCED.put(Long.parseLong(e.substring(0, k)), e.endsWith(":1")); } catch (Exception ignored) {}
            }
        }
    }
    /** Keeps the newest 2 x MAX (the oldest leave the watch's window anyway). Call holding SYNCED. */
    private static void saveSynced(Context c) {
        while (SYNCED.size() > 2 * MAX) SYNCED.remove(SYNCED.firstKey());
        Set<String> out = new HashSet<>();
        for (Map.Entry<Long, Boolean> e : SYNCED.entrySet()) out.add(e.getKey() + (e.getValue() ? ":1" : ":0"));
        p(c).edit().putStringSet(SYNCED_PREF, out).apply();
    }

    /** Texts the watch has that were read or deleted on the phone since: tell the watch. */
    private static void reconcile(Context c) {
        if (!attached || !on(c)) return;
        ServiceChannel ch = WatchService.messagesChannel();
        if (ch == null) return;
        Map<Long, Boolean> known;
        synchronized (SYNCED) { known = new HashMap<>(SYNCED); }
        if (known.isEmpty()) return;
        Map<Long, Boolean> now = new HashMap<>();
        StringBuilder in = new StringBuilder();
        for (Long id : known.keySet()) in.append(in.length() == 0 ? "" : ",").append(id);
        try (Cursor q = c.getContentResolver().query(Telephony.Sms.CONTENT_URI, new String[]{ Telephony.Sms._ID, Telephony.Sms.READ },
                Telephony.Sms._ID + " IN (" + in + ")", null, null)) {
            if (q == null) { Log.w(TAG, "the phone's texts did not answer: nothing is taken as deleted"); return; }
            while (q.moveToNext()) now.put(q.getLong(0), q.getInt(1) == 1);
        } catch (Exception e) { Log.w(TAG, "checking texts: " + e); return; }
        SyncDiff.Texts d = SyncDiff.texts(known, now);
        List<Long> gone = d.gone, read = d.read;
        if (!read.isEmpty()) {
            Log.i(TAG, read.size() + " text(s) read on the phone: telling the watch");
            ch.send(MessagesCodec.checked(read, SmsBridge.features.contains("supportReadAndDeleteAck") ? System.nanoTime() : -1));
        }
        if (!gone.isEmpty()) {
            Log.i(TAG, gone.size() + " text(s) deleted on the phone: telling the watch");
            ch.send(MessagesCodec.deleted(gone));
        }
        if (read.isEmpty() && gone.isEmpty()) return;
        synchronized (SYNCED) { for (Long id : read) SYNCED.put(id, true); for (Long id : gone) SYNCED.remove(id); saveSynced(c); }
    }

    /** Read on the watch. Only the default SMS app may mark texts read, so press "Mark as read" on its notification. */
    static void readOnWatch(Context ctx, List<Long> ids) {
        Context c = ctx.getApplicationContext();
        if (!on(c) || ids.isEmpty()) return;
        WORK.execute(() -> {
            synchronized (SYNCED) { for (Long id : ids) if (SYNCED.containsKey(id)) SYNCED.put(id, true); saveSynced(c); }
            Set<String> addresses = new HashSet<>();
            StringBuilder in = new StringBuilder();
            for (Long id : ids) in.append(in.length() == 0 ? "" : ",").append(id);
            try (Cursor q = c.getContentResolver().query(Telephony.Sms.CONTENT_URI, new String[]{ Telephony.Sms.ADDRESS },
                    Telephony.Sms._ID + " IN (" + in + ") AND " + Telephony.Sms.READ + "=0", null, null)) {
                while (q != null && q.moveToNext()) if (q.getString(0) != null) addresses.add(q.getString(0));
            } catch (Exception e) { Log.w(TAG, "read on watch: " + e); return; }
            for (String a : addresses) SmsReadMarker.markRead(c, a, contactName(c, a));
        });
    }
    /** Deleted on the watch: the phone's copy stays (only the default SMS app may delete texts). */
    static void deletedOnWatch(Context ctx, List<Long> ids) {
        Context c = ctx.getApplicationContext();
        if (ids.isEmpty()) return;
        Log.i(TAG, ids.size() + " text(s) deleted on the watch; they stay on the phone (only the default SMS app can delete texts)");
        synchronized (SYNCED) { for (Long id : ids) SYNCED.remove(id); saveSynced(c); }
    }

    /** Received and sent texts newer than afterId and within DAYS, the latest MAX, oldest first. */
    static List<MessagesCodec.Sms> read(Context c, long afterId) {
        ContentResolver cr = c.getContentResolver();
        List<MessagesCodec.Sms> out = new ArrayList<>();
        String sel = Telephony.Sms._ID + ">? AND " + Telephony.Sms.DATE + ">=? AND (" + Telephony.Sms.TYPE + "=" + Telephony.Sms.MESSAGE_TYPE_INBOX
            + " OR " + Telephony.Sms.TYPE + "=" + Telephony.Sms.MESSAGE_TYPE_SENT + ")";
        String[] cols = { Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.PROTOCOL,
            Telephony.Sms.READ, Telephony.Sms.ADDRESS, Telephony.Sms.BODY };
        try (Cursor q = cr.query(Telephony.Sms.CONTENT_URI, cols, sel, new String[]{ String.valueOf(afterId), String.valueOf(since()) },
                Telephony.Sms.DATE + " DESC LIMIT " + MAX)) {
            Map<String, String> names = new HashMap<>();
            while (q != null && q.moveToNext()) {
                MessagesCodec.Sms m = new MessagesCodec.Sms();
                m.id = q.getLong(0); m.threadId = q.getLong(1); m.date = q.getLong(2); m.type = q.getInt(3); m.protocol = q.getInt(4);
                m.read = q.getInt(5) == 1 || m.type == Telephony.Sms.MESSAGE_TYPE_SENT; m.address = q.getString(6); m.body = q.getString(7);
                if (m.address != null) m.contactName = names.computeIfAbsent(m.address, a -> contactName(c, a));
                out.add(m);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(a.id, b.id));    // in the order the phone stored them
        return out;
    }
    private static String contactName(Context c, String number) {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return "";
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor q = c.getContentResolver().query(u, new String[]{ ContactsContract.PhoneLookup.DISPLAY_NAME }, null, null, null)) {
            return q != null && q.moveToFirst() ? q.getString(0) : "";
        } catch (Exception e) { return ""; }
    }

    private static synchronized void startObserver(Context c) {
        if (observer != null) return;
        if (obsHandler == null) { obsThread = new HandlerThread("sms-obs"); obsThread.start(); obsHandler = new Handler(obsThread.getLooper()); }
        Runnable run = () -> WORK.execute(() -> { push(c, MessagesCodec.REASON_DATA_CHANGED); reconcile(c); });
        observer = new ContentObserver(obsHandler) { @Override public void onChange(boolean self) { obsHandler.removeCallbacks(run); obsHandler.postDelayed(run, SETTLE_MS); } };
        try { c.getContentResolver().registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer); obsCtx = c; }
        catch (SecurityException e) { Log.w(TAG, "observer: " + e.getMessage()); observer = null; }
    }
    private static synchronized void stopObserver() {
        if (observer == null) return;
        try { obsCtx.getContentResolver().unregisterContentObserver(observer); } catch (Exception ignored) {}
        observer = null;
    }
}
