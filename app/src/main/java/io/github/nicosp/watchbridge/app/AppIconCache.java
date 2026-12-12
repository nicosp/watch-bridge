package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchApps;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The watch's app icons, kept in the app's files (files/app-icons/{watch, <name>}) so the Apps
 * screen shows them at once: the Watch3 sends all icons in one message, about 75 s after it is
 * asked. One watch at a time (the last one connected), as FaceCache.
 */
final class AppIconCache {
    private static final String TAG = "AppIconCache";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static int savedCount = -1;
    private AppIconCache() {}

    private static File dir(Context c) { return new File(c.getFilesDir(), "app-icons"); }

    /** Saves in the background when the number of icons changed (callers are the router thread). */
    static void saveLater(Context c, String watch, WatchApps apps) {
        if (c == null || apps == null) return;
        Map<String, byte[]> icons = apps.icons();
        synchronized (AppIconCache.class) { if (icons.isEmpty() || icons.size() == savedCount) return; savedCount = icons.size(); }
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            try {
                File d = dir(app), tmp = new File(app.getFilesDir(), "app-icons.tmp");
                deleteTree(tmp);
                if (!tmp.mkdirs()) throw new IOException("mkdirs " + tmp);
                Files.write(new File(tmp, "watch").toPath(), (watch == null ? "" : watch).getBytes(StandardCharsets.UTF_8));
                for (Map.Entry<String, byte[]> e : icons.entrySet()) {
                    String n = e.getKey();
                    if (n == null || n.isEmpty() || n.contains("/") || n.startsWith(".") || n.equals("watch")) continue;   // names come from the watch
                    Files.write(new File(tmp, n).toPath(), e.getValue());
                }
                deleteTree(d);
                if (!tmp.renameTo(d)) throw new IOException("rename to " + d);
            } catch (Exception e) { Log.w(TAG, "save: " + e); }
        });
    }

    /** The saved icons of this watch (empty if none or another watch's). */
    static Map<String, byte[]> load(Context c, String watch) {
        Map<String, byte[]> out = new HashMap<>();
        File d = dir(c);
        try {
            File w = new File(d, "watch");
            if (watch == null || !w.isFile() || !watch.equalsIgnoreCase(new String(Files.readAllBytes(w.toPath()), StandardCharsets.UTF_8))) return out;
            File[] files = d.listFiles();
            if (files != null) for (File f : files) if (!f.getName().equals("watch")) out.put(f.getName(), Files.readAllBytes(f.toPath()));
        } catch (Exception e) { Log.w(TAG, "load: " + e); }
        return out;
    }

    /** Forgetting a watch forgets its icons. */
    static void forget(Context c, String watch) {
        File w = new File(dir(c), "watch");
        try { if (watch == null || !w.isFile() || !watch.equalsIgnoreCase(new String(Files.readAllBytes(w.toPath()), StandardCharsets.UTF_8))) return; }
        catch (IOException e) { return; }
        synchronized (AppIconCache.class) { savedCount = -1; }
        Context app = c.getApplicationContext();
        IO.execute(() -> deleteTree(dir(app)));
    }

    private static void deleteTree(File f) {
        File[] k = f.listFiles(); if (k != null) for (File x : k) deleteTree(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
