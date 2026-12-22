package io.github.nicosp.watchbridge.app;

import android.bluetooth.BluetoothHeadset;

/**
 * Recognises the watch's "take the call" button. The watch opens the call's sound link from its side;
 * Android closes it at once, since it never makes a watch the active device by itself, and tells apps
 * only that the watch's sound went from off to off. Nothing else is told that way during a call.
 */
final class TakeCall {
    /** Android tells each refusal twice, some 70 ms apart. */
    static final long ONCE_MS = 3_000;
    private long last = -ONCE_MS;

    /** From BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED: whether to give the watch the call's sound now. */
    boolean asked(int before, int now, boolean fromWatch, boolean inCall, boolean soundOnWatch, long time) {
        if (before != BluetoothHeadset.STATE_AUDIO_DISCONNECTED || now != BluetoothHeadset.STATE_AUDIO_DISCONNECTED) return false;
        if (!fromWatch || !inCall || soundOnWatch || time - last < ONCE_MS) return false;
        last = time; return true;
    }
}
