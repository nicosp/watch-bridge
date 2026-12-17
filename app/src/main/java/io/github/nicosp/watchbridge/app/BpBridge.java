package io.github.nicosp.watchbridge.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.BpProtocol.Reading;
import io.github.nicosp.watchbridge.services.BpProtocol.WatchInfo;

import org.json.JSONObject;

import java.util.List;

/**
 * The phone's end of the watch's blood-pressure app (docs/services/bp/BP.md, beta), in place of Samsung
 * Health Monitor: BpProtocol.Phone with the user's consent (BpConsent), storage (BpStore),
 * Health Connect when turned on, and the calibration screen. Logs never contain readings or the
 * date of birth.
 */
final class BpBridge {
    private static final String TAG = "BpBridge";
    private static volatile BpProtocol.Phone phone;
    /** BpActivity, while shown: refresh when readings or the watch's state arrive. */
    static volatile Runnable listUi;
    /** BpCalibrationActivity, while shown: the watch's answers to its requests. */
    interface Calibration { void response(String action, String result, JSONObject data); }
    static volatile Calibration calibrationUi;
    private BpBridge() {}

    static BpProtocol.Phone phone(Context ctx) {
        BpProtocol.Phone p = phone;
        if (p == null) synchronized (BpBridge.class) { if ((p = phone) == null) phone = p = new BpProtocol.Phone(host(ctx.getApplicationContext())); }
        return p;
    }
    /** A message from the watch (reader thread). */
    static void onMessage(Context ctx, byte[] m) {
        try { phone(ctx).onMessage(m); } catch (Exception x) { Log.w(TAG, "BP message: " + x); }
    }
    /** The BP service is open on the current connection. */
    static boolean connected() { return WatchService.channelFor(BpProtocol.PROFILE) != null; }

    private static BpProtocol.Phone.Host host(Context ctx) {
        return new BpProtocol.Phone.Host() {
            public boolean active() { return BpConsent.active(ctx); }
            public boolean store(Reading r) throws Exception { return BpStore.save(ctx, r); }
            public boolean storeCalibration(JSONObject raw) throws Exception { return BpStore.saveCalibration(ctx, raw); }
            public String phoneModel() { return Build.MODEL; }
            public void log(String m) { Log.i(TAG, m); }
            public void send(byte[] message) {
                ServiceChannel ch = WatchService.channelFor(BpProtocol.PROFILE);
                if (ch != null) ch.send(message); else Log.w(TAG, "no BP service on the connection");
            }
            public void watchInfo(WatchInfo w) { BpConsent.watchInfo(ctx, w); Runnable ui = listUi; if (ui != null) ui.run(); }
            public void response(String action, String result, JSONObject data) {
                Calibration c = calibrationUi;
                if (c != null) c.response(action, result, data);
                else Log.i(TAG, "answer with no calibration screen open: " + action + " " + result);
            }
            public void received(List<Reading> added) {
                if (BpConsent.healthConnect(ctx) && BpHealthConnect.permitted(ctx)) BpHealthConnect.write(ctx, added, null);
                PendingIntent tap = PendingIntent.getActivity(ctx, 0xb9, new Intent(ctx, BpActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Notify.post(ctx, ctx.getString(R.string.bp_received_title), ctx.getResources().getQuantityString(R.plurals.bp_received_text, added.size(), added.size()), tap);
                Runnable ui = listUi; if (ui != null) ui.run();
            }
        };
    }
}
