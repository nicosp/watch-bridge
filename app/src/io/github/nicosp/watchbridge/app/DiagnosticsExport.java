package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * One zip with everything needed to debug a real-watch session: this app's own log
 * (logcat of our process), every raw message we saved (files/watch-data), the status
 * snapshot and feature switches. No keys or session secrets are included.
 */
final class DiagnosticsExport {
    private DiagnosticsExport() {}

    static int write(Context ctx, Uri dest) throws Exception {
        int n = 0;
        try (OutputStream os = ctx.getContentResolver().openOutputStream(dest); ZipOutputStream z = new ZipOutputStream(os)) {
            put(z, "status.txt", (WatchService.statusText() + "\n\nFeatures:\n" + Features.summary(ctx) + "\nCompatibility:\n" + Compat.summary(ctx)
                    + "\nAndroid " + android.os.Build.VERSION.RELEASE + " (SDK " + android.os.Build.VERSION.SDK_INT + "), " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + "\nApp " + ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName + "\n").getBytes(StandardCharsets.UTF_8)); n++;
            Process p = new ProcessBuilder("logcat", "-d", "-v", "threadtime").redirectErrorStream(true).start();   // own process only (Android policy)
            try (InputStream in = p.getInputStream()) { z.putNextEntry(new ZipEntry("logcat.txt")); copy(in, z); z.closeEntry(); n++; }
            String crashes = CrashLog.text(ctx);
            if (!crashes.isEmpty()) { put(z, "crashes.txt", crashes.getBytes(StandardCharsets.UTF_8)); n++; }
            File dir = new File(ctx.getFilesDir(), "watch-data");
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) {
                if (!f.isFile()) continue;
                z.putNextEntry(new ZipEntry("watch-data/" + f.getName()));
                try (InputStream in = new FileInputStream(f)) { copy(in, z); }
                z.closeEntry(); n++;
            }
        }
        return n;
    }
    private static void put(ZipOutputStream z, String name, byte[] b) throws Exception { z.putNextEntry(new ZipEntry(name)); z.write(b); z.closeEntry(); }
    private static void copy(InputStream in, OutputStream out) throws Exception { byte[] b = new byte[16384]; int r; while ((r = in.read(b)) > 0) out.write(b, 0, r); }
}
