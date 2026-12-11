package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.telecom.TelecomManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.FmpCodec;

/** Find my phone: loud alarm-stream ring + "Found it" notification (Samsung plugin
 *  behaviour). Tapping "Found it" stops and tells the watch (fmp-founddevice-req). */
public final class FindPhoneRinger {
    private static final String TAG = "FindPhone", CH = "watchbridge.findphone";
    private static final int NOTI_ID = 4242;
    private static final long DEFAULT_MS = 60_000, MAX_MS = 5 * 60_000;
    private static Ringtone ringtone;
    private static int savedVolume = -1;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private FindPhoneRinger() {}

    /** @return false if the phone can't ring now (in a call), as Samsung replies result 1. */
    public static synchronized boolean start(Context ctx, String time) {
        try {
            TelecomManager tm = ctx.getSystemService(TelecomManager.class);
            if (tm != null && tm.isInCall()) { Log.i(TAG, "in a call; not ringing"); return false; }
        } catch (SecurityException ignored) {}
        stopSound(ctx);
        Uri uri = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM);
        if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
        ringtone = RingtoneManager.getRingtone(ctx, uri);
        if (ringtone == null) return false;
        ringtone.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        ringtone.setLooping(true);
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null) {
            savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        }
        ringtone.play();
        showNotification(ctx);
        long ms = DEFAULT_MS;
        try { if (time != null && Integer.parseInt(time.trim()) > 0) ms = Math.min(MAX_MS, Integer.parseInt(time.trim()) * 1000L); } catch (NumberFormatException ignored) {}
        main.removeCallbacksAndMessages(null);
        main.postDelayed(() -> { Log.i(TAG, "ring time over"); stop(ctx, false); }, ms);
        Log.i(TAG, "ringing for " + ms + " ms");
        return true;
    }

    /** @param foundOnPhone true when the user tapped "Found it": tell the watch. */
    public static synchronized void stop(Context ctx, boolean foundOnPhone) {
        if (ringtone != null) Log.i(TAG, foundOnPhone ? "stopped: found on the phone" : "stopped");
        main.removeCallbacksAndMessages(null);
        stopSound(ctx);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTI_ID);
        if (foundOnPhone) {
            ServiceChannel ch = WatchService.fmpChannel();
            if (ch != null) try { ch.send(FmpCodec.foundDeviceRequest()); } catch (Exception e) { Log.w(TAG, "found-device: " + e); }
        }
    }

    private static void stopSound(Context ctx) {
        if (ringtone != null) { try { ringtone.stop(); } catch (Exception ignored) {} ringtone = null; }
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null && savedVolume >= 0) { am.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0); savedVolume = -1; }
    }

    private static void showNotification(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, ctx.getString(io.github.nicosp.watchbridge.R.string.fmp_channel), NotificationManager.IMPORTANCE_HIGH));
        PendingIntent found = PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, FoundItReceiver.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(ctx, CH)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(ctx.getString(io.github.nicosp.watchbridge.R.string.fmp_title))
                .setContentText(ctx.getString(io.github.nicosp.watchbridge.R.string.fmp_text))
                .setContentIntent(found).setDeleteIntent(found).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, ctx.getString(io.github.nicosp.watchbridge.R.string.fmp_found_it), found).build())
                .build();
        nm.notify(NOTI_ID, n);
    }

    /** "Found it" / swipe-away. */
    public static final class FoundItReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent i) { stop(ctx, true); }
    }
}
