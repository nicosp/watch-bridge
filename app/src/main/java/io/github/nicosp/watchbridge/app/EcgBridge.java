package io.github.nicosp.watchbridge.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.util.List;

/**
 * The phone's end of the watch's ECG app (docs/services/ECG.md), in place of Samsung Health Monitor:
 * EcgProtocol.Phone with the user's consent (EcgConsent), storage (EcgStore), a notification, and
 * Health Connect when turned on. Logs never contain health data or the date of birth.
 */
final class EcgBridge {
    private static final String TAG = "EcgBridge";
    private static volatile EcgProtocol.Phone phone;
    /** EcgActivity, while shown: refresh when recordings arrive. */
    static volatile Runnable listUi;
    private EcgBridge() {}

    /** A message from the watch (reader thread). */
    static void onMessage(Context ctx, byte[] m) {
        EcgProtocol.Phone p = phone;
        if (p == null) phone = p = new EcgProtocol.Phone(host(ctx.getApplicationContext()));
        try { p.onMessage(m); } catch (Exception x) { Log.w(TAG, "ECG message: " + x); }
    }

    private static EcgProtocol.Phone.Host host(Context ctx) {
        return new EcgProtocol.Phone.Host() {
            public boolean active() { return Consent.ECG.active(ctx); }
            public int[] dob() { return Consent.ECG.dob(ctx); }
            public boolean oldEnough() { return Consent.ECG.oldEnough(ctx); }
            public boolean leftWrist() { return EcgConsent.leftWrist(ctx); }
            public boolean store(Recording r) throws Exception { return EcgStore.save(ctx, r); }
            public String phoneModel() { return Build.MODEL; }
            public void log(String m) { Log.i(TAG, m); }
            public void send(byte[] message) {
                ServiceChannel ch = WatchService.channelFor(EcgProtocol.PROFILE);
                if (ch != null) ch.send(message); else Log.w(TAG, "no ECG service on the connection");
            }
            public void received(List<Recording> added, List<Recording> all) {
                if (Consent.ECG.healthConnect(ctx)) EcgHealthConnect.saveNew(ctx, added);
                Intent open = added.size() == 1
                    ? new Intent(ctx, EcgRecordingActivity.class).putExtra(EcgRecordingActivity.EXTRA_ID, EcgStore.id(added.get(0)))
                    : new Intent(ctx, EcgActivity.class);
                // a request code per recording, so an older notification still opens its own recording
                int req = added.size() == 1 ? EcgStore.id(added.get(0)).hashCode() : 0x4ec7;
                PendingIntent tap = PendingIntent.getActivity(ctx, req, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Notify.post(ctx, ctx.getString(R.string.ecg_received_title),
                    added.size() == 1 ? ctx.getString(R.string.ecg_received_one) : ctx.getString(R.string.ecg_received_many, added.size()), tap);
                Runnable ui = listUi; if (ui != null) ui.run();
            }
        };
    }
}
