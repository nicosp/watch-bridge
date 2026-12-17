package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import io.github.nicosp.watchbridge.services.LbsCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.util.ArrayList;
import java.util.List;

/**
 * Phone location for the watch (/system/lbs-server), as SALbsServerLocationInfoSender, on the
 * platform LocationManager (no Play Services): method 1 = GPS, 2 = network (or the platform fused
 * provider when there is no network provider). Spec: docs/services/location/LOCATION.md.
 */
final class LocationBridge {
    private static final String TAG = "LocationBridge";
    private static HandlerThread thread; private static Handler h;
    private static final Listener[] listeners = new Listener[3];
    private static final List<LbsCodec.Fix> batch = new ArrayList<>();
    private static int batchingS; private static Runnable flush;
    private LocationBridge() {}

    static String provider(Context ctx, int method) {
        LocationManager lm = ctx.getSystemService(LocationManager.class); if (lm == null) return null;
        List<String> all = lm.getAllProviders();
        if (method == LbsCodec.GPS) return all.contains(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER : null;
        if (all.contains(LocationManager.NETWORK_PROVIDER)) return LocationManager.NETWORK_PROVIDER;
        return all.contains(LocationManager.FUSED_PROVIDER) ? LocationManager.FUSED_PROVIDER : null;
    }
    /** checkPreCondition: 4 no provider, 2 disabled (also: sharing switched off), 3 enabled. */
    static int state(Context ctx, int method) {
        String p = provider(ctx, method); if (p == null) return LbsCodec.R_NO_SERVICE;
        if (!Features.enabled(ctx, WatchRouter.P_LBS)) return LbsCodec.R_DISABLED;
        LocationManager lm = ctx.getSystemService(LocationManager.class);
        return lm.isProviderEnabled(p) ? LbsCodec.R_ENABLED : LbsCodec.R_DISABLED;
    }
    static boolean permitted(Context ctx, int method) {
        String perm = method == LbsCodec.GPS ? Manifest.permission.ACCESS_FINE_LOCATION : Manifest.permission.ACCESS_COARSE_LOCATION;
        return ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
            && Features.enabled(ctx, WatchRouter.P_LBS);
    }
    static synchronized boolean tracking(int method) { return method >= 1 && method <= 2 && listeners[method] != null; }

    static synchronized void start(Context ctx, int method, int intervalS, int batchS) {
        if (tracking(method)) return;
        String p = provider(ctx, method); if (p == null) return;
        if (thread == null) { thread = new HandlerThread("lbs"); thread.start(); h = new Handler(thread.getLooper()); }
        WatchService.locationInUse(true);
        Listener l = new Listener(method); listeners[method] = l;
        int minS = method == LbsCodec.GPS ? 1 : 5;                        // our clamp (Samsung has none)
        long ms = Math.max(minS, intervalS) * (method == LbsCodec.GPS ? 1003L : 1000L);   // Samsung's 1003 for GPS
        try { ctx.getSystemService(LocationManager.class).requestLocationUpdates(p, ms, 0f, l, h.getLooper()); Log.i(TAG, "tracking " + p + " every " + ms + " ms"); }
        catch (SecurityException e) { listeners[method] = null; Log.w(TAG, "location permission: " + e.getMessage()); }
        if (batchS > 0) setBatching(batchS);
    }
    static synchronized void stop(Context ctx, int method) {
        Listener l = tracking(method) ? listeners[method] : null; if (l == null) return;
        ctx.getSystemService(LocationManager.class).removeUpdates(l); listeners[method] = null;
        // Send only fixes still waiting: the watch stops tracking and then closes the service, so an
        // empty batch made the phone open it again and the watch refused (FINDINGS §72).
        if (!batch.isEmpty()) flushNow();
        if (!tracking(1) && !tracking(2)) { stopBatching(); WatchService.locationInUse(false); }
        Log.i(TAG, "stopped method " + method + " after " + l.fixes + " fix(es)");
    }
    static synchronized void stopAll(Context ctx) { stop(ctx, 1); stop(ctx, 2); }
    static synchronized void changeInterval(Context ctx, int method, int intervalS) {
        if (!tracking(method)) return; int b = batchingS;
        stop(ctx, method); start(ctx, method, intervalS, b);
    }
    /** Timer fires immediately, then every batchingS (as Samsung); 0 = single fixes. */
    static synchronized void setBatching(int s) {
        flushNow();
        if (h != null && flush != null) h.removeCallbacks(flush);
        batchingS = Math.min(Math.max(0, s), 3600);
        if (batchingS == 0 || h == null) { flush = null; return; }
        flush = new Runnable() { public void run() { flushNow(); if (flush == this) h.postDelayed(this, batchingS * 1000L); } };
        h.post(flush);
    }
    /** Batching off without a last flush (stop has sent what was waiting). */
    private static synchronized void stopBatching() {
        if (h != null && flush != null) h.removeCallbacks(flush);
        flush = null; batchingS = 0;
    }
    private static synchronized void flushNow() {
        if (batchingS == 0 && batch.isEmpty()) return;
        Context ctx = WatchService.appContext();
        boolean enabled = ctx != null && (state(ctx, 1) == LbsCodec.R_ENABLED || state(ctx, 2) == LbsCodec.R_ENABLED);
        send(LbsCodec.batch(new ArrayList<>(batch), enabled)); batch.clear();
    }
    private static void send(byte[] m) {
        ServiceChannel ch = WatchService.lbsChannel();
        if (ch == null) { Log.i(TAG, "(no watch connected) location message not delivered (" + m.length + " bytes)"); return; }
        try { ch.send(m); } catch (Exception e) { Log.d(TAG, "send: " + e.getMessage()); }
    }

    private static final class Listener implements LocationListener {
        final int method; int fixes; Listener(int m) { method = m; }
        @Override public void onLocationChanged(Location l) {
            if (fixes++ == 0) Log.i(TAG, "first " + l.getProvider() + " fix for the watch (accuracy " + Math.round(l.getAccuracy()) + " m)");   // never the position
            LbsCodec.Fix f = new LbsCodec.Fix(method, l.getTime(), l.getLatitude(), l.getLongitude(), l.getAltitude(), l.getSpeed(), l.getBearing(), l.getAccuracy());
            synchronized (LocationBridge.class) { if (batchingS > 0) { batch.add(f); return; } }
            send(LbsCodec.fix(f));
        }
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    }
}
