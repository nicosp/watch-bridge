package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.GalleryCodec;
import io.github.nicosp.watchbridge.services.MusicTransferCodec;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Manual send of photos (/app/gallery/transfer) or music (/system/musictransfer) to the watch, as
 * Samsung's TX services: offer the list, drop what the watch already has, send the rest one at a
 * time over SAFT, then close the session. Photos are resized like SAGalleryResizeUtil.
 */
final class MediaPush {
    private static final String TAG = "MediaPush";
    private static volatile CompletableFuture<List<String>> duplicates;
    private static volatile CompletableFuture<Boolean> ended;
    private static volatile String cancelReason; private static volatile boolean running;
    private static int tid = 0;
    private MediaPush() {}

    static final class Item { File file; String filename, title; long size; }

    static boolean busy() { return running; }
    static void onDuplicates(List<String> f) { CompletableFuture<List<String>> d = duplicates; if (d != null) d.complete(f); }
    static void onEnded() { CompletableFuture<Boolean> e = ended; if (e != null) e.complete(true); }
    static void onCancelled(String reason) { cancelReason = reason == null ? "cancel" : reason; Log.i(TAG, "watch cancelled: " + reason); if (running) SaftHub.cancelSend(); }

    /** Photos picked by the user (Photo Picker URIs). */
    static void sendPhotos(Context ctx, List<Uri> uris) { start(ctx, WatchRouter.P_GALLERY_TX, uris); }
    /** Audio files picked by the user. */
    static void sendMusic(Context ctx, List<Uri> uris) { start(ctx, WatchRouter.P_MUSIC, uris); }

