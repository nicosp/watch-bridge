// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.bluetooth.BluetoothAssignedNumbers;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.R;

/**
 * Test (developer options): the phone's default voice assistant through the watch's microphone
 * and speaker, over Bluetooth call audio (tizen/assistant-test/README.md).
 *
 * The watch asking with AT+BVRA=1 is not enough: Android then opens the assistant and waits for
 * it to take the Bluetooth link, which the assistant doesn't, so the phone answers ERROR and the
 * assistant listens on the phone's microphone (tried 2026-12-16). Nor can Watch Bridge start
 * voice recognition towards the watch: the Watch3 doesn't list it among its hands-free features
 * (AT+BRSF=695, no bit 3), so Android refuses ("voice recognition not supported on the device").
 * So Watch Bridge opens the call-audio link itself: it puts the phone's audio in communication
 * mode (as a VoIP call does, so playback follows the call route) and makes the watch's Bluetooth
 * call audio the communication device, which opens the link; once it is up it opens the
 * assistant. Voice recognition is still asked for first, for watches that list it. It is all
 * undone after STOP_AFTER_MS, or by stop().
 *
 * Trigger from the watch: a vendor AT command Android hands to apps, AT+XEVENT=WATCHBRIDGE,ASSIST
 * (or ,STOP), sent through the watch's hands-free agent by the watch app in tizen/assistant-test.
 */
final class AssistantBridge {
    private static final String TAG = "Assistant";
    /** The vendor AT command Android hands to apps under Plantronics' id (hidden in the SDK as
     *  BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_XEVENT). */
    static final String XEVENT = "+XEVENT";
    static final String XEVENT_TAG = "WATCHBRIDGE";
    /** How long the call-audio link stays up: one question and its answer. */
    static final long STOP_AFTER_MS = 30_000;
    /** How long to wait for the call-audio link before opening the assistant anyway. */
    private static final long LINK_WAIT_MS = 4_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static BluetoothDevice active;
    private static boolean voiceRecognition;          // startVoiceRecognition was accepted
    private static int savedMode = AudioManager.MODE_NORMAL;
    private static BroadcastReceiver audioReceiver;
    private static Runnable pendingLaunch, pendingStop;

    private AssistantBridge() {}

    static boolean enabled(Context c) { return c.getSharedPreferences("compat", Context.MODE_PRIVATE).getBoolean("assistant_test", false); }
    static void setEnabled(Context c, boolean on) { c.getSharedPreferences("compat", Context.MODE_PRIVATE).edit().putBoolean("assistant_test", on).apply(); }

