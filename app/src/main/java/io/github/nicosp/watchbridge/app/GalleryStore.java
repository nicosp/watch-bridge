package io.github.nicosp.watchbridge.app;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Shader;
import android.net.Uri;

import io.github.nicosp.watchbridge.services.WatchGallery;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The phone's copy of the photos in each photo face's gallery on the watch (WatchGallery), as
 * Samsung keeps one: files/watch-gallery/&lt;watch&gt;/&lt;gallery&gt;/&lt;name&gt;. It holds what was sent
 * from here and what the watch sent when its user added a photo there, minus deletions either way;
 * photos already on the watch before are not in it (the Watch3 can't list them).
 */
final class GalleryStore {
    private GalleryStore() {}

    static File dir(Context c, String watch, String clock) {
        String w = watch == null ? "watch" : watch.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        return new File(new File(new File(c.getFilesDir(), "watch-gallery"), w), clock);
    }
    /** The photos kept for a gallery, oldest first. */
    static List<File> list(Context c, String watch, String clock) {
        File[] f = dir(c, watch, clock).listFiles(x -> x.isFile() && WatchGallery.safeName(x.getName()));
        List<File> out = new ArrayList<>(f == null ? List.of() : Arrays.asList(f));
        out.sort((a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }
    static boolean save(Context c, String watch, String clock, String name, byte[] data) {
        if (!WatchGallery.knownClock(clock) || !WatchGallery.safeName(name)) return false;
        File d = dir(c, watch, clock);
        if (!d.isDirectory() && !d.mkdirs()) return false;
        File tmp = new File(d, "." + name + ".tmp"), f = new File(d, name);
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(data); }
        catch (IOException e) { tmp.delete(); return false; }
        return tmp.renameTo(f);
    }
    static void delete(Context c, String watch, String clock, List<String> names) {
        for (String n : names) if (WatchGallery.safeName(n)) new File(dir(c, watch, clock), n).delete();
    }

    /**
     * A photo as Samsung's crop screen makes it: the centre square, at most WatchGallery.MAX_SIDE on a
     * side, masked to a circle (transparent outside), PNG. Turned as the camera saved it.
     */
    static byte[] prepare(ContentResolver cr, Uri uri) throws IOException {
        Bitmap src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri), (dec, info, s) -> {
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth(), h = info.getSize().getHeight(), shortSide = Math.min(w, h);
            if (shortSide > WatchGallery.MAX_SIDE * 2) {                 // decode smaller: we keep at most 512 of the short side
                float k = WatchGallery.MAX_SIDE * 2f / shortSide;
                dec.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
            }
        });
        int side = Math.min(src.getWidth(), src.getHeight()), out = Math.min(side, WatchGallery.MAX_SIDE);
        Bitmap square = Bitmap.createBitmap(src, (src.getWidth() - side) / 2, (src.getHeight() - side) / 2, side, side);
        Bitmap scaled = Bitmap.createScaledBitmap(square, out, out, true);
        Bitmap round = Bitmap.createBitmap(out, out, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        new Canvas(round).drawCircle(out / 2f, out / 2f, out / 2f, p);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        round.compress(Bitmap.CompressFormat.PNG, 100, b);
        return b.toByteArray();
    }
}
