package io.github.nicosp.watchbridge.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * The watch's "take the call" button (TakeCall, FINDINGS §80): moves the call's sound to the watch.
 * Android binds this during calls when the app may manage ongoing calls, which the companion "watch"
 * role includes on newer phones; without that it never runs. It has no screen and looks only at
 * whether there is a call and where its sound is.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")                                         // CallAudioState: the replacements need API 34
public final class CallAudioService extends InCallService {
    private static final String TAG = "CallAudio";
    private final TakeCall button = new TakeCall();
    private final BroadcastReceiver watchSound = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            if (d == null || !Features.enabled(c, WatchRouter.P_CALL)) return;
            CallAudioState s = getCallAudioState();
            boolean there = s != null && s.getRoute() == CallAudioState.ROUTE_BLUETOOTH && d.equals(s.getActiveBluetoothDevice());
            if (!button.asked(i.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1), i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1),
                    d.getAddress().equalsIgnoreCase(WatchStore.lastUsed(c)), inCall(), there, SystemClock.elapsedRealtime())) return;
            Log.i(TAG, "the watch takes the call: moving its sound there");
            try { requestBluetoothAudio(d); } catch (Exception e) { Log.w(TAG, "call sound to the watch: " + e); }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        // only Android's Bluetooth can send this one, and it isn't the "system" that a not exported receiver hears
        registerReceiver(watchSound, new IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED), Context.RECEIVER_EXPORTED);
        Log.i(TAG, "in a call: listening for the watch's button");
    }
    @Override public void onDestroy() { unregisterReceiver(watchSound); super.onDestroy(); }

    /** A call that is going on: not one that only rings. */
    private boolean inCall() {
        for (Call c : getCalls()) switch (c.getDetails().getState()) {
            case Call.STATE_ACTIVE: case Call.STATE_DIALING: case Call.STATE_HOLDING: return true;
            default: break;
        }
        return false;
    }
}
