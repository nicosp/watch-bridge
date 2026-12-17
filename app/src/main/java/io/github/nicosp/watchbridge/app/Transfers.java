package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import io.github.nicosp.watchbridge.R;

/**
 * The file transfer under way in each direction, shown as a progress notification and on the main
 * screen. SAFT moves one file at a time per direction (docs/services/filetransfer/SAFT-WIRE.md).
 */
final class Transfers {
    private Transfers() {}

    /** One transfer. index and count are 0 when the file isn't part of a numbered batch. */
    static final class Now {
        final boolean toWatch; final String name; final int index, count; final long total; volatile long bytes;
        Now(boolean toWatch, String name, int index, int count, long total) {
            this.toWatch = toWatch; this.name = name; this.index = index; this.count = count; this.total = total;
        }
        int percent() { return total <= 0 ? 0 : (int) Math.min(100, 100 * bytes / total); }
    }

    private static volatile Now out, in;
    private static final int ID_OUT = 990, ID_IN = 991;
    private static final long MIN_GAP_MS = 500;
    private static long lastOut, lastIn;

    static Now toWatch() { return out; }
    static Now fromWatch() { return in; }
    static boolean active() { return out != null || in != null; }

    static void start(Context ctx, boolean toWatch, String name, int index, int count, long total) {
        Now n = new Now(toWatch, name, index, count, total);
        if (toWatch) { out = n; lastOut = 0; } else { in = n; lastIn = 0; }
        show(ctx, n, true);
    }

    static void progress(Context ctx, boolean toWatch, long bytes) {
        Now n = toWatch ? out : in; if (n == null) return;
        n.bytes = bytes;
        show(ctx, n, false);
    }

    static synchronized void end(Context ctx, boolean toWatch) {
        if (toWatch) out = null; else in = null;
        NotificationManager nm = ctx == null ? null : ctx.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(toWatch ? ID_OUT : ID_IN);
    }

    /** The line under the title: name, place in the batch, percent. */
    static String detail(Context ctx, Now n) {
        return n.count > 1 ? ctx.getString(R.string.transfer_detail_count, n.name, n.index, n.count, n.percent())
                           : ctx.getString(R.string.transfer_detail, n.name, n.percent());
    }

    static String title(Context ctx, Now n) { return ctx.getString(n.toWatch ? R.string.transfer_to_watch : R.string.transfer_from_watch); }

    private static synchronized void show(Context ctx, Now n, boolean first) {
        if (ctx == null || (n.toWatch ? out : in) != n) return;          // ended (or replaced) meanwhile
        long now = SystemClock.elapsedRealtime();
        if (!first && now - (n.toWatch ? lastOut : lastIn) < MIN_GAP_MS) return;   // Android drops updates that come too fast
        if (n.toWatch) lastOut = now; else lastIn = now;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class); if (nm == null) return;
        Notify.ensureChannel(ctx, nm);
        PendingIntent open = PendingIntent.getActivity(ctx, 0, new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE);
        Notification notice = new Notification.Builder(ctx, Notify.CH)
            .setSmallIcon(n.toWatch ? android.R.drawable.stat_sys_upload : android.R.drawable.stat_sys_download)
            .setContentTitle(title(ctx, n)).setContentText(detail(ctx, n))
            .setProgress(100, n.percent(), n.total <= 0)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build();
        try { nm.notify(n.toWatch ? ID_OUT : ID_IN, notice); } catch (SecurityException ignored) {}   // notifications not allowed
    }
}
