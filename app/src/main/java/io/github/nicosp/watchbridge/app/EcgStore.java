package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * ECG recordings received from the watch, kept in the app's private storage (files/ecg/<id>.json,
 * the record exactly as the watch sent it). Nothing leaves the phone unless the user exports it,
 * or turns on Health Connect. Not part of diagnostics exports.
 */
final class EcgStore {
    private EcgStore() {}

    static File dir(Context c) { File d = new File(c.getFilesDir(), "ecg"); d.mkdirs(); return d; }
    static String id(Recording r) {
        String base = r.uuid.isEmpty() ? "t" + r.startTime : r.uuid;
        return base.replaceAll("[^A-Za-z0-9._-]", "_");
    }
    private static File file(Context c, String id) {
        if (id == null || id.isEmpty() || id.startsWith(".") || id.contains("/")) throw new IllegalArgumentException("bad id");
        return new File(dir(c), id + ".json");
    }

    /** Save a recording; false if it was already there (the watch may send it again). */
    static synchronized boolean save(Context c, Recording r) throws Exception {
        File f = file(c, id(r));
        if (f.exists()) return false;
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(r.raw.toString().getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
        if (!tmp.renameTo(f)) throw new IOException("rename failed");
        return true;
    }
    static Recording load(Context c, String id) {
        try { return EcgProtocol.recording(new JSONObject(new String(Files.readAllBytes(file(c, id).toPath()), StandardCharsets.UTF_8))); }
        // only the kind of error: its message can quote the file, and logs go into diagnostics exports
        catch (Exception e) { Log.w("EcgStore", "unreadable recording: " + e.getClass().getSimpleName()); return null; }
    }
    /** All recordings, newest first. */
    static List<Recording> all(Context c) {
        List<Recording> out = new ArrayList<>();
        File[] fs = dir(c).listFiles((d, n) -> n.endsWith(".json"));
        if (fs != null) for (File f : fs) { Recording r = load(c, f.getName().substring(0, f.getName().length() - 5)); if (r != null) out.add(r); }
        out.sort((a, b) -> Long.compare(b.startTime, a.startTime));
        return out;
    }
    static int count(Context c) { String[] n = dir(c).list((d, x) -> x.endsWith(".json")); return n == null ? 0 : n.length; }
    static boolean delete(Context c, String id) { return file(c, id).delete(); }
    static void deleteAll(Context c) { File[] fs = dir(c).listFiles(); if (fs != null) for (File f : fs) f.delete(); }
}
