package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.os.Build;

import io.github.nicosp.watchbridge.services.FrameDecoder;
import io.github.nicosp.watchbridge.services.Redactor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A report that is safe to share: the status and Watch Bridge's log with personal data masked
 * (Redactor), each frame recording decoded in privacy mode (FrameDecoder.redact: message structure
 * only, no contents), and the watch messages Watch Bridge didn't understand reduced to their
 * structure. Only the newest recordings are decoded (recent), as one is saved per connection and
 * they add up. Health records and the raw recordings are left out; the full, unredacted export stays
 * in Developer options for sharing privately.
 */
final class Report {
    private Report() {}
    private static final int MAX_PART = 3 << 20;              // per decoded recording / log, in bytes

    private static final int MAX_RECORDINGS = 30;             // the newest ones, and about this much of them, in bytes
    private static final long MAX_RECORDED = 10L << 20;

    static final class Result { File zip; String preview; int recordings, olderRecordings, unhandled; boolean recordingOn; }

    /** How many of the recordings to include, from their sizes, newest first: always the newest one. */
    static int recent(long[] sizes) {
        int n = 0; long sum = 0;
        while (n < sizes.length && n < MAX_RECORDINGS && (n == 0 || sum + sizes[n] <= MAX_RECORDED)) sum += sizes[n++];
        return n;
    }

    static Result build(Context ctx) throws Exception {
        Result r = new Result();
        r.recordingOn = Compat.frameCapture(ctx);
        File dir = new File(ctx.getCacheDir(), "reports"); dir.mkdirs();
        File[] old = dir.listFiles(); if (old != null) for (File f : old) f.delete();   // one report at a time
        r.zip = new File(dir, "watchbridge-report-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".zip");
        StringBuilder preview = new StringBuilder();
        List<String[]> parts = new ArrayList<>();                          // {name, text}

        parts.add(new String[]{ "status.txt", Redactor.redactText(WatchService.statusText() + "\nFeatures:\n" + Features.summary(ctx)
            + "\nCompatibility:\n" + Compat.summary(ctx) + "\nAndroid " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + "), "
            + Build.MANUFACTURER + " " + Build.MODEL + "\nApp " + ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName + "\n") });

        String log = DiagLog.text(ctx, MAX_PART);                           // the lasting log: days, not hours
        if (log.isEmpty()) {
            Process p = new ProcessBuilder("logcat", "-d", "-v", "threadtime").redirectErrorStream(true).start();   // own process only
            try (InputStream in = p.getInputStream()) { log = read(in, MAX_PART); }
        }
        parts.add(new String[]{ "logcat.txt", Redactor.redactText(log) });
        parts.add(new String[]{ "healthcheck.txt", Redactor.redactText(Diag.text(ctx) + ExtraChecks.text(ctx)) });
        String crashes = CrashLog.text(ctx);
        boolean hasCrashes = !crashes.isEmpty();
        if (hasCrashes) parts.add(new String[]{ "crashes.txt", Redactor.redactText(crashes) });

        File[] data = new File(ctx.getFilesDir(), "watch-data").listFiles();
        StringBuilder unhandled = new StringBuilder();
        if (data != null) {
            Arrays.sort(data);                                               // recordings by their time, oldest first
            File[] frames = Arrays.stream(data).filter(f -> f.isFile() && f.getName().startsWith("frames-")).toArray(File[]::new);
            long[] sizes = new long[frames.length];
            for (int i = 0; i < sizes.length; i++) sizes[i] = frames[frames.length - 1 - i].length();
            r.olderRecordings = frames.length - recent(sizes);
            int skip = r.olderRecordings;
            for (File f : data) {
                if (!f.isFile()) continue;
                String n = f.getName();
                if (n.startsWith("frames-")) {                               // decode in privacy mode
                    if (skip > 0) { skip--; continue; }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    PrintStream ps = new PrintStream(new Capped(out, MAX_PART), true, "UTF-8");
                    FrameDecoder d = new FrameDecoder(ps); d.redact = true;
                    List<String> warnings = new ArrayList<>();
                    d.decode(FrameDecoder.parse(Files.readAllLines(f.toPath(), StandardCharsets.ISO_8859_1), warnings));
                    ps.flush();
                    parts.add(new String[]{ "recording-" + n, out.toString("UTF-8") }); r.recordings++;
                } else if (n.startsWith("unhandled-")) {                     // what we most want to hear about: structure only
                    byte[] b = Files.readAllBytes(f.toPath());
                    String s = new String(b, StandardCharsets.UTF_8), masked = Redactor.maskJson(s.substring(Math.max(0, s.indexOf('{') < 0 ? 0 : s.indexOf('{'))));
                    unhandled.append(n).append(": ").append(b.length).append(" B  ").append(masked != null ? masked : "<not JSON>").append('\n');
                    r.unhandled++;
                }                                                             // health-* and other files: left out
            }
        }
        if (unhandled.length() > 0) parts.add(new String[]{ "unhandled.txt", unhandled.toString() });

        String readme = "Watch Bridge report (shareable)\n\n"
            + "Included, with personal data removed as far as Watch Bridge can tell:\n"
            + "  status.txt     connection state and settings\n"
            + "  logcat.txt     Watch Bridge's log (the last few days); Bluetooth addresses, e-mail addresses, phone numbers, IP addresses masked\n"
            + "  healthcheck.txt  permissions and access each feature needs, messages and errors per feature, watch requests not answered\n"
            + (hasCrashes ? "  crashes.txt    crashes and unexpected process ends: stack traces, Android's exit records\n" : "")
            + (r.recordings > 0 ? "  recording-*    the watch connection, decoded: message types and field names only, no contents\n" : "")
            + (r.olderRecordings > 0 ? "                 (" + r.olderRecordings + " older recordings left out)\n" : "")
            + (r.unhandled > 0 ? "  unhandled.txt  watch messages Watch Bridge didn't understand: field names only\n" : "")
            + "\nLeft out: message contents, health records, the raw recordings.\n"
            + "This is a best-effort filter. Read the report before posting it publicly.\n";
        parts.add(0, new String[]{ "README.txt", readme });

        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(r.zip))) {
            for (String[] part : parts) {
                z.putNextEntry(new ZipEntry(part[0])); z.write(part[1].getBytes(StandardCharsets.UTF_8)); z.closeEntry();
                preview.append("===== ").append(part[0]).append(" =====\n");
                preview.append(part[1].length() > 60000 ? part[1].substring(0, 60000) + "\n… (" + part[1].length() + " characters, see the file)\n" : part[1]).append('\n');
            }
        }
        r.preview = preview.toString();
        return r;
    }

    private static String read(InputStream in, int max) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384]; int n;
        while ((n = in.read(b)) > 0) { if (o.size() < max) o.write(b, 0, Math.min(n, max - o.size())); }
        return o.toString("UTF-8");
    }
    /** Stops writing after max bytes (a long recording still gives a useful start). */
    private static final class Capped extends OutputStream {
        private final OutputStream out; private final int max; private int n;
        Capped(OutputStream out, int max) { this.out = out; this.max = max; }
        @Override public void write(int b) throws IOException { if (n++ < max) out.write(b); }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            int k = Math.max(0, Math.min(len, max - n)); if (k > 0) out.write(b, off, k); n += len;
        }
    }
}
