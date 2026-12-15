package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.services.TizenPackage;
import io.github.nicosp.watchbridge.services.WatchBackup;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * The package files of the faces and apps Watch Bridge installed, kept after the watch accepted
 * them, so a backup (BackupActivity) can install them again: once Samsung's Galaxy Store is gone a
 * file the user no longer has may be the only copy. One per package (files/packages/&lt;package&gt;.tpk|wgt),
 * a newer install replacing the older; packages/index.json holds what each is.
 */
final class KeptPackages {
    private static final String TAG = "KeptPackages";
    private KeptPackages() {}

    static File dir(Context ctx) { return new File(ctx.getFilesDir(), "packages"); }
    private static File index(Context ctx) { return new File(dir(ctx), "index.json"); }

    /**
     * Keeps file (moved, not copied) as the copy of packageId. False when it can't: then the caller
     * deletes it as before.
     */
    static synchronized boolean keep(Context ctx, File file, String packageId, TizenPackage pkg) {
        String ext = pkg.kind == TizenPackage.Kind.WGT ? "wgt" : "tpk";
        String name = packageId + "." + ext;
        if (!WatchBackup.safeFileName(name)) { Log.w(TAG, "not keeping " + packageId + ": not a plain file name"); return false; }
        File d = dir(ctx);
        if (!d.isDirectory() && !d.mkdirs()) return false;
        try {
            JSONObject all = read(ctx);
            JSONObject old = all.optJSONObject(packageId);
            File dest = new File(d, name);
            if (old != null && !old.optString("file").equals(name)) new File(d, old.optString("file")).delete();   // was the other kind
            Files.move(file.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            JSONObject e = new JSONObject().put("file", name).put("watchFace", pkg.watchFace);
            if (pkg.version != null) e.put("version", pkg.version);
            if (pkg.label != null) e.put("label", pkg.label);
            all.put(packageId, e);
            write(ctx, all);
            Log.i(TAG, "kept " + name + " (" + dest.length() + " B)");
            return true;
        } catch (Exception e) { Log.w(TAG, "couldn't keep " + packageId + ": " + e); return false; }
    }

    /** The kept packages whose file is there. */
    static synchronized List<WatchBackup.Pkg> list(Context ctx) {
        List<WatchBackup.Pkg> out = new ArrayList<>();
        JSONObject all = read(ctx);
        for (Iterator<String> it = all.keys(); it.hasNext(); ) {
            String id = it.next(); JSONObject e = all.optJSONObject(id); if (e == null) continue;
            String f = e.optString("file", "");
            if (!WatchBackup.safeFileName(f) || !new File(dir(ctx), f).isFile()) continue;
            out.add(new WatchBackup.Pkg(id, e.optString("version", null), e.optString("label", null), f, e.optBoolean("watchFace")));
        }
        return out;
    }
    static File file(Context ctx, WatchBackup.Pkg p) { return new File(dir(ctx), p.file); }

    private static JSONObject read(Context ctx) {
        try { return new JSONObject(new String(Files.readAllBytes(index(ctx).toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { return new JSONObject(); }
    }
    private static void write(Context ctx, JSONObject all) throws Exception {
        File tmp = new File(dir(ctx), "index.json.tmp");
        Files.write(tmp.toPath(), all.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), index(ctx).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }
}
