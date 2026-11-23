package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.content.Context;
import android.media.AudioManager;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import io.github.nicosp.watchbridge.services.AlarmCodec;

/**
 * Mirrors the phone's RINGING alarm to the watch (services/alarm/ALARM.md). Works
 * with any clock app: while an alarm rings it posts a CATEGORY_ALARM notification
 * (start), removed when it stops. Snooze/dismiss press that notification's own
 * buttons. Enable/disable from the watch can't be applied (no public Android API).
 */
final class AlarmMirror {
    private static final String TAG = "AlarmMirror";
    private static StatusBarNotification ringingSbn;
    private static AlarmCodec.Ringing ringing;
    private static int savedAlarmVolume = -1;
    private AlarmMirror() {}

    static boolean isAlarm(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        return n != null && Notification.CATEGORY_ALARM.equals(n.category) && (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
    }

    static synchronized void onPosted(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        AlarmCodec.Ringing r = new AlarmCodec.Ringing();
        r.id = sbn.getKey().hashCode() & 0x7FFFFFFF;
        CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE), text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
        r.name = title != null ? title.toString() : (text != null ? text.toString() : null);
        r.hhmm = AlarmCodec.hhmm(sbn.getPostTime()); r.alertTimeMs = sbn.getPostTime(); r.nowMs = System.currentTimeMillis();
        r.snoozeAllowed = find(n, "snooze") != null;
        boolean isNew = ringing == null || ringing.id != r.id;
        ringingSbn = sbn; ringing = r;
        if (isNew) push(AlarmCodec.alertOn(r));
    }

    static synchronized void onRemoved(StatusBarNotification sbn) {
        if (ringing == null || !sbn.getKey().equals(ringingSbn.getKey())) return;
        int id = ringing.id; ringing = null; ringingSbn = null;
        restoreVolume(WatchService.appContext());
        push(AlarmCodec.alertOff(id));
    }

    static synchronized AlarmCodec.Ringing current() {
        if (ringing != null) ringing.nowMs = System.currentTimeMillis();
        return ringing;
    }

    static synchronized void action(Context ctx, int id, String action) {
        if (ringing == null || ringing.id != id) { Log.i(TAG, "action " + action + " for alarm " + id + " which is not ringing"); return; }
        Notification n = ringingSbn.getNotification();
        Notification.Action a = null;
        if (AlarmCodec.A_SNOOZE.equals(action) || AlarmCodec.A_SNOOZE_SMART.equals(action)) a = find(n, "snooze");
        else if (AlarmCodec.A_DISMISS.equals(action) || AlarmCodec.A_DISMISS_SMART.equals(action)) {
            a = find(n, "dismiss"); if (a == null) a = find(n, "stop"); if (a == null) a = find(n, "turn off");
        } else { Log.w(TAG, "'" + action + "' from the watch can't be applied: Android has no public API to toggle alarms"); return; }
        if (a == null) { Log.w(TAG, "clock notification has no button for " + action); return; }
        try { a.actionIntent.send(); Log.i(TAG, action + " from watch"); } catch (Exception e) { Log.w(TAG, action + ": " + e); }
    }

    /** Best effort: there is no API to mute another app's alarm, so lower the alarm stream. */
    static synchronized void mute(Context ctx) {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am == null || ringing == null) return;
        if (savedAlarmVolume < 0) savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
        am.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0);
        Log.i(TAG, "muted phone alarm from watch");
    }
    private static void restoreVolume(Context ctx) {
        if (ctx == null || savedAlarmVolume < 0) return;
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null) am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0);
        savedAlarmVolume = -1;
    }

    private static Notification.Action find(Notification n, String word) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions)
            if (a.title != null && a.title.toString().toLowerCase(java.util.Locale.ROOT).contains(word)) return a;
        return null;
    }
    private static void push(byte[] msg) {
        ServiceChannel ch = WatchService.alarmChannel();
        if (ch == null) return;                                      // the watch replays state at its handshake
        try { ch.send(msg); } catch (Exception e) { Log.w(TAG, "push: " + e); }
    }
}
