package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.content.Context;
import android.media.AudioManager;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.util.Log;

/**
 * The watch's "silence the ringer" and "clear missed calls" for an app that isn't the phone's
 * dialer. TelecomManager.silenceRinger and cancelMissedCallsNotification need MODIFY_PHONE_STATE,
 * which only system apps and the default dialer get (Samsung's phone app is one). Instead:
 * the ring stream is muted while the call rings and unmuted as soon as the call is answered or
 * ends (CallMonitor); muting the ringer needs Do Not Disturb access, which Android gives apps
 * with notification access. Missed calls: the dialer's missed-call notification is dismissed
 * through Watch Bridge's notification access.
 */
final class RingerMute {
    private static final String TAG = "RingerMute";
    private static final String PREFS = "calls", MUTED = "ring_muted_by_watch";
    private RingerMute() {}

    /** Silences the ringing call. */
    static void silence(Context ctx) {
        try { ctx.getSystemService(TelecomManager.class).silenceRinger(); Log.i(TAG, "ringer silenced from the watch"); return; }
        catch (SecurityException e) { /* expected: not the dialer */ }
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am.isStreamMute(AudioManager.STREAM_RING)) { Log.i(TAG, "silence from the watch: the ring is already muted"); return; }
        try {
            am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0);
            // saved before anything else can happen: the ring must come back even if the app is stopped
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(MUTED, true).commit();
            Log.i(TAG, "ringer muted from the watch until the call is answered or ends");
        } catch (SecurityException e) {
            Log.w(TAG, "silence from the watch: Android refused to mute the ring (Do Not Disturb access, which comes with notification access): " + e.getMessage());
        }
    }

    /** The call was answered or ended: give the ring its volume back if the watch muted it. */
    static void restore(Context ctx) {
        if (!ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(MUTED, false)) return;
        try {
            ctx.getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0);
            Log.i(TAG, "ring volume restored");
        } catch (SecurityException e) { Log.w(TAG, "restoring the ring volume: " + e.getMessage()); }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(MUTED).apply();
    }

    /** Dismisses the dialer's (or Telecom's) missed-call notifications. */
    static void clearMissedCalls(Context ctx) {
        TelecomManager tm = ctx.getSystemService(TelecomManager.class);
        try { tm.cancelMissedCallsNotification(); Log.i(TAG, "missed calls cleared from the watch"); return; }
        catch (SecurityException e) { /* expected: not the dialer */ }
        PhoneNotificationListener l = PhoneNotificationListener.instance();
        if (l == null) { Log.i(TAG, "clear missed calls from the watch: no notification access"); return; }
        String dialer = tm.getDefaultDialerPackage();
        int n = 0;
        try {
            for (StatusBarNotification sbn : l.getActiveNotifications()) {
                if (!isMissedCall(sbn, dialer)) continue;
                l.cancelNotification(sbn.getKey()); n++;
            }
        } catch (Exception e) { Log.w(TAG, "clear missed calls: " + e); return; }
        Log.i(TAG, "clear missed calls from the watch: " + n + " notification(s) dismissed");
    }

    /** A missed-call notification: category missed_call, from the dialer or Telecom, not ongoing. */
    static boolean isMissedCall(StatusBarNotification sbn, String dialer) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        return Notification.CATEGORY_MISSED_CALL.equals(n.category) && !sbn.isOngoing()
            && (pkg.equals(dialer) || pkg.equals("com.android.server.telecom"));
    }
}
