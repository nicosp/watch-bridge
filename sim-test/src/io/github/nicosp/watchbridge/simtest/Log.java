package io.github.nicosp.watchbridge.simtest;

import java.io.File;
import java.io.FileWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The sim test's log: Android's, and a file that sim-test/build.sh reads its results from. Android
 *  drops lines when its log is flooded, and a dropped result looked like a failed check (CI, 2026-12-22).
 *  Same package, so used instead of android.util.Log without an import. One file per process. */
final class Log {
    private static Writer file;

    /** Starts this process's file, named after the run, so that an earlier run's is never read. */
    static synchronized void open(File dir, String run, String side) {
        if (run == null) return;                                       // started by hand or by bench.sh
        try { file = new FileWriter(new File(dir, "log-" + run + "-" + side + ".txt")); }
        catch (Exception e) { android.util.Log.e(SimWatch.T, "no log file: " + e); }
    }

    static void i(String tag, String m) { android.util.Log.i(tag, m); write('I', tag, m); }
    static void w(String tag, String m) { android.util.Log.w(tag, m); write('W', tag, m); }
    static void e(String tag, String m) { android.util.Log.e(tag, m); write('E', tag, m); }
    static void e(String tag, String m, Throwable t) { android.util.Log.e(tag, m, t); write('E', tag, m + " " + android.util.Log.getStackTraceString(t)); }

    /** One line, laid out as "logcat -v threadtime" does, and on disk before this returns. */
    private static synchronized void write(char level, String tag, String m) {
        if (file == null) return;
        try {
            file.write(String.format(Locale.ROOT, "%s %5d %5d %c %-8s: %s\n", new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date()),
                android.os.Process.myPid(), android.os.Process.myTid(), level, tag, m.replace('\n', ' ')));
            file.flush();
        } catch (Exception e) { android.util.Log.e(SimWatch.T, "log file: " + e); }
    }
}
