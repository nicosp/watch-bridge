package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;

import io.github.nicosp.watchbridge.R;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Small user-facing notices (file received, transfer finished). */
final class Notify {
    static final String CH = "transfers"; private static int id = 1000;
    private Notify() {}
    static void post(Context ctx, String title, String text) { post(ctx, title, text, null); }
    /** tap: what tapping the notice opens, or null. */
    static void post(Context ctx, String title, String text, PendingIntent tap) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class); if (nm == null) return;
        ensureChannel(ctx, nm);
        Notification n = new Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(tap).build();
        try { nm.notify(id++, n); } catch (SecurityException ignored) {}   // notifications not allowed
    }

    private static final String ASK_CHANNEL = "watch_asks";
    /**
     * A notice for something the watch asked for just now, on a channel that pops up (heads-up),
     * because the user is waiting for it.
     */
    static void postAsk(Context ctx, String title, String text, PendingIntent tap) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class); if (nm == null) return;
        if (nm.getNotificationChannel(ASK_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(ASK_CHANNEL, ctx.getString(R.string.channel_asks), NotificationManager.IMPORTANCE_HIGH));
        Notification n = new Notification.Builder(ctx, ASK_CHANNEL).setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(tap)
            .setCategory(Notification.CATEGORY_REMINDER).setTimeoutAfter(120_000).build();
        try { nm.notify(id++, n); } catch (SecurityException ignored) {}   // notifications not allowed
    }

    /** The low-importance channel for transfer notices and progress. */
    static void ensureChannel(Context ctx, NotificationManager nm) {
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(new NotificationChannel(CH, ctx.getString(io.github.nicosp.watchbridge.R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW));
    }

    private static final String ALERT_CHANNEL = "watch_compat";
    private static final Set<String> unsupportedShown = ConcurrentHashMap.newKeySet();
    /** Tell the user, once per reason, that this watch can't be served (instead of silent retries). */
    static void watchUnsupported(Context ctx, String addr, String reason) {
        if (!unsupportedShown.add(addr + "|" + reason)) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class); if (nm == null) return;
        if (nm.getNotificationChannel(ALERT_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(ALERT_CHANNEL, ctx.getString(io.github.nicosp.watchbridge.R.string.channel_compat), NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(ctx, ALERT_CHANNEL)
            .setContentTitle(ctx.getString(io.github.nicosp.watchbridge.R.string.unsupported_title))
            .setContentText(reason)
            .setStyle(new Notification.BigTextStyle().bigText(ctx.getString(io.github.nicosp.watchbridge.R.string.unsupported_text, addr, reason)))
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .build();
        try { nm.notify(("unsupported:" + addr).hashCode(), n); } catch (SecurityException ignored) {}   // notifications not allowed
    }
}
