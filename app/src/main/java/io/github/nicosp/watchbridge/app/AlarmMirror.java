package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.content.Context;
import android.media.AudioManager;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import io.github.nicosp.watchbridge.services.AlarmCodec;

import java.util.Locale;

/**
 * Mirrors the phone's RINGING alarm to the watch (docs/services/alarm/ALARM.md). While an alarm
 * rings, the clock app shows a notification (start), removed when it stops. The clock apps we
 * know have a rule each (see isAlarm): the Xiaomi and ColorOS clocks set no category, and
 * Samsung's snoozed alarm has the alarm category too; any other app needs CATEGORY_ALARM.
 * Snooze/dismiss press that notification's own buttons. Enable/disable from the watch can't be
 * applied (no public Android API).
 */
final class AlarmMirror {
    private static final String TAG = "AlarmMirror";
    private static StatusBarNotification ringingSbn;
    private static AlarmCodec.Ringing ringing;
    private static int savedAlarmVolume = -1;
    private AlarmMirror() {}

    // The clock apps we know (docs/services/alarm/ALARM.md has how each posts its notifications).
    /** Google Clock (Pixel, Motorola, Nokia, ...; checked on Android 17 with the real Watch3, FINDINGS §71). */
    static final String GOOGLE_CLOCK = "com.google.android.deskclock";
    /** AOSP DeskClock, and the Xiaomi Clock, which has the same package name. */
    static final String DESKCLOCK = "com.android.deskclock";
    /** The Xiaomi Clock's channel for the ringing alarm (its "upcoming" one shares it; "snoozed" has its own). */
    static final String XIAOMI_ALARM_CHANNEL = "channel_id_deskclock_alarm";
    /** Samsung Clock (from its 12.6.50.51 APK). */
    static final String SAMSUNG_CLOCK = "com.sec.android.app.clockpackage";
    /** Samsung Clock's channel for the ringing alarm (a ringing timer uses it too, without a category). */
    static final String SAMSUNG_ALARM_CHANNEL = "notification_channel_firing_alarm_and_timer_in_dex";
    /** The ColorOS Clock (Oppo, Realme; from its 16.19.4 APK). */
    static final String COLOROS_CLOCK = "com.coloros.alarmclock";
    /** Its one channel: ringing, snoozed, live-update and other notifications all use it. */
    static final String COLOROS_ALARM_CHANNEL = "com.oplus.alarmclock.channel";

    /**
     * Whether a notification is a phone alarm that is ringing now. Every rule needs the notification
     * pinned: any of ONGOING_EVENT, NO_CLEAR and FOREGROUND_SERVICE (since Android 14 a
     * foreground-service notification may lack ONGOING_EVENT; Google Clock on Android 17 posts
     * NO_CLEAR|FOREGROUND_SERVICE only). Then, by package:
     * <ul>
     * <li>{@link #GOOGLE_CLOCK}: category CATEGORY_ALARM.</li>
     * <li>{@link #DESKCLOCK}: AOSP's ringing alarm has CATEGORY_ALARM (its upcoming, snoozed and missed
     *     ones have CATEGORY_EVENT). The Xiaomi Clock sets no category: its ringing alarm is on
     *     {@link #XIAOMI_ALARM_CHANNEL} with a full-screen intent (buttons Stop, Snooze); its "upcoming
     *     alarm" on that channel is neither pinned nor full-screen.</li>
     * <li>{@link #SAMSUNG_CLOCK}: CATEGORY_ALARM on {@link #SAMSUNG_ALARM_CHANNEL}. The channel matters:
     *     its snoozed alarm is pinned with CATEGORY_ALARM too, on its own channel, and so is a
     *     notification during emergency callback mode.</li>
     * <li>{@link #COLOROS_CLOCK}: no category and no full-screen intent (it opens its alarm screen
     *     itself); on {@link #COLOROS_ALARM_CHANNEL}, posted by its alarm service in the foreground
     *     (FLAG_FOREGROUND_SERVICE; buttons Snooze, Stop). Its other notifications on that channel, the
     *     snoozed one and a "live update" copy of the ringing one included, are posted with notify(),
     *     so they lack the flag.</li>
     * <li>Any other app: CATEGORY_ALARM, which is how Android marks a ringing alarm.</li>
     * </ul>
     */
    static boolean isAlarm(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        int pinned = Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR | Notification.FLAG_FOREGROUND_SERVICE;
        if (n == null || (n.flags & pinned) == 0) return false;
        boolean alarmCategory = Notification.CATEGORY_ALARM.equals(n.category);
        String channel = n.getChannelId();
        switch (sbn.getPackageName()) {
            case GOOGLE_CLOCK: return alarmCategory;
            case DESKCLOCK: return alarmCategory
                    || (n.category == null && XIAOMI_ALARM_CHANNEL.equals(channel) && n.fullScreenIntent != null);
            case SAMSUNG_CLOCK: return alarmCategory && SAMSUNG_ALARM_CHANNEL.equals(channel);
            case COLOROS_CLOCK: return n.category == null && COLOROS_ALARM_CHANNEL.equals(channel)
                    && (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
            default: return alarmCategory;
        }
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
        if (isNew) { Log.i(TAG, "phone alarm ringing" + (r.snoozeAllowed ? " (snooze offered)" : "") + ": telling the watch"); push(AlarmCodec.alertOn(r)); }
    }

    static synchronized void onRemoved(StatusBarNotification sbn) {
        if (ringing == null || !sbn.getKey().equals(ringingSbn.getKey())) return;
        int id = ringing.id; ringing = null; ringingSbn = null;
        restoreVolume(WatchService.appContext());
        Log.i(TAG, "phone alarm stopped: telling the watch");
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

    /** Any clock-like app (package name contains "clock"): only for logging ({@link #describe}), not for detecting alarms. */
    static boolean fromClockApp(StatusBarNotification sbn) {
        return sbn.getPackageName().toLowerCase(Locale.ROOT).contains("clock");
    }

    /** Logs a clock app's notification without its text: category, flags, channel, full-screen
     *  intent and button labels, so a report shows how a clock we don't recognise posts its alarm. */
    static void describe(StatusBarNotification sbn, String event) {
        Notification n = sbn.getNotification();
        if (n == null) return;
        StringBuilder b = new StringBuilder();
        if (n.actions != null) for (Notification.Action a : n.actions) {
            if (b.length() > 0) b.append(", ");
            b.append(a.title == null ? "?" : a.title.toString().replaceAll("\\s+", " "));
        }
        Log.i(TAG, "clock notification " + event + ": " + sbn.getPackageName() + " id " + sbn.getId()
                + " category " + n.category + " flags 0x" + Integer.toHexString(n.flags)
                + " channel " + n.getChannelId() + " full-screen " + (n.fullScreenIntent != null)
                + " ongoing " + sbn.isOngoing() + " alarm " + isAlarm(sbn) + " buttons [" + b + "]");
    }

    private static Notification.Action find(Notification n, String word) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions)
            if (a.title != null && a.title.toString().toLowerCase(Locale.ROOT).contains(word)) return a;
        return null;
    }
    private static void push(byte[] msg) {
        ServiceChannel ch = WatchService.alarmChannel();
        if (ch == null) { Log.i(TAG, "alarm service not open yet: the watch gets the state when it opens it"); return; }
        try { ch.send(msg); } catch (Exception e) { Log.w(TAG, "push: " + e); }
    }
}
