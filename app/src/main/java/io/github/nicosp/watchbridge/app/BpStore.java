package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.BpProtocol.Reading;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Blood-pressure readings and the watch's calibration records (docs/services/BP.md), kept in the
 * app's private storage exactly as the watch sent them: files/bp/<id>.json and
 * files/bp-calibration/<id>.json. Not part of diagnostics exports.
 */
final class BpStore {
    private BpStore() {}
    private static File dir(Context c, String name) { File d = new File(c.getFilesDir(), name); d.mkdirs(); return d; }
    static String id(String uuid, long time) { return (uuid == null || uuid.isEmpty() ? "t" + time : uuid).replaceAll("[^A-Za-z0-9._-]", "_"); }

    private static synchronized boolean save(File dir, String id, JSONObject raw) throws IOException {
        if (id.isEmpty() || id.startsWith(".")) throw new IllegalArgumentException("bad id");
        File f = new File(dir, id + ".json");
        if (f.exists()) return false;
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(raw.toString().getBytes(StandardCharsets.UTF_8)); o.getFD().sync(); }
        if (!tmp.renameTo(f)) throw new IOException("rename failed");
        return true;
    }
    /** Save a reading; false if it was already there (the watch may send it again). */
    static boolean save(Context c, Reading r) throws IOException { return save(dir(c, "bp"), id(r.uuid, r.startTime), r.raw); }
    static boolean saveCalibration(Context c, JSONObject raw) throws IOException {
        return save(dir(c, "bp-calibration"), id(raw.optString("datauuid", ""), raw.optLong("start_time", 0)), raw);
    }

    /** All readings, newest first. */
    static List<Reading> all(Context c) {
        List<Reading> out = new ArrayList<>();
        File[] fs = dir(c, "bp").listFiles((d, n) -> n.endsWith(".json"));
        if (fs != null) for (File f : fs) {
            try { out.add(BpProtocol.reading(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)))); }
            // only the kind of error: its message can quote the file, and logs go into diagnostics exports
            catch (Exception e) { Log.w("BpStore", "skipped an unreadable reading: " + e.getClass().getSimpleName()); }
        }
        out.sort((a, b) -> Long.compare(b.startTime, a.startTime));
        return out;
    }
    static int count(Context c) { String[] n = dir(c, "bp").list((d, x) -> x.endsWith(".json")); return n == null ? 0 : n.length; }
    static void deleteAll(Context c) {
        for (String name : new String[]{ "bp", "bp-calibration" }) { File[] fs = dir(c, name).listFiles(); if (fs != null) for (File f : fs) f.delete(); }
    }
}
