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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Message history on the watch" (off by default; GitHub build only: Google Play allows READ_SMS
 * outside the default SMS app only with an approved permissions declaration, under its "connected
 * device companion" exception, not filed yet): the phone's texts in the watch's Messages app, as Samsung's
 * phone does on Samsung phones (services/messages/MESSAGES.md §3.1-3.2).
 * <ul>
 *   <li>The watch attaches: the texts (received and sent) of the last {@link #DAYS} days, at most
 *       {@link #MAX} of the latest, or only those newer than what the watch acknowledged before.</li>
 *   <li>While connected, new texts as the phone stores them (3 s after a change, as Samsung).</li>
 * </ul>
 * All go as "already seen" (acquainted): the watch stores them without alerting, as a new text
 * already alerts through its notification. The watch ignores a text it already has (by itemId).
 * Read and delete status aren't synced.
 */
final class SmsHistory {
    private static final String TAG = "SmsHistory", PREF = "messages", LAST = "history_last_id";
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

    /** Switched on: send the history again from the start, now if the watch is connected. */
    static void turnedOn(Context c) {
        p(c).edit().remove(LAST).apply();
        queuedUpTo = 0;
        if (attached) ready(c);
    }
    static void turnedOff() { stopObserver(); }

    /** The watch's Messages app attached and has our handshake. */
    static void ready(Context ctx) {
        Context c = ctx.getApplicationContext();
        attached = true;
        if (!on(c)) return;
        queuedUpTo = p(c).getLong(LAST, 0);
        startObserver(c);
        WORK.execute(() -> push(c, MessagesCodec.REASON_ATTACH));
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
        Runnable run = () -> WORK.execute(() -> push(c, MessagesCodec.REASON_DATA_CHANGED));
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