    /** Starts the assistant through the watch. Returns null when started, else why not (shown to the user). */
    static synchronized String start(Context ctx) {
        Context c = ctx.getApplicationContext();
        BluetoothHeadset h = Diag.headset(c);
        if (h == null) return c.getString(R.string.assist_no_headset);
        BluetoothDevice d = watch(c, h);
        if (d == null) return c.getString(R.string.assist_no_call_audio);
        stopLocked(c, "restart");
        try { voiceRecognition = h.startVoiceRecognition(d); } catch (SecurityException e) { return c.getString(R.string.assist_no_permission); }
        Log.i(TAG, "startVoiceRecognition to the watch: " + voiceRecognition + (voiceRecognition ? "" : " (the watch may not list it: see the phone's log)"));
        AudioManager am = c.getSystemService(AudioManager.class);
        AudioDeviceInfo sco = null;
        if (am != null) for (AudioDeviceInfo i : am.getAvailableCommunicationDevices())
            if (i.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && d.getAddress().equalsIgnoreCase(i.getAddress())) sco = i;
        if (sco == null) {
            Log.w(TAG, "Android doesn't offer the watch's call audio as a communication device");
            if (!voiceRecognition) return c.getString(R.string.assist_refused);
        }
        active = d;
        if (am != null && sco != null) {
            savedMode = am.getMode();
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            Log.i(TAG, "audio mode: communication (was " + savedMode + "); watch as communication device: " + am.setCommunicationDevice(sco));
        }
        pendingLaunch = () -> launch(c, "call audio didn't come up within " + LINK_WAIT_MS + " ms");
        audioReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                BluetoothDevice dev = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                if (dev == null || active == null || !dev.getAddress().equals(active.getAddress())) return;
                int st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                Log.i(TAG, "call audio to the watch: " + audioState(i.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1)) + " -> " + audioState(st));
                if (st == BluetoothHeadset.STATE_AUDIO_CONNECTED) launch(c, "call audio is up");
                else if (st == BluetoothHeadset.STATE_AUDIO_DISCONNECTED && pendingLaunch == null) stop(c, "call audio went down");
            }
        };
        c.registerReceiver(audioReceiver, new IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED));
        MAIN.postDelayed(pendingLaunch, LINK_WAIT_MS);
        pendingStop = () -> stop(c, "time limit");
        MAIN.postDelayed(pendingStop, STOP_AFTER_MS);
        return null;
    }

    static synchronized void stop(Context ctx, String why) { stopLocked(ctx.getApplicationContext(), why); }

    private static void stopLocked(Context c, String why) {
        if (pendingLaunch != null) { MAIN.removeCallbacks(pendingLaunch); pendingLaunch = null; }
        if (pendingStop != null) { MAIN.removeCallbacks(pendingStop); pendingStop = null; }
        if (audioReceiver != null) { try { c.unregisterReceiver(audioReceiver); } catch (IllegalArgumentException ignored) {} audioReceiver = null; }
        if (active == null) return;
        Log.i(TAG, "stopping (" + why + ")");
        BluetoothHeadset h = Diag.headset(c);
        if (voiceRecognition) {
            try { if (h != null) Log.i(TAG, "stopVoiceRecognition: " + h.stopVoiceRecognition(active)); }
            catch (SecurityException e) { Log.w(TAG, "stopVoiceRecognition: " + e); }
        }
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am != null) { am.clearCommunicationDevice(); am.setMode(savedMode); }
        voiceRecognition = false;
        active = null;
    }

    /** The call audio is up (or the wait ran out): open the assistant. */
    private static synchronized void launch(Context c, String why) {
        if (pendingLaunch == null) return;                                   // already launched, or stopped
        MAIN.removeCallbacks(pendingLaunch); pendingLaunch = null;
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am != null) {
            AudioDeviceInfo cd = am.getCommunicationDevice();
            Log.i(TAG, "communication device now: " + (cd == null ? "none" : cd.getType() + " " + cd.getAddress()) + ", mode " + am.getMode());
        }
        Intent i = new Intent(Intent.ACTION_VOICE_COMMAND);
        Log.i(TAG, "opening the voice assistant (" + why + ")");
        if (!ContextLauncher.openOther(c, i, 0x5A55, "the voice assistant")) {
            Log.w(TAG, "no voice assistant on this phone");
            stopLocked(c, "no assistant");
        }
    }

    /** The remembered watch whose hands-free (call audio) link is up, or null. */
    private static BluetoothDevice watch(Context c, BluetoothHeadset h) {
        try {
            String addr = WatchService.connectedAddress();
            for (BluetoothDevice d : h.getConnectedDevices())
                if (addr != null ? d.getAddress().equals(addr) : WatchStore.remembered(c).contains(d.getAddress())) return d;
        } catch (SecurityException e) { Log.w(TAG, "hands-free devices: " + e); }
        return null;
    }

    // ---- the trigger from the watch: AT+XEVENT=WATCHBRIDGE,ASSIST|STOP

    /** The filter for WatchService: Android hands +XEVENT to apps under Plantronics' company id. */
    static IntentFilter vendorEventFilter() {
        IntentFilter f = new IntentFilter(BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT);
        f.addCategory(BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY + "." + BluetoothAssignedNumbers.PLANTRONICS);
        return f;
    }

    /** WatchService's receiver for vendorEventFilter(). */
    static void onVendorEvent(Context c, Intent i) {
        BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        if (d == null || !WatchStore.remembered(c).contains(d.getAddress())) return;
        String cmd = i.getStringExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD);
        Object[] args = (Object[]) i.getSerializableExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS, Object[].class);
        String what = verb(cmd, args);
        if (what == null) return;                                            // another +XEVENT (a Plantronics headset's)
        Log.i(TAG, "watch asked: " + what + (enabled(c) ? "" : " (ignored: the test is off in developer options)"));
        if (!enabled(c)) return;
        if (what.equals("ASSIST")) {
            String err = start(c);
            if (err != null) { Log.w(TAG, "not started: " + err); Notify.post(c, c.getString(R.string.assist_title), err); }
        } else if (what.equals("STOP")) stop(c, "the watch asked");
    }

    /** "ASSIST" or "STOP" for +XEVENT=WATCHBRIDGE,<verb>; null for anything else. */
    static String verb(String cmd, Object[] args) {
        if (!XEVENT.equals(cmd) || args == null || args.length < 2) return null;
        if (!XEVENT_TAG.equals(String.valueOf(args[0]))) return null;
        String v = String.valueOf(args[1]);
        return v.equals("ASSIST") || v.equals("STOP") ? v : null;
    }

    private static String audioState(int s) {
        switch (s) {
            case BluetoothHeadset.STATE_AUDIO_CONNECTED: return "up";
            case BluetoothHeadset.STATE_AUDIO_CONNECTING: return "coming up";
            case BluetoothHeadset.STATE_AUDIO_DISCONNECTED: return "down";
            default: return String.valueOf(s);
        }
    }
}
