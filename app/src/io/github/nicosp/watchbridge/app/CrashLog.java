package io.github.nicosp.watchbridge.app;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Crashes, kept for "Send a report". The log alone isn't enough: a crash scrolls out of it, and the
 * isolated WSM process runs as another user whose log the app can't read. So:
 *  - uncaught Java exceptions in the app's processes are written to files/crashes/ (last 10);
 *  - events the app notices, such as the WSM process dying, are written there too;
 *  - Android's own record of how the app's processes ended (native crashes, ANRs, being killed)
 *    is added when the report is made.
 */
public final class CrashLog {
    private static final String TAG = "CrashLog";
    private static final int KEEP = 10;
    private CrashLog() {}

    private static File dir(Context c) { return new File(c.getFilesDir(), "crashes"); }
    private static String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date()); }

    /** In every process except the isolated WSM one (it can't write the app's files; WsmHost reports its deaths). */
    static void install(Context ctx) {
        if (android.os.Process.isIsolated()) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter s = new StringWriter(); e.printStackTrace(new PrintWriter(s));
                write(app, "crash", "Uncaught exception in thread \"" + t.getName() + "\"\n" + s);
            } catch (Throwable ignored) {}                                  // never make a crash worse
            if (previous != null) previous.uncaughtException(t, e);       // Android's handler: the usual crash dialog and log
        });
    }

    /** Something went wrong that the app noticed but that didn't crash it (e.g. the WSM process died). */
    public static void event(Context ctx, String what) {
        Log.w(TAG, what);
        try { write(ctx, "event", what + "\n"); } catch (Throwable e) { Log.w(TAG, "record: " + e); }
    }

    private static synchronized void write(Context ctx, String kind, String text) throws Exception {
        File d = dir(ctx); if (!d.isDirectory() && !d.mkdirs()) return;
        String head = kind + " at " + now() + " in " + Application.getProcessName() + " (pid " + android.os.Process.myPid() + "), app "
            + version(ctx) + ", Android " + Build.VERSION.RELEASE + "\n";
        File f = new File(d, kind + "-" + System.currentTimeMillis() + ".txt");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write((head + text).getBytes(StandardCharsets.UTF_8)); }
        File[] all = d.listFiles();
        if (all != null && all.length > KEEP) {
            Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < all.length - KEEP; i++) all[i].delete();
        }
    }
    private static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    /** Everything recorded, newest first, plus Android's exit records; "" if there is nothing. */
    static String text(Context ctx) {
        StringBuilder b = new StringBuilder();
        File[] all = dir(ctx).listFiles();
        if (all != null && all.length > 0) {
            Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            b.append("Recorded by Watch Bridge (newest first)\n\n");
            for (File f : all) {
                try { b.append(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).append('\n'); }
                catch (Exception e) { b.append(f.getName()).append(": ").append(e).append("\n\n"); }
            }
        }
        String exits = exits(ctx);
        if (!exits.isEmpty()) b.append("How Watch Bridge's processes ended, as Android recorded it (newest first)\n\n").append(exits);
        return b.toString();
    }

    /** Android's ApplicationExitInfo for our processes: crashes, native crashes, ANRs, kills. Normal exits are left out. */
    private static String exits(Context ctx) {
        StringBuilder b = new StringBuilder();
        try {
            ActivityManager am = ctx.getSystemService(ActivityManager.class);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 20);
            for (ApplicationExitInfo x : list) {
                int r = x.getReason();
                if (r == ApplicationExitInfo.REASON_EXIT_SELF || r == ApplicationExitInfo.REASON_USER_REQUESTED
                    || r == ApplicationExitInfo.REASON_PACKAGE_UPDATED || r == ApplicationExitInfo.REASON_USER_STOPPED) continue;
                b.append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(x.getTimestamp())))
                    .append("  ").append(x.getProcessName()).append("  ").append(reason(r))
                    .append(x.getDescription() != null ? "  (" + x.getDescription() + ")" : "")
                    .append("  importance ").append(x.getImportance()).append('\n');
                if (r == ApplicationExitInfo.REASON_CRASH_NATIVE || r == ApplicationExitInfo.REASON_ANR) {
                    try (InputStream in = x.getTraceInputStream()) {           // ANR: thread dump; native crash: tombstone (binary)
                        if (in != null && r == ApplicationExitInfo.REASON_ANR) b.append(head(in, 120)).append('\n');
                        else if (in != null) b.append("  (native crash tombstone recorded by Android; not included)\n");
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) { b.append("(couldn't read Android's exit records: ").append(e.getMessage()).append(")\n"); }
        return b.toString();
    }
    private static String head(InputStream in, int lines) throws Exception {
        String s = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        String[] l = s.split("\n", lines + 1);
        return String.join("\n", Arrays.copyOf(l, Math.min(l.length, lines))) + (l.length > lines ? "\n  …" : "");
    }
    static String reason(int r) {
        switch (r) {
            case ApplicationExitInfo.REASON_CRASH: return "crash (Java)";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "crash (native)";
            case ApplicationExitInfo.REASON_ANR: return "not responding (ANR)";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "killed: low memory";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "killed: excessive resource use";
            case ApplicationExitInfo.REASON_SIGNALED: return "killed by a signal";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "failed to start";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "stopped: permission changed";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "stopped: a dependency died";
            case ApplicationExitInfo.REASON_FREEZER: return "killed while frozen";
            case ApplicationExitInfo.REASON_OTHER: return "killed (other)";
            default: return "reason " + r;
        }
    }
}
