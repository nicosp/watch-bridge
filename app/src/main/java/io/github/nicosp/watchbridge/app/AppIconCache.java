package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchApps;

import org.json.JSONException;
import org.json.JSONObject;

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
 * asked. The app and tile names (files/app-list.json) take some seconds after every connection.
 * One watch at a time (the last one connected), as FaceCache.
 */
final class AppIconCache {
    private static final String TAG = "AppIconCache";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static int savedCount = -1;
    private static String savedList;
    private AppIconCache() {}
    /** For tests: runs once everything asked so far is written. */
    static void afterPendingWrites(Runnable r) { IO.execute(r); }

    private static File dir(Context c) { return new File(c.getFilesDir(), "app-icons"); }

    private static File listFile(Context c) { return new File(c.getFilesDir(), "app-list.json"); }
    /** Saves the watch's app and tile names in the background when they changed. */
    static void saveListLater(Context c, String watch, WatchApps apps) {
        String[] l = c == null || watch == null ? null : apps.listXml(); if (l == null) return;
        String json;
        try { json = new JSONObject().put("watch", watch).put("apps", l[0]).put("tiles", l[1]).toString(); } catch (JSONException e) { return; }
        synchronized (AppIconCache.class) { if (json.equals(savedList)) return; savedList = json; }
        Context app = c.getApplicationContext();
        IO.execute(() -> {
            try {
                File tmp = new File(app.getFilesDir(), "app-list.tmp");
                Files.write(tmp.toPath(), json.getBytes(StandardCharsets.UTF_8));
                if (!tmp.renameTo(listFile(app))) throw new IOException("rename to " + listFile(app));
            } catch (Exception e) { Log.w(TAG, "save list: " + e); }
        });
    }
    /** The saved names of this watch for WatchApps.restoreNames (null if none or another watch's). */
    static String[] loadList(Context c, String watch) {
        File f = listFile(c); if (watch == null || !f.isFile()) return null;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            return watch.equalsIgnoreCase(o.optString("watch")) ? new String[] { o.optString("apps"), o.optString("tiles") } : null;
        } catch (Exception e) { Log.w(TAG, "load list: " + e); return null; }
    }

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

    /** Forgetting a watch forgets its icons and names. */
    static void forget(Context c, String watch) {
        if (loadList(c, watch) != null) {
            synchronized (AppIconCache.class) { savedList = null; }
            File f = listFile(c.getApplicationContext()); IO.execute(() -> deleteTree(f));
        }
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
