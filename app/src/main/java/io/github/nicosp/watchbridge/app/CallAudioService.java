package io.github.nicosp.watchbridge.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.os.SystemClock;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.util.Log;

import io.github.nicosp.watchbridge.services.WatchRouter;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Gives a call's sound back to the watch after its link dropped (CallAudioKeeper). Android binds this
 * during calls when the app may manage ongoing calls, which the companion "watch" role includes
 * (Android 14 or later); without that it never runs. It has no screen and looks only at the sound.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")                                         // CallAudioState: the replacements need API 34
public final class CallAudioService extends InCallService {
    private static final String TAG = "CallAudio";
    private final CallAudioKeeper keeper = new CallAudioKeeper();

    @Override public void onCreate() { super.onCreate(); Log.i(TAG, "following the call's sound"); }
    @Override public void onCallRemoved(Call call) { super.onCallRemoved(call); if (getCalls().isEmpty()) keeper.ended(); }

    @Override public void onCallAudioStateChanged(CallAudioState s) {
        super.onCallAudioStateChanged(s);
        String watch = WatchStore.lastUsed(this);
        if (s == null || watch == null || !Features.enabled(this, WatchRouter.P_CALL)) return;
        watch = watch.toUpperCase(Locale.ROOT);
        Set<String> devices = new HashSet<>(); BluetoothDevice onWrist = null;
        for (BluetoothDevice d : s.getSupportedBluetoothDevices()) { devices.add(d.getAddress()); if (watch.equals(d.getAddress())) onWrist = d; }
        BluetoothDevice active = s.getActiveBluetoothDevice();
        String route = s.getRoute() == CallAudioState.ROUTE_BLUETOOTH ? (active == null ? "bluetooth" : active.getAddress()) : CallAudioState.audioRouteToString(s.getRoute());
        if (!keeper.changed(watch, route, devices, SystemClock.elapsedRealtime())) return;
        Log.i(TAG, "the watch is back: giving it the call's sound");
        try { requestBluetoothAudio(onWrist); } catch (Exception e) { Log.w(TAG, "call sound to the watch: " + e); }
    }
}
