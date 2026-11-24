package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

/** Small user-facing notices (file received, transfer finished). */
final class Notify {
    private static final String CH = "transfers"; private static int id = 1000;
    private Notify() {}
    static void post(Context ctx, String title, String text) { post(ctx, title, text, null); }
    /** tap: what tapping the notice opens, or null. */
    static void post(Context ctx, String title, String text, android.app.PendingIntent tap) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class); if (nm == null) return;
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(new NotificationChannel(CH, "Transfers with the watch", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).setContentIntent(tap).build();
        try { nm.notify(id++, n); } catch (SecurityException ignored) {}   // notifications not allowed
    }
}
