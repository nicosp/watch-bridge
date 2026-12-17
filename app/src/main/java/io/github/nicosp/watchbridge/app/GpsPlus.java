package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Random;

import io.github.nicosp.watchbridge.services.LbsCodec;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * GPS assistance data for the watch (lbs-gps-plus, docs/services/location/LOCATION.md): the GNSS chip
 * vendor's public file, fetched over the phone's network as Samsung does and sent to the watch by
 * file transfer. It helps the watch's own GPS find a position quickly. The watch asks on every
 * connect, so a file is reused for a few hours rather than downloaded each time.
 */
final class GpsPlus {
    private static final String TAG = "GpsPlus";
    private static final long FRESH_MS = 6 * 3600_000L;
    private static final int MAX_BYTES = 1 << 20;
    private GpsPlus() {}

    static File file(Context ctx, int method) {
        return new File(new File(ctx.getFilesDir(), "gpsplus/" + method), LbsCodec.GPS_PLUS_FILE);
    }

    /** LbsCodec.GP_OK when file(method) holds fresh data, else the reason for the watch. */
    static int download(Context ctx, int method, int timeoutS) {
        String[] urls = LbsCodec.gpsPlusUrls(method);
        if (urls == null) { Log.w(TAG, "the watch asked for an unknown GPS chip type " + method); return LbsCodec.GP_UNAVAILABLE; }
        File f = file(ctx, method);
        long age = System.currentTimeMillis() - f.lastModified();
        if (f.length() > 0 && age >= 0 && age < FRESH_MS) {
            Log.i(TAG, "GPS assistance for chip type " + method + ": reusing the file from " + age / 60_000 + " min ago");
            return LbsCodec.GP_OK;
        }
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        if (cm == null || cm.getActiveNetwork() == null) { Log.i(TAG, "GPS assistance: the phone has no network"); return LbsCodec.GP_NO_NETWORK; }
        long deadline = System.currentTimeMillis() + Math.max(5, timeoutS) * 1000L;
        int start = new Random().nextInt(urls.length);                      // as Samsung: a random server first, each once
        for (int i = 0; i < urls.length; i++) {
            String u = urls[(start + i) % urls.length];
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) break;
            try {
                byte[] b = fetch(u, (int) Math.min(left, 20_000));
                if (b == null) continue;
                f.getParentFile().mkdirs();
                File tmp = new File(f.getPath() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(b); }
                if (!tmp.renameTo(f)) throw new IOException("could not save " + f.getName());
                Log.i(TAG, "GPS assistance for chip type " + method + ": " + b.length + " B from " + new URL(u).getHost());
                return LbsCodec.GP_OK;
            } catch (IOException e) { Log.w(TAG, "GPS assistance from " + u + ": " + e); }
        }
        return System.currentTimeMillis() >= deadline ? LbsCodec.GP_TIMEOUT : LbsCodec.GP_UNAVAILABLE;
    }

    private static byte[] fetch(String url, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs); c.setReadTimeout(timeoutMs);
            int code = c.getResponseCode();
            if (code != 200) { Log.w(TAG, "GPS assistance from " + url + ": HTTP " + code); return null; }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) != -1; ) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException("larger than " + MAX_BYTES + " B");
                }
            }
            return out.size() > 0 ? out.toByteArray() : null;
        } finally { c.disconnect(); }
    }

    /**
     * The watch accepts gpsPlus.dat only once its location service has handled our
     * lbs-gps-plus-rsp, which sets its "ready to receive" flag; until then it refuses the file
     * with reason 9, and then drops the request. The answer and the file go to different services
     * on the watch, so an offer 1-27 ms after the answer was refused on a real Watch3 and one 55 ms
     * after was accepted (FINDINGS §72). Once the flag is set the watch has no deadline for the
     * file, so wait before offering it. Samsung's phone offers it at once, but through the
     * Samsung Accessory app, which adds a delay of its own.
     */
    static final long OFFER_DELAY_MS = 500;

    /** Send the downloaded file on /system/lbs-server, as Samsung's SAFileTransfer.send(peer, path). */
    static void send(Context ctx, int method) {
        sleepQuietly(OFFER_DELAY_MS);
        File f = file(ctx, method);
        SaftHub.send(WatchRouter.P_LBS, f, f.getPath(), new Saft.SendListener() {
            public void done(boolean ok, int reason) {
                if (ok) Log.i(TAG, "GPS assistance sent to the watch (" + f.length() + " B)");
                else Log.w(TAG, "GPS assistance not sent: file transfer reason " + reason);
            }
        });
    }
    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
