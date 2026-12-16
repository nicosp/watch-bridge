package io.github.nicosp.watchbridge.app;

import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.util.Log;

import io.github.nicosp.watchbridge.R;

/**
 * Developer-option test: a call of Watch Bridge's own ("self-managed", as calling apps make), used
 * only to get the watch's call audio when Android won't give it to an app directly.
 *
 * Android never makes a watch the active call-audio device by itself, and takes the role away when
 * a call ends ("Do not set hfp active for watch device", "release wearable watch active role");
 * without it AudioManager offers no call audio for the watch, and only privileged code can give it
 * back. Telecom is privileged: asked to route a call to a Bluetooth device, it makes that device
 * active and opens its call audio. So the call is placed, routed to the watch, and ended by
 * AssistantBridge when the assistant is done. See FINDINGS.md §77.
 */
public final class AssistantCall extends ConnectionService {
    private static final String TAG = "Assistant";
    private static final String ACCOUNT_ID = "assistant";
    private static AssistantConnection current;
    private static BluetoothDevice target;

    private static PhoneAccountHandle handle(Context c) {
        return new PhoneAccountHandle(new ComponentName(c, AssistantCall.class), ACCOUNT_ID);
    }

    /** Places the call, to be routed to d. Returns false when Telecom refuses. */
    static boolean place(Context c, BluetoothDevice d) {
        TelecomManager tm = c.getSystemService(TelecomManager.class);
        if (tm == null) return false;
        PhoneAccountHandle h = handle(c);
        try {
            tm.registerPhoneAccount(PhoneAccount.builder(h, c.getString(R.string.assist_title))
                    .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                    .addSupportedUriScheme(PhoneAccount.SCHEME_SIP).build());
            if (!tm.isOutgoingCallPermitted(h)) { Log.w(TAG, "Telecom doesn't permit a call now (another call?)"); return false; }
            target = d;
            Bundle extras = new Bundle();
            extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, h);
            tm.placeCall(Uri.fromParts(PhoneAccount.SCHEME_SIP, "assistant@watchbridge", null), extras);
            Log.i(TAG, "own call placed, to be routed to the watch");
            return true;
        } catch (SecurityException | IllegalArgumentException | UnsupportedOperationException e) {
            Log.w(TAG, "own call: " + e);
            target = null;
            return false;
        }
    }

    /** Ends the call, if there is one. */
    static void end() {
        AssistantConnection c = current;
        current = null;
        target = null;
        if (c == null) return;
        Log.i(TAG, "ending own call");
        c.setDisconnected(new DisconnectCause(DisconnectCause.LOCAL));
        c.destroy();
    }

    @Override public Connection onCreateOutgoingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        AssistantConnection c = new AssistantConnection();
        c.setAddress(request.getAddress(), TelecomManager.PRESENTATION_ALLOWED);
        c.setCallerDisplayName(getString(R.string.assist_title), TelecomManager.PRESENTATION_ALLOWED);
        c.setAudioModeIsVoip(true);
        c.setConnectionProperties(Connection.PROPERTY_SELF_MANAGED);
        c.setActive();
        current = c;
        Log.i(TAG, "own call active");
        return c;
    }

    @Override public void onCreateOutgoingConnectionFailed(PhoneAccountHandle account, ConnectionRequest request) {
        Log.w(TAG, "Telecom refused the own call");
        target = null;
        AssistantBridge.stop(this, "own call refused");
    }

    private static final class AssistantConnection extends Connection {
        private boolean asked;

        @SuppressWarnings("deprecation")   // CallEndpoint replaces these from API 34; minSdk is 33
        @Override public void onCallAudioStateChanged(CallAudioState s) {
            Log.i(TAG, "own call audio: route " + CallAudioState.audioRouteToString(s.getRoute())
                    + ", Bluetooth " + (s.getActiveBluetoothDevice() == null ? "none" : "the " + (s.getActiveBluetoothDevice().equals(target) ? "watch" : "other device"))
                    + ", supported " + s.getSupportedBluetoothDevices().size() + " Bluetooth device(s)");
            if (asked || target == null) return;
            for (BluetoothDevice d : s.getSupportedBluetoothDevices())
                if (d.getAddress().equals(target.getAddress())) {
                    asked = true;
                    Log.i(TAG, "asking Telecom for the watch's call audio");
                    requestBluetoothAudio(d);
                    return;
                }
        }

        @Override public void onDisconnect() { AssistantBridge.stop(null, "own call hung up"); }
        @Override public void onAbort() { AssistantBridge.stop(null, "own call aborted"); }
    }
}
