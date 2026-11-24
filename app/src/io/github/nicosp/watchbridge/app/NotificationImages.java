package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Pictures for forwarded notifications: app names and icons, bitmaps scaled as the watch wants them,
 * PNG bytes, and the per-connection cache of images the watch already has (sent once, then by URI).
 * Used only on NotificationForwarder's thread.
 */
final class NotificationImages {
    private NotificationImages() {}

    private static final Map<String, String> imageUris = new HashMap<>();   // png hash -> uri cached on the watch
    private static int imageCounter = 0;
    /** A new connection: the watch has none of our images. */
    static void reset() { imageUris.clear(); }

    static NotificationCodec.Image image(Bitmap b, boolean forceBytes) {
        byte[] p = png(b); if (p == null) return null;
        String h = Integer.toHexString(Arrays.hashCode(p)) + ":" + p.length;
        String uri = imageUris.get(h);
        if (uri != null && !forceBytes) return new NotificationCodec.Image(uri, null);   // the watch has it
        if (uri == null) { uri = NotificationCodec.URI_PREFIX + (++imageCounter); imageUris.put(h, uri); }
        return new NotificationCodec.Image(uri, p);
    }
    static Context packageContext(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        try { return ctx.createPackageContext(pkg, 0); } catch (Exception e) { return ctx; }   // Icon.loadDrawable resolves other apps itself
    }
    static String appName(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        if (ai != null) try { return ctx.getPackageManager().getApplicationLabel(ai).toString(); } catch (Exception ignored) {}
        return appName(ctx, pkg);
    }
    static Bitmap appIcon(Context ctx, String pkg, android.content.pm.ApplicationInfo ai) {
        if (ai != null) try { return drawableBitmap(ctx.getPackageManager().getApplicationIcon(ai), 144); } catch (Exception ignored) {}
        return appIcon(ctx, pkg);
    }
    static Bitmap capSize(Bitmap b, int max) {
        if (b == null || Math.max(b.getWidth(), b.getHeight()) <= max) return b;
        float k = (float) max / Math.max(b.getWidth(), b.getHeight());
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true);
    }
    static String appName(Context ctx, String pkg) {
        try { return ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(pkg, 0)).toString(); } catch (Exception e) { return pkg; }
    }
    static Bitmap appIcon(Context ctx, String pkg) { try { return drawableBitmap(ctx.getPackageManager().getApplicationIcon(pkg), 144); } catch (Exception e) { return null; } }
    static Bitmap drawableBitmap(Drawable d, int size) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable && size == 0 && ((BitmapDrawable) d).getBitmap() != null) return ((BitmapDrawable) d).getBitmap();
        int w = size > 0 ? size : Math.max(1, Math.min(d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : 96, 512));
        int h = size > 0 ? size : Math.max(1, Math.min(d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : 96, 512));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b);
        d.setBounds(0, 0, w, h); d.draw(c); return b;
    }
    static Bitmap scaleWidth(Bitmap b, int max) {
        if (b == null || b.getWidth() <= max) return b;
        return Bitmap.createScaledBitmap(b, max, Math.max(1, b.getHeight() * max / b.getWidth()), true);
    }
    static byte[] png(Bitmap b, int w, int h) { return b == null ? null : png(b.getWidth() == w && b.getHeight() == h ? b : Bitmap.createScaledBitmap(b, w, h, true)); }
    static byte[] png(Bitmap b) {
        if (b == null) return null;
        ByteArrayOutputStream o = new ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o); return o.toByteArray();
    }
}
