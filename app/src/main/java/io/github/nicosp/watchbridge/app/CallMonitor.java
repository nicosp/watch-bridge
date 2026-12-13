package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.SaCallCodec;

/**
 * Phone call state -> the watch call screen (channel 104), as the plugin:
 * "ringing" ("waiting" if another call is active), "offhook", "idle", with the
 * number and "acceptable" (= we hold ANSWER_PHONE_CALLS, so the watch may offer Answer).
 * Call AUDIO is standard Bluetooth HFP; this only drives the on-watch call screen.
 */
public class CallMonitor extends BroadcastReceiver {
    private static final String TAG = "CallMonitor";
    private static String last = TelephonyManager.EXTRA_STATE_IDLE;

    @Override public void onReceive(Context ctx, Intent intent) {
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        String number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        String wire;
        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state))
            wire = TelephonyManager.EXTRA_STATE_OFFHOOK.equals(last) ? SaCallCodec.STATE_WAITING : SaCallCodec.STATE_RINGING;
        else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) wire = SaCallCodec.STATE_OFFHOOK;
        else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) wire = SaCallCodec.STATE_IDLE;
        else return;
        if (state != null) last = state;
        if (!SaCallCodec.STATE_RINGING.equals(wire) && !SaCallCodec.STATE_WAITING.equals(wire)) RingerMute.restore(ctx);   // answered or ended
        ServiceChannel ch = WatchService.callChannel();
        if (ch == null) return;
        boolean acceptable = ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED;
        ch.send(SaCallCodec.callStateChange(wire, number, acceptable));
        Log.i(TAG, "call state -> watch: " + wire);
    }
}