    /** Music auto-sync: the tracks the watch asked for (MusicSync). Busy: skipped; the watch asks again at its next sync. */
    static void sendSynced(Context ctx, List<MusicSync.Entry> wanted) {
        if (running) { Log.i(TAG, "busy: auto-sync request skipped"); return; }
        running = true;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try { runSynced(app, wanted); }
            catch (Exception e) { Log.w(TAG, "auto-sync: " + e); }
            finally {
                running = false;
                releaseFastLink();
                Transfers.end(app, true);
                File[] left = new File(app.getCacheDir(), "push").listFiles();
                if (left != null) for (File f : left) f.delete();
            }
        }, "music-sync-push").start();
    }

    private static void runSynced(Context ctx, List<MusicSync.Entry> l) throws Exception {
        ServiceChannel ch = WatchService.channelFor(WatchRouter.P_MUSIC);
        if (ch == null) throw new IllegalStateException("watch not connected");
        File dir = new File(ctx.getCacheDir(), "push"); dir.mkdirs();
        cancelReason = null;
        long total = 0; for (MusicSync.Entry e : l) total += e.size;
        if (total >= WifiDirect.MIN_BATCH_BYTES) acquireFastLink();
        int ok = 0, fail = 0, index = 0; boolean aborted = false;
        for (MusicSync.Entry e : l) {
            index++;
            if (cancelReason != null) break;
            File f = new File(dir, e.name);
            try { copy(ctx, e.uri, f); } catch (Exception x) { Log.w(TAG, "auto-sync: can't read " + e.name + ": " + x); f.delete(); fail++; continue; }
            CompletableFuture<int[]> done = new CompletableFuture<>();
            Transfers.start(ctx, true, e.name, index, l.size(), f.length());
            SaftHub.send(WatchRouter.P_MUSIC, f, e.filename, new Saft.SendListener() {
                public void done(boolean k, int reason) { done.complete(new int[]{ k ? 1 : 0, reason }); }
                @Override public void progress(long bytes) { Transfers.progress(ctx, true, bytes); }
            });
            int[] r = done.get(30, TimeUnit.MINUTES);
            f.delete();
            if (r[0] == 1) { ok++; continue; }
            fail++; Log.w(TAG, "auto-sync: SAFT failed for " + e.name + ": reason " + r[1]);
            if (r[1] == Saft.R_SPACE) { cancelReason = "no-space"; Notify.post(ctx, ctx.getString(R.string.media_full), ""); }
            ch.send(MusicTransferCodec.cancelReq("sending-error", ok, fail)); aborted = true; break;
        }
        if (cancelReason == null && !aborted) ch.send(MusicTransferCodec.sendStopInd(ok));
        Log.i(TAG, "auto-sync: " + ok + " sent, " + fail + " failed" + (cancelReason != null ? ", stopped: " + cancelReason : ""));
        if (ok > 0) Notify.post(ctx, ctx.getString(R.string.music_sync_done), ctx.getString(R.string.media_result, ok)
            + (fail > 0 ? ctx.getString(R.string.media_result_failed, fail) : ""));
    }

    private static void start(Context ctx, String profile, List<Uri> uris) {
        if (running) { Notify.post(ctx, ctx.getString(R.string.media_busy), ""); return; }
        running = true;
        new Thread(() -> {
            try { run(ctx.getApplicationContext(), profile, uris); }
            catch (Exception e) { Log.w(TAG, "send: " + e); Notify.post(ctx, ctx.getString(R.string.media_failed), ctx.getString(R.string.media_failed_detail)); }
            finally {
                running = false;
                releaseFastLink();
                Transfers.end(ctx.getApplicationContext(), true);
                File[] left = new File(ctx.getCacheDir(), "push").listFiles();       // temp copies, also after errors
                if (left != null) for (File f : left) f.delete();
            }
        }, "media-push").start();
    }

    private static void run(Context ctx, String profile, List<Uri> uris) throws Exception {
        boolean gallery = profile.equals(WatchRouter.P_GALLERY_TX);
        ServiceChannel ch = WatchService.channelFor(profile);
        if (ch == null) throw new IllegalStateException("watch not connected");
        File dir = new File(ctx.getCacheDir(), "push"); dir.mkdirs();
        List<Item> items = new ArrayList<>(); Set<String> names = new HashSet<>();
        for (Uri u : uris) { Item it = gallery ? photo(ctx, u, dir, names) : track(ctx, u, dir, names); if (it != null) items.add(it); }
        if (items.isEmpty()) return;
        cancelReason = null; duplicates = new CompletableFuture<>(); ended = new CompletableFuture<>();
        int t = tid = tid % 999 + 1;                                          // 1..999 rolling (SAGallerySettings)
        boolean dupCheck = true;                                                 // ask the watch which files it already has
        if (gallery) {
            ch.send(GalleryCodec.sendStartInd(t));
            dupCheck = GalleryCodec.supportsManualStart(ch.peerVersion());     // gallery profile < 3.0: send straight away
            if (dupCheck) {
                List<GalleryCodec.Item> l = new ArrayList<>(); for (Item i : items) l.add(new GalleryCodec.Item(i.filename, i.size));
                ch.send(GalleryCodec.manualStartInd(l));
            } else Log.i(TAG, "watch gallery profile " + ch.peerVersion() + " is older than 3.0: no duplicate check (as Samsung)");
        } else {
            List<MusicTransferCodec.Track> l = new ArrayList<>(); for (Item i : items) l.add(new MusicTransferCodec.Track(i.filename, i.title, i.size, 0));
            ch.send(MusicTransferCodec.manualStartInd(l));
        }
        List<String> dup;
        if (!dupCheck) dup = Collections.emptyList();
        else try { dup = duplicates.get(15, TimeUnit.SECONDS); } catch (Exception e) { dup = Collections.emptyList(); Log.i(TAG, "no duplicate list from the watch; sending all"); }
        long total = 0; for (Item i : items) if (!dup.contains(i.filename)) total += i.file.length();
        if (total >= WifiDirect.MIN_BATCH_BYTES) acquireFastLink();          // files then go over it (SaftHub's preferred link)
        int ok = 0, fail = 0, skipped = 0, index = 0;
        for (Item i : items) {
            index++;
            if (cancelReason != null) break;
            if (dup.contains(i.filename)) { skipped++; i.file.delete(); continue; }      // already on the watch
            if (gallery) ch.send(GalleryCodec.faceDataEmpty(t, i.filename));
            CompletableFuture<int[]> done = new CompletableFuture<>();
            Transfers.start(ctx, true, i.file.getName(), index, items.size(), i.file.length());
            SaftHub.send(profile, i.file, new File(new File(i.filename).getParent(), i.file.getName()).getPath(), new Saft.SendListener() {
                public void done(boolean k, int reason) { done.complete(new int[]{ k ? 1 : 0, reason }); }
                @Override public void progress(long bytes) { Transfers.progress(ctx, true, bytes); }
            });
            int[] r = done.get(30, TimeUnit.MINUTES);
            i.file.delete();
            if (r[0] == 1) ok++;
            else {
                fail++; Log.w(TAG, "SAFT failed for " + i.file.getName() + ": reason " + r[1]);
                if (r[1] == Saft.R_SPACE) { cancelReason = "no-space"; Notify.post(ctx, ctx.getString(R.string.media_full), ""); }
                if (!gallery) { ch.send(MusicTransferCodec.cancelReq("sending-error", ok, fail)); break; }
            }
            if (gallery) Thread.sleep(50);                                         // next file 50 ms later on BT
        }
        if (gallery) {
            ch.send(GalleryCodec.sendStopInd(t, cancelReason == null));
            if (ok > 0) ch.send(GalleryCodec.manualEndInd(t, ok));
            try { ended.get(5, TimeUnit.SECONDS); } catch (Exception ignored) {}
        } else if (fail == 0 && cancelReason == null) ch.send(MusicTransferCodec.sendStopInd(ok));
        for (Item i : items) i.file.delete();
        releaseFastLink();
        Transfers.end(ctx, true);
        Notify.post(ctx, ctx.getString(gallery ? R.string.media_photos_sent : R.string.media_music_sent), ctx.getString(R.string.media_result, ok)
            + (skipped > 0 ? ctx.getString(R.string.media_result_skipped, skipped) : "") + (fail > 0 ? ctx.getString(R.string.media_result_failed, fail) : ""));
    }

    /** A faster link for a big batch (Wi-Fi Direct, when the user turned it on and it can be used). */
    private static volatile WifiDirect fastLink;
    private static void acquireFastLink() {
        WifiDirect wd = WatchService.wifiDirectOrNull();
        if (wd != null && wd.acquire()) fastLink = wd;
    }
    private static void releaseFastLink() { WifiDirect wd = fastLink; fastLink = null; if (wd != null) wd.release(); }

    /** Copy, then resize as Samsung: long side 720 when both sides > 730; panorama short side 360; GIF untouched; EXIF kept. */
    private static Item photo(Context ctx, Uri u, File dir, Set<String> names) throws Exception {
        String name = displayName(ctx, u); if (name == null) name = "IMG_" + System.currentTimeMillis() + ".jpg";
        String lower = name.toLowerCase(Locale.ROOT);
        File orig = unique(dir, name, names); copy(ctx, u, orig);
        Item it = new Item(); it.filename = "/storage/emulated/0/DCIM/Camera/" + name;   // identity key (no _data for picker items)
        if (lower.endsWith(".gif")) { it.file = orig; it.size = orig.length(); return it; }
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; BitmapFactory.decodeFile(orig.getPath(), o);
        int w = o.outWidth, h = o.outHeight;
        if (w <= 0 || h <= 0) { orig.delete(); return null; }
        boolean pano = Math.max(w, h) > 2 * Math.min(w, h);
        int targetLong = pano ? (Math.min(w, h) > 370 ? Math.max(w, h) * 360 / Math.min(w, h) : 0) : (w > 730 || h > 730 ? 720 : 0);
        if (targetLong == 0) { it.file = orig; it.size = orig.length(); return it; }
        int sample = 1; while (Math.max(w, h) / (sample * 2) >= targetLong) sample *= 2;
        BitmapFactory.Options d = new BitmapFactory.Options(); d.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeFile(orig.getPath(), d);
        float k = (float) targetLong / Math.max(b.getWidth(), b.getHeight());
        Bitmap s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
        boolean png = lower.endsWith(".png");
        String base = name.replaceAll("\\.[^.]*$", ""), ext = png ? "png" : lower.matches(".*\\.(jpe?g|heic)$") ? name.substring(name.lastIndexOf('.') + 1) : "png";
        File out = unique(dir, base + "_" + orig.length() + "." + ext, names);          // Samsung: <base>_<originalSize>.<ext>
        try (OutputStream os = new FileOutputStream(out)) { s.compress(png || ext.equals("png") ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 100, os); }
        if (!png && !ext.equals("png")) copyExif(orig, out);
        orig.delete();
        it.file = out; it.size = out.length(); return it;
    }
    private static Item track(Context ctx, Uri u, File dir, Set<String> names) throws Exception {
        String name = displayName(ctx, u); if (name == null) return null;
        File f = unique(dir, name, names); copy(ctx, u, f);
        if (f.length() == 0) { f.delete(); return null; }
        Item it = new Item(); it.file = f; it.size = f.length(); it.filename = "/storage/emulated/0/Music/" + f.getName();
        try (MediaMetadataRetriever m = new MediaMetadataRetriever()) {
            m.setDataSource(f.getPath()); it.title = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
        } catch (Exception ignored) {}
        if (it.title == null || it.title.isEmpty()) it.title = name.replaceAll("\\.[^.]*$", "");
        return it;
    }
    private static void copyExif(File from, File to) {
        try {
            ExifInterface a = new ExifInterface(from.getPath()), b = new ExifInterface(to.getPath());
            for (String tag : new String[]{ ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_ORIENTATION,
                    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
                    ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF }) {
                String v = a.getAttribute(tag); if (v != null) b.setAttribute(tag, v);
            }
            b.saveAttributes();
        } catch (Exception e) { Log.d(TAG, "exif: " + e); }
    }
    private static File unique(File dir, String name, Set<String> names) {
        String n = name; int k = 1;
        while (!names.add(n)) n = name.replaceAll("(\\.[^.]*)?$", "_" + (k++) + "$1");   // _1, _2 within a batch
        return new File(dir, n);
    }
    private static String displayName(Context ctx, Uri u) {
        try (Cursor c = ctx.getContentResolver().query(u, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return u.getLastPathSegment();
    }
    private static void copy(Context ctx, Uri u, File f) throws Exception {
        try (InputStream in = ctx.getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[65536]; int r; while ((r = in.read(b)) > 0) out.write(b, 0, r);
        }
    }
}
