package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchRouter;

import java.nio.charset.StandardCharsets;

/**
 * Test hook: feed a message "from the watch" through the app's real router, with replies logged
 * instead of sent. Protected by android.permission.DUMP, so only the system and `adb shell` can
 * send it — no other app can. Usage:
 *   adb shell am broadcast -n io.github.nicosp.watchbridge/.app.DebugInject \
 *       --es profile /system/calendar --es json '{"msgId":"..."}'
 */
public final class DebugInject extends BroadcastReceiver {
    static byte[] unhex(String h) { h = h.replaceAll("[^0-9a-fA-F]", ""); byte[] b = new byte[h.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16); return b; }
    static String hexOf(byte[] b, int max) { StringBuilder s = new StringBuilder(); for (int i = 0; i < b.length && i < max; i++) s.append(String.format("%02x", b[i] & 0xFF)); if (b.length > max) s.append("... (").append(b.length).append(" bytes)"); return s.toString(); }
    private static final String TAG = "WBInject";
    @Override public void onReceive(Context ctx, Intent i) {
        if (i.hasExtra("crash")) {                                       // --es crash main|event|show: test CrashLog and reports
            if ("show".equals(i.getStringExtra("crash"))) { for (String l : CrashLog.text(ctx).split("\n")) Log.i(TAG, "crashes: " + l); return; }
            if ("event".equals(i.getStringExtra("crash"))) CrashLog.event(ctx, "test event from DebugInject");
            else new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { throw new IllegalStateException("test crash from DebugInject"); });
            return;
        }
        if (i.hasExtra("faces")) {                                       // --es faces '<ClockList>...' [--es current pkg]: the saved list; "" clears it
            String xml = i.getStringExtra("faces");
            if (xml == null || xml.isEmpty()) { FaceCache.forget(ctx, "debug"); Log.i(TAG, "faces cleared"); return; }
            io.github.nicosp.watchbridge.services.WatchFaces f = new io.github.nicosp.watchbridge.services.WatchFaces();
            f.setList(xml); f.setCurrent(i.getStringExtra("current"));
            FaceCache.saveLater(ctx, "debug", f); Log.i(TAG, "faces saved: " + f.list().size()); return;
        }
        if (i.hasExtra("feature")) {                                     // --es feature <profile> --ez on true|false
            Features.set(ctx, i.getStringExtra("feature"), i.getBooleanExtra("on", true));
            Log.i(TAG, "feature " + i.getStringExtra("feature") + " = " + Features.enabled(ctx, i.getStringExtra("feature"))); return;
        }
        if (i.hasExtra("calllog")) {                                     // --es calllog initial|delta|upload
            String k = i.getStringExtra("calllog");
            if (k.equals("initial")) CallLogBridge.initialSync(ctx); else if (k.equals("delta")) CallLogBridge.delta(ctx);
            else new Thread(() -> { try {
                java.io.File f = new java.io.File(ctx.getCacheDir(), "up.dat");
                try (java.io.FileWriter w = new java.io.FileWriter(f)) { w.write(i.getStringExtra("json")); }
                CallLogBridge.upload(ctx, f);
            } catch (Exception e) { Log.w(TAG, "upload: " + e); } }).start();
            return;
        }
        if (i.hasExtra("contactsdump")) {                                // the initial contacts file we would send
            PendingResult pr1 = goAsync();
            new Thread(() -> { try { String j = ContactsBridge.debugInitialJson(ctx); for (int o = 0; o < j.length(); o += 3000) Log.i(TAG, "contacts: " + j.substring(o, Math.min(j.length(), o + 3000))); }
                catch (Exception e) { Log.w(TAG, "contactsdump: " + e); } finally { pr1.finish(); } }).start();
            return;
        }
        if (i.hasExtra("savetest")) {                                    // --es savetest voice|picture: run the real MediaStore saver
            String kind = i.getStringExtra("savetest"); PendingResult pr0 = goAsync();
            new Thread(() -> {
                try {
                    java.io.File d = new java.io.File(ctx.getCacheDir(), kind.equals("voice") ? "voicememo" : "gallery"); d.mkdirs();
                    java.io.File f = new java.io.File(d, kind.equals("voice") ? "Voice 001.m4a" : "watch_shot.png");
                    if (kind.equals("voice")) { try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(new byte[]{ 0, 0, 0, 24, 'f', 't', 'y', 'p', 'M', '4', 'A', ' ' }); }
                        MediaSaver.expectVoice("/opt/usr/media/Voice 001.m4a", "hello from the watch"); MediaSaver.saveVoice(ctx, f); }
                    else { android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888);
                        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o); }
                        MediaSaver.savePicture(ctx, f); }
                    Log.i(TAG, "savetest " + kind + " done");
                } catch (Exception e) { Log.w(TAG, "savetest: " + e); } finally { pr0.finish(); }
            }).start();
            return;
        }
        String profile = i.getStringExtra("profile"), json = i.getStringExtra("json"), hex = i.getStringExtra("hex");
        if (profile == null || (json == null && hex == null)) { Log.w(TAG, "need --es profile and --es json|hex"); return; }
        final byte[] payload = hex != null ? unhex(hex) : json.getBytes(StandardCharsets.UTF_8);
        PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                new WatchRouter(new WatchActions(ctx), new WatchRouter.Replier() {
                    @Override public void reply(String p, byte[] r) { reply(p, r, false); }
                    @Override public void reply(String p, byte[] r, boolean secure) {
                        Log.i(TAG, "reply " + p + (secure ? " (secure)" : "") + ": " + (r.length > 0 && (r[0] == '{' || r[0] == '[') ? new String(r, StandardCharsets.UTF_8) : hexOf(r, 64)));
                    }
                }).route(profile, payload);
                Log.i(TAG, "routed " + profile);
            } catch (Exception e) { Log.w(TAG, "route: " + e); }
            finally { pr.finish(); }
        }).start();
    }
}
