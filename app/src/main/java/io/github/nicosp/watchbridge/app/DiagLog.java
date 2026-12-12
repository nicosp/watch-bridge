package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * A log that lasts. Android keeps only a few hours of log on a phone (less on a busy one), so a
 * problem from last night is gone by the time a report is made. This copies the app's own log
 * (logcat of its main process, all levels) into rotating files: watchbridge.log, then
 * watchbridge.1.log … watchbridge.4.log, 1 MB each, several days of normal use.
 *
 * The files are in the app's external files folder (Android/data/&lt;package&gt;/files/logs), which
 * other apps can't read but adb can pull without a debuggable build:
 * <pre>adb pull /sdcard/Android/data/io.github.nicosp.watchbridge/files/logs</pre>
 * They hold what the log holds (message contents included); reports mask them (Redactor).
 * Uninstalling the app deletes them.
 */
final class DiagLog {
    private static final String TAG = "DiagLog";
    static final long MAX = 1 << 20;
    static final int KEEP = 5;                                   // current + 4 older
    private static volatile boolean started;
    private DiagLog() {}

    static File dir(Context c) {
        File d = c.getExternalFilesDir("logs");
        if (d == null) d = new File(c.getFilesDir(), "logs");       // no external storage: still kept, just not adb-pullable
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }
    private static File file(File dir, int i) { return new File(dir, i == 0 ? "watchbridge.log" : "watchbridge." + i + ".log"); }

    /** In the app's main process only; once. */
    static synchronized void start(Context ctx) {
        if (started) return;
        started = true;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Thread t = new Thread(() -> run(app), "diag-log");
        t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void run(Context c) {
        File dir = dir(c);
        String since = null;                                         // after a logcat restart: from the last line seen
        int failures = 0;
        while (true) {
            Writer w = null;
            try {
                w = new FileWriter(file(dir, 0), true);
                if (since == null) w.write("\n===== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                    + " Watch Bridge started (pid " + Process.myPid() + ", " + version(c) + ", Android " + Build.VERSION.RELEASE
                    + ", " + Build.MANUFACTURER + " " + Build.MODEL + ") =====\n");
                List<String> cmd = new ArrayList<>(List.of("logcat", "-v", "threadtime", "--pid=" + Process.myPid()));
                if (since != null) { cmd.add("-T"); cmd.add(since); }
                java.lang.Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.startsWith("--------- beginning of")) continue;
                        w.write(line); w.write('\n');
                        if (line.length() > 18 && Character.isDigit(line.charAt(0))) since = line.substring(0, 18);   // "MM-dd HH:mm:ss.SSS"
                        if (!r.ready()) w.flush();                    // flush when caught up, not per line
                        if (file(dir, 0).length() > MAX) { w.close(); rotate(dir); w = new FileWriter(file(dir, 0), true); }
                        failures = 0;
                    }
                }
                Log.w(TAG, "logcat ended (" + p.waitFor() + "); restarting");
            } catch (Throwable e) {
                Log.w(TAG, "log copy: " + e);
            } finally {
                try { if (w != null) w.close(); } catch (Exception ignored) {}
            }
            try { Thread.sleep(Math.min(60_000, 2_000L << Math.min(failures++, 5))); } catch (InterruptedException e) { return; }
        }
    }

    private static void rotate(File dir) {
        file(dir, KEEP - 1).delete();
        for (int i = KEEP - 2; i >= 0; i--) { File f = file(dir, i); if (f.exists()) f.renameTo(file(dir, i + 1)); }
    }

    /** The log files, oldest first. */
    static List<File> files(Context c) {
        File dir = dir(c); List<File> out = new ArrayList<>();
        for (int i = KEEP - 1; i >= 0; i--) { File f = file(dir, i); if (f.isFile()) out.add(f); }
        return out;
    }

    /** The newest max bytes of the log, oldest first ("" if none). */
    static String text(Context c, int max) {
        List<File> fs = files(c);
        long total = 0; for (File f : fs) total += f.length();
        long skip = Math.max(0, total - max);
        StringBuilder b = new StringBuilder();
        for (File f : fs) {
            long len = f.length();
            if (skip >= len) { skip -= len; continue; }
            try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                r.seek(skip); byte[] buf = new byte[(int) (len - skip)]; r.readFully(buf);
                b.append(new String(buf, StandardCharsets.UTF_8));
            } catch (Exception e) { b.append("[").append(f.getName()).append(": ").append(e).append("]\n"); }
            skip = 0;
        }
        return b.toString();
    }

    /** Size of all the log files together, for the screen. */
    static long size(Context c) { long n = 0; for (File f : files(c)) n += f.length(); return n; }

    private static String version(Context c) {
        try { return "app " + c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "app ?"; }
    }
}
