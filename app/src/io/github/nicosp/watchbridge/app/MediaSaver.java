package io.github.nicosp.watchbridge.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;

import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.VoiceMemoCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Files from the watch into shared storage via MediaStore (no permission needed for our own media):
 * voice memos -> Recordings/Sounds/Gear (emergency .amr -> Recordings/Emergency) + transcript .txt in
 * Documents/Watch; pictures -> Pictures/Watch. Same name: our previous copy is replaced (as Samsung).
 */
final class MediaSaver {
    private static final String TAG = "MediaSaver";
    private static final Map<String, String> transcripts = new ConcurrentHashMap<>();   // basename -> stt_data
    private MediaSaver() {}

    static void register(Context ctx) {
        SaftHub.sinks.put(WatchRouter.P_VOICEMEMO, new SaftHub.Sink() {
            public File target(Saft.Setup s) { return new File(ctx.getCacheDir(), "voicememo/" + SaftHub.basename(s.fileName)); }
            public void received(Saft.Setup s, File f, boolean ok, int reason) { if (ok) saveVoice(ctx, f); else Log.w(TAG, "voice memo " + s.fileName + " failed: " + reason); }
        });
        SaftHub.sinks.put(WatchRouter.P_GALLERY_RX, new SaftHub.Sink() {
            public File target(Saft.Setup s) { return new File(ctx.getCacheDir(), "gallery/" + SaftHub.basename(s.fileName)); }
            public void received(Saft.Setup s, File f, boolean ok, int reason) { if (ok) savePicture(ctx, f); else Log.w(TAG, "picture " + s.fileName + " failed: " + reason); }
        });
    }

    /** The watch announced a recording: remember the transcript (key on both full path and basename). */
    static void expectVoice(String path, String transcript) {
        String b = VoiceMemoCodec.basename(path);
        SaftHub.expectName(WatchRouter.P_VOICEMEMO, b);
        if (transcript != null && !transcript.isEmpty()) transcripts.put(b, transcript);
    }

    static void saveVoice(Context ctx, File f) {
        String name = f.getName(); boolean emergency = name.toLowerCase(java.util.Locale.ROOT).endsWith(".amr");
        Uri u = insert(ctx, MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), f,
            emergency ? "Recordings/Emergency/" : "Recordings/Sounds/Gear/", emergency ? "audio/amr" : "audio/mp4", true);
        String t = transcripts.remove(name);
        if (u != null && t != null) {
            String txt = name.replaceAll("\\.[^.]*$", "") + ".txt";
            try {
                File tf = new File(ctx.getCacheDir(), "voicememo/" + txt);
                try (java.io.FileWriter w = new java.io.FileWriter(tf)) { w.write(t); }
                insert(ctx, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), tf, "Documents/Watch/", "text/plain", false);
                tf.delete();
            } catch (Exception e) { Log.w(TAG, "transcript: " + e); }
        }
        if (u != null) Notify.post(ctx, ctx.getString(io.github.nicosp.watchbridge.R.string.voice_saved), t != null ? ctx.getString(io.github.nicosp.watchbridge.R.string.voice_saved_transcript, name) : name);
    }
    static void savePicture(Context ctx, File f) {
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        String mime = n.endsWith(".png") ? "image/png" : n.endsWith(".gif") ? "image/gif" : n.endsWith(".mp4") ? "video/mp4" : n.endsWith(".webp") ? "image/webp" : "image/jpeg";
        Uri col = mime.startsWith("video") ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri u = insert(ctx, col, f, mime.startsWith("video") ? "Movies/Watch/" : "Pictures/Watch/", mime, false);
        if (u != null) Notify.post(ctx, ctx.getString(io.github.nicosp.watchbridge.R.string.picture_saved), f.getName());
    }

    /** Insert pending, copy, publish; replace a previous copy of ours with the same name. */
    private static Uri insert(Context ctx, Uri collection, File f, String relPath, String mime, boolean audio) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            cr.delete(collection, MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{ relPath, f.getName() });
        } catch (Exception ignored) {}
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        if (audio) v.put(MediaStore.Audio.AudioColumns.ALBUM, "Gear");     // as Samsung
        Uri u = null;
        try {
            u = cr.insert(collection, v);
            if (u == null) throw new IllegalStateException("insert refused");
            try (InputStream in = new FileInputStream(f); OutputStream out = cr.openOutputStream(u)) {
                byte[] b = new byte[65536]; int r; while ((r = in.read(b)) > 0) out.write(b, 0, r);
            }
            ContentValues done = new ContentValues(); done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, done, null, null);
            Log.i(TAG, "saved " + relPath + f.getName());
            return u;
        } catch (Exception e) {
            Log.w(TAG, "save " + f.getName() + ": " + e);
            if (u != null) try { cr.delete(u, null, null); } catch (Exception ignored) {}
            return null;
        } finally { f.delete(); }
    }
}
