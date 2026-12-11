package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;

import io.github.nicosp.watchbridge.transport.SapConnection;

/**
 * Raw SAP frame capture for diagnostics: "<ms> <in|out> <len> <hex>" per frame, into
 * files/watch-data/frames-<time>.txt (exported with Export diagnostics). Off by default: plain frames
 * carry message contents (notification text, SMS). Written on its own thread; stops at 32 MB.
 */
final class FrameRecorder implements SapConnection.FrameTap {
    private static final long MAX = 32L * 1024 * 1024;
    private final LinkedBlockingQueue<String> q = new LinkedBlockingQueue<>(20000);
    private volatile long written; private volatile boolean stopped;
    private static volatile File current;                                 // being written now

    private static File[] recordings(Context ctx) {
        File[] l = new File(ctx.getFilesDir(), "watch-data").listFiles((d, n) -> n.startsWith("frames-") && n.endsWith(".txt"));
        return l == null ? new File[0] : l;
    }
    /** Saved recordings: {count, bytes}. */
    static long[] saved(Context ctx) { long n = 0, b = 0; for (File f : recordings(ctx)) { n++; b += f.length(); } return new long[]{ n, b }; }
    /** Deletes every saved recording but the one being written now; returns how many. */
    static int deleteAll(Context ctx) {
        int n = 0;
        for (File f : recordings(ctx)) if (!f.equals(current) && f.delete()) n++;
        Log.i("FrameRecorder", "deleted " + n + " recordings");
        return n;
    }

    static FrameRecorder start(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "watch-data"); dir.mkdirs();
        File f = new File(dir, "frames-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt");
        FrameRecorder r = new FrameRecorder(); current = f;
        Thread t = new Thread(() -> {
            try (Writer w = new FileWriter(f)) {
                w.write("# Watch Bridge raw SAP frames: ms direction length hex\n");
                while (!r.stopped) { String l = r.q.take(); w.write(l); r.written += l.length(); if (r.q.isEmpty()) w.flush(); if (r.written > MAX) { w.write("# size limit reached\n"); r.stopped = true; } }
            } catch (InterruptedException ignored) {
            } catch (Exception e) { Log.w("FrameRecorder", "capture: " + e); }
        }, "frame-capture");
        t.setDaemon(true); t.start();
        Log.i("FrameRecorder", "capturing raw frames to " + f.getName());
        return r;
    }
    @Override public void frame(boolean outgoing, byte[] b) {
        if (stopped) return;
        StringBuilder s = new StringBuilder(b.length * 2 + 32).append(System.currentTimeMillis()).append(outgoing ? " out " : " in  ").append(b.length).append(' ');
        for (byte x : b) { s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16)); }
        q.offer(s.append('\n').toString());                                   // never block the link
    }
}
