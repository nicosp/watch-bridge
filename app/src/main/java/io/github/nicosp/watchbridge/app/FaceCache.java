package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchFaces;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The last list of watch faces the watch sent, kept in the app's files so the Watch faces screen
 * shows it after a restart or while the watch is away: files/faces/{watch, list.xml, order.xml,
 * current, icons/<name>}. One watch at a time (the last one connected).
 */
final class FaceCache {
    private static final String TAG = "FaceCache";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private FaceCache() {}

    private static File dir(Context c) { return new File(c.getFilesDir(), "faces"); }

    /** Saves in the background (callers are the router thread). */
    static void saveLater(Context c, String watch, WatchFaces f) {
        if (c == null || f == null || !f.known()) return;
        String list = f.listXml(), order = f.orderXml(), cur = f.current();
        Map<String, byte[]> icons = f.icons();
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            try {
                File d = dir(app), tmp = new File(app.getFilesDir(), "faces.tmp");
                if (icons.isEmpty() && watch != null && watch.equalsIgnoreCase(watch(app))) {   // a list that came without icons: keep the saved ones
                    String[] had = new File(d, "icons").list();
                    if (had != null && had.length > 0) return;
                }
                deleteTree(tmp); File ic = new File(tmp, "icons");
                if (!ic.mkdirs()) throw new IOException("mkdirs " + ic);
                write(new File(tmp, "watch"), watch == null ? "" : watch);
                write(new File(tmp, "list.xml"), list); write(new File(tmp, "order.xml"), order);
                write(new File(tmp, "current"), cur == null ? "" : cur);
                for (Map.Entry<String, byte[]> e : icons.entrySet()) {
                    String n = e.getKey();
                    if (n == null || n.isEmpty() || n.contains("/") || n.startsWith(".")) continue;   // names come from the watch
                    Files.write(new File(ic, n).toPath(), e.getValue());
                }
                deleteTree(d);
                if (!tmp.renameTo(d)) throw new IOException("rename to " + d);
            } catch (Exception e) { Log.w(TAG, "save: " + e); }
        });
    }

    /** Runs r once the saves and deletes queued so far are written (the screen test waits for this). */
    static void afterPendingWrites(Runnable r) { IO.execute(r); }

    /** The saved faces (empty if none), and which watch they belong to. */
    static WatchFaces load(Context c) {
        WatchFaces f = new WatchFaces();
        File d = dir(c);
        if (!d.isDirectory()) return f;
        try {
            Map<String, byte[]> icons = new HashMap<>();
            File[] ic = new File(d, "icons").listFiles();
            if (ic != null) for (File i : ic) icons.put(i.getName(), Files.readAllBytes(i.toPath()));
            f.restore(read(new File(d, "list.xml")), read(new File(d, "order.xml")), read(new File(d, "current")), icons);
        } catch (Exception e) { Log.w(TAG, "load: " + e); }
        return f;
    }
    static String watch(Context c) {
        try { return read(new File(dir(c), "watch")); } catch (Exception e) { return null; }
    }

    /** Forgetting a watch forgets its faces. */
    static void forget(Context c, String watch) {
        if (watch == null || !watch.equalsIgnoreCase(watch(c))) return;
        Context app = c.getApplicationContext();
        IO.execute(() -> deleteTree(dir(app)));
    }

    private static void write(File f, String s) throws IOException { Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8)); }
    private static String read(File f) throws IOException { return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : null; }
    private static void deleteTree(File f) {
        File[] k = f.listFiles(); if (k != null) for (File x : k) deleteTree(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
