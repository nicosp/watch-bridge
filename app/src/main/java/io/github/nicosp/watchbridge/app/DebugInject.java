package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.Hex;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.WatchFaces;
import io.github.nicosp.watchbridge.services.ReminderSync;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.TimeZone;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Test hook: feed a message "from the watch" through the app's real router, with replies logged
 * instead of sent. Protected by android.permission.DUMP, so only the system and `adb shell` can
 * send it — no other app can. Usage:
 *   adb shell am broadcast -n io.github.nicosp.watchbridge/.app.DebugInject \
 *       --es profile /system/calendar --es json '{"msgId":"..."}'
 */
public final class DebugInject extends BroadcastReceiver {
    static byte[] unhex(String h) { return Hex.parseLenient(h); }
    static String hexOf(byte[] b, int max) { return Hex.of(b, max) + (b.length > max ? "... (" + b.length + " bytes)" : ""); }
    private static final String TAG = "WBInject";
    @Override public void onReceive(Context ctx, Intent i) {
        if (i.hasExtra("crash")) {                                       // --es crash main|event|show: test CrashLog and reports
            if ("show".equals(i.getStringExtra("crash"))) { for (String l : CrashLog.text(ctx).split("\n")) Log.i(TAG, "crashes: " + l); return; }
            if ("event".equals(i.getStringExtra("crash"))) CrashLog.event(ctx, "test event from DebugInject");
            else new Handler(Looper.getMainLooper()).post(() -> { throw new IllegalStateException("test crash from DebugInject"); });
            return;
        }
        if (i.hasExtra("findwatch")) {                                   // --es findwatch start|stop: ring the watch (find my watch)
            HostManagerSession hm = WatchService.hostManagerSession();
            if (hm == null) { Log.w(TAG, "findwatch: no watch connected"); return; }
            boolean start = "start".equals(i.getStringExtra("findwatch"));
            Log.i(TAG, "findwatch " + (start ? "start" : "stop") + ": sent " + WatchService.sendHostManager(start ? hm.findWatchStart(180) : hm.findWatchStop()));
            return;
        }
        if (i.hasExtra("all_rows")) {                                    // --es all_rows 1|0: the whole main screen without a watch (screen tests)
            boolean on = "1".equals(i.getStringExtra("all_rows"));
            ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean(MainActivity.ALL_ROWS, on).commit();
            Log.i(TAG, "all rows " + on); return;
        }
        if (i.hasExtra("remember_watch")) {                              // --es remember_watch AA:BB:CC:DD:EE:FF: a watch in use, not paired, with a contacts file it never got (screen tests)
            String addr = i.getStringExtra("remember_watch");
            WatchStore.remember(ctx, addr); WatchStore.setLastUsed(ctx, addr);
            ctx.getSharedPreferences("contacts", Context.MODE_PRIVATE).edit().putString("watch", addr).commit();
            File dir = new File(ctx.getExternalFilesDir(null), "send"); dir.mkdirs();
            try (FileWriter w = new FileWriter(new File(dir, "SAContactJSONFile1.zip"))) { w.write("x"); } catch (java.io.IOException e) { Log.w(TAG, "unsent file: " + e); }
            Log.i(TAG, "watch remembered"); return;
        }
        if (i.hasExtra("faces")) {                                       // --es faces '<ClockList>...' [--es current pkg]: the saved list; "" clears it
            String xml = i.getStringExtra("faces");
            if (xml == null || xml.isEmpty()) { FaceCache.forget(ctx, "debug"); FaceCache.afterPendingWrites(() -> Log.i(TAG, "faces cleared")); return; }
            WatchFaces f = new WatchFaces();
            f.setList(xml); f.setCurrent(i.getStringExtra("current"));
            String names = i.getStringExtra("icon_names"), data = i.getStringExtra("icon_data");   // --es icon_names 'a.png,b.png' --es icon_data '<b64>,<b64>' (ImageFileName in the list)
            if (names != null && data != null && !names.isEmpty())
                f.addIcons(Arrays.asList(names.split(",")), Arrays.asList(data.split(",")));
            FaceCache.saveLater(ctx, "debug", f);
            int n = f.list().size(); FaceCache.afterPendingWrites(() -> Log.i(TAG, "faces saved: " + n)); return;   // logged once written
        }
        if (i.hasExtra("ecg_reset")) {                                   // --es ecg_reset 1: consent withdrawn, recordings deleted (tests)
            Consent.ECG.withdraw(ctx); EcgStore.deleteAll(ctx);
            Log.i(TAG, "ecg reset; recordings " + EcgStore.count(ctx)); return;
        }
        if (i.hasExtra("ecg_export")) {                                  // --es ecg_export <id>: PDF and CSV into cache/ecg-test (tests)
            try {
                EcgProtocol.Recording r = EcgStore.load(ctx, i.getStringExtra("ecg_export"));
                if (r == null) { Log.w(TAG, "ecg export: no such recording"); return; }
                File d = new File(ctx.getCacheDir(), "ecg-test"); d.mkdirs();
                File pdf = new File(d, "t.pdf"), csv = new File(d, "t.csv");
                try (FileOutputStream o = new FileOutputStream(pdf)) { EcgExport.pdf(ctx, r, o); }
                try (FileOutputStream o = new FileOutputStream(csv)) { EcgExport.csv(r, o); }
                byte[] head = new byte[5];
                try (FileInputStream in = new FileInputStream(pdf)) { in.read(head); }
                int lines = new String(Files.readAllBytes(csv.toPath()), StandardCharsets.UTF_8).split("\n").length;
                Log.i(TAG, "ecg export: pdf " + pdf.length() + " bytes starts " + new String(head, StandardCharsets.US_ASCII) + ", csv " + lines + " lines");
                pdf.delete(); csv.delete();
            } catch (Exception x) { Log.w(TAG, "ecg export: " + x); }
            return;
        }
        if (i.hasExtra("ecg")) {                                         // --es ecg <id>: a synthetic 30 s recording "from the watch" (ECG.md)
            try {
                JSONArray wave = new JSONArray();
                for (int k = 0; k < 15000; k++) {                         // a made-up PQRST shape at 72 bpm, not a real ECG
                    double t = (k / 500.0) % (60.0 / 72);
                    double v = 0.12 * Math.exp(-Math.pow((t - 0.12) / 0.025, 2)) - 0.1 * Math.exp(-Math.pow((t - 0.2) / 0.008, 2))
                             + 1.1 * Math.exp(-Math.pow((t - 0.22) / 0.01, 2)) - 0.25 * Math.exp(-Math.pow((t - 0.24) / 0.008, 2))
                             + 0.3 * Math.exp(-Math.pow((t - 0.5) / 0.05, 2));
                    wave.put(Math.round(v * 1000) / 1000.0);
                }
                JSONObject rec = new JSONObject().put("datauuid", i.getStringExtra("ecg")).put("start_time", System.currentTimeMillis() - 30000)
                    .put("time_offset", TimeZone.getDefault().getOffset(System.currentTimeMillis())).put("sample_rate", 500.0).put("avg_hr", 72)
                    .put("classification", i.getIntExtra("classification", 1)).put("ecg_app_version", "debug").put("report", new JSONObject().put("value", wave).toString());
                EcgProtocol.Envelope e = new EcgProtocol.Envelope();
                e.sender = EcgProtocol.WATCH_ID; e.receiver = EcgProtocol.PHONE_ID; e.type = "DATA"; e.seq = 30;
                e.body = new JSONObject().put("message_info", new JSONObject().put("action", "SYNC_DATA").put("type", "REQUEST").put("id", 1))
                    .put("data", new JSONArray().put(new JSONObject().put("com.samsung.health.ecg", new JSONArray().put(rec))));
                EcgBridge.onMessage(ctx, e.toBytes());
                Log.i(TAG, "ecg injected; stored recordings: " + EcgStore.count(ctx));
            } catch (Exception x) { Log.w(TAG, "ecg: " + x); }
            return;
        }
        if (i.hasExtra("feature")) {                                     // --es feature <profile> --ez on true|false
            Features.set(ctx, i.getStringExtra("feature"), i.getBooleanExtra("on", true));
            Log.i(TAG, "feature " + i.getStringExtra("feature") + " = " + Features.enabled(ctx, i.getStringExtra("feature"))); return;
        }
        if (i.hasExtra("calllog")) {                                     // --es calllog initial|delta|upload
            String k = i.getStringExtra("calllog");
            if (k.equals("initial")) CallLogBridge.initialSync(ctx); else if (k.equals("delta")) CallLogBridge.delta(ctx);
            else new Thread(() -> { try {
                File f = new File(ctx.getCacheDir(), "up.dat");
                try (FileWriter w = new FileWriter(f)) { w.write(i.getStringExtra("json")); }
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
                    File d = new File(ctx.getCacheDir(), kind.equals("voice") ? "voicememo" : "gallery"); d.mkdirs();
                    File f = new File(d, kind.equals("voice") ? "Voice 001.m4a" : "watch_shot.png");
                    if (kind.equals("voice")) { try (FileOutputStream o = new FileOutputStream(f)) { o.write(new byte[]{ 0, 0, 0, 24, 'f', 't', 'y', 'p', 'M', '4', 'A', ' ' }); }
                        MediaSaver.expectVoice("/opt/usr/media/Voice 001.m4a", "hello from the watch"); MediaSaver.saveVoice(ctx, f); }
                    else { Bitmap b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
                        try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
                        MediaSaver.savePicture(ctx, f); }
                    Log.i(TAG, "savetest " + kind + " done");
                } catch (Exception e) { Log.w(TAG, "savetest: " + e); } finally { pr0.finish(); }
            }).start();
            return;
        }
        if (i.hasExtra("reminder_dump")) { ReminderBridge.dump(ctx); return; }
        if (i.hasExtra("reminder_push")) {                         // what the phone would push after Tasks.org changes (logged, not sent)
            PendingResult pr1 = goAsync();
            new Thread(() -> {
                try {
                    ReminderSync s = ReminderBridge.sync(ctx);
                    ReminderSync.Out o = s == null ? null : s.mobileUpdateInd(System.currentTimeMillis());
                    Log.i(TAG, "reminder push: " + (s == null ? "reminders off" : o == null ? "nothing changed" : new String(o.payload, StandardCharsets.UTF_8)));
                } catch (Exception e) { Log.w(TAG, "reminder push: " + e); } finally { pr1.finish(); }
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
