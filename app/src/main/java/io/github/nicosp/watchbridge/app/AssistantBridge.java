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
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import java.util.List;
import android.media.MediaRecorder;
import android.media.AudioRecordingConfiguration;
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
 * voice recognition towards the watch: Android refuses it ("voice recognition not supported on
 * the device") because the watch doesn't list it among its hands-free features. The Watch3 and
 * Gear S3 send AT+BRSF=695 (951 with HF indicators), without bit 3; the Gear S2 has no hands-free
 * client at all (FINDINGS.md §77). So Watch Bridge opens the call-audio link itself: it puts the
 * phone's audio in communication mode (as a VoIP call does, so playback follows the call route)
 * and makes the watch's Bluetooth call audio the communication device, which opens the link;
 * once it is up it opens the assistant. It is all undone after STOP_AFTER_MS, or by stop().
 *
 * Android opens the link with a "virtual voice call", and the watch closes call audio that a
 * non-Samsung phone opens within 1.6 s of a call it didn't dial or answer ("Unexpected SCO is
 * opened", tried with 0.0.28) unless the phone answered its AT+BSSF=8 at connect, which marks a
 * Samsung phone ("companion device"); the flag is used for nothing else. Android answers ERROR,
 * and apps may send only +ANDROID result codes, so the +BSSF answer goes as a second line inside
 * one (BSSF_REPLY): the watch splits results on CR LF and handles each line alone. The flag is
 * cleared at every hands-free connect, so it is sent before each start. See FINDINGS.md §77.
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
    /** The same through our own call, which Telecom routes to the watch first. */
    private static final long CALL_WAIT_MS = 8_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** "+ANDROID: 0", then a line the watch reads as Samsung's +BSSF answer. */
    static final String BSSF_REPLY = "0\r\n\r\n+BSSF:8";

    private static BluetoothDevice active;
    /** The call audio comes through our own call (AssistantCall): Telecom sets the audio mode. */
    private static boolean viaCall;
    /** The system opened the assistant (the watch's AT+BVRA=1): don't open another. */
    private static boolean systemOpened;
    private static Context app;
    private static int savedMode = AudioManager.MODE_NORMAL;
    private static BroadcastReceiver audioReceiver;
    private static Runnable pendingLaunch, pendingStop, pendingWait;
    private static AudioDeviceCallback deviceCallback;
    private static AudioManager.OnModeChangedListener modeListener;
    private static long lastModeLoss;
    private static int reopened, modeResets;
    /** AudioManager.MODE_ASSISTANT_CONVERSATION (a system API): the assistant's mode while it listens. */
    private static final int MODE_ASSISTANT_CONVERSATION = 7;
    private static final int REOPEN_MAX = 3;
    /** How long to wait, after the watch's voice request, for the assistant to start listening. */
    private static final int LISTEN_WAIT_MS = 4000;
    private static AudioManager.AudioRecordingCallback recordingCallback;
    /** How long to wait for the watch's voice request to make it the active call-audio device. */
    private static final long VOICE_REQUEST_WAIT_MS = 10_000;

    private AssistantBridge() {}

    static boolean enabled(Context c) { return c.getSharedPreferences("compat", Context.MODE_PRIVATE).getBoolean("assistant_test", false); }
    static void setEnabled(Context c, boolean on) { c.getSharedPreferences("compat", Context.MODE_PRIVATE).edit().putBoolean("assistant_test", on).apply(); }

    /** Starts the assistant through the watch. Returns null when started, else why not (shown to the user). */
    static String start(Context ctx) { return start(ctx, false); }

    /**
     * As start(ctx); afterVoiceRequest: from the watch, which sends AT+BVRA=1 right after this
     * request. For a headset's voice request Android opens the listening assistant and makes the
     * watch the active call-audio device; apps can do neither (Google's app takes VOICE_COMMAND
     * only from the system, and opens a search page for ASSIST). So here only the call audio is
     * opened, as soon as the watch is active: Android then moves the assistant's microphone input,
     * already running on the phone's microphone, to the watch (0.0.31's log).
     */
    static synchronized String start(Context ctx, boolean afterVoiceRequest) {
        Context c = ctx.getApplicationContext();
        BluetoothHeadset h = Diag.headset(c);
        if (h == null) return c.getString(R.string.assist_no_headset);
        BluetoothDevice d = watch(c, h);
        if (d == null) return c.getString(R.string.assist_no_call_audio);
        stopLocked(c, "restart");
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am == null) return c.getString(R.string.assist_refused);
        AudioDeviceInfo sco = watchSco(am, d);
        app = c;
        active = d;
        systemOpened = afterVoiceRequest;
        reopened = 0;
        modeResets = 0;
        try {
            Log.i(TAG, "companion answer (+BSSF) to the watch: " + h.sendVendorSpecificResultCode(d, BluetoothHeadset.VENDOR_RESULT_CODE_COMMAND_ANDROID, BSSF_REPLY));
        } catch (SecurityException | IllegalArgumentException e) { Log.w(TAG, "companion answer: " + e); }
        audioReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                BluetoothDevice dev = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                if (dev == null || active == null || !dev.getAddress().equals(active.getAddress())) return;
                int st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                Log.i(TAG, "call audio to the watch: " + audioState(i.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1)) + " -> " + audioState(st));
                if (st == BluetoothHeadset.STATE_AUDIO_CONNECTED) launch(c, "call audio is up");
                else if (st == BluetoothHeadset.STATE_AUDIO_DISCONNECTED && pendingLaunch == null) callAudioDown(c);
            }
        };
        c.registerReceiver(audioReceiver, new IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED));
        pendingStop = () -> stop(c, "time limit");
        MAIN.postDelayed(pendingStop, STOP_AFTER_MS);
        if (afterVoiceRequest) {
            // The watch sends this just before its AT+BVRA=1. Android starts the assistant for
            // that only while the audio mode is normal ("audio mode not idle" otherwise, 0.0.32),
            // so take the call audio only once the assistant is listening; Android then moves its
            // microphone to the watch (0.0.31).
            Log.i(TAG, "waiting for the assistant to start listening, for the watch's voice request");
            recordingCallback = new AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                    synchronized (AssistantBridge.class) {
                        if (active == null || recordingCallback != this) return;
                        for (AudioRecordingConfiguration r : configs)
                            if (r.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_RECOGNITION) {
                                afterListening(c, am, "the assistant is listening"); return;
                            }
                    }
                }
            };
            am.registerAudioRecordingCallback(recordingCallback, MAIN);
            pendingWait = () -> { synchronized (AssistantBridge.class) { afterListening(c, am, "no listening seen within " + LISTEN_WAIT_MS + " ms"); } };
            MAIN.postDelayed(pendingWait, LISTEN_WAIT_MS);
            return null;
        }
        if (sco != null) { openDirect(c, am, sco); return null; }
        // Android doesn't make a watch the active call-audio device by itself; Telecom does,
        // for a call routed to it (AssistantCall).
        Log.i(TAG, "the watch isn't the active call-audio device: placing our own call");
        viaCall = true;
        if (!AssistantCall.place(c, d)) { stopLocked(c, "own call refused"); return c.getString(R.string.assist_refused); }
        pendingLaunch = () -> launch(c, "call audio didn't come up within " + CALL_WAIT_MS + " ms");
        MAIN.postDelayed(pendingLaunch, CALL_WAIT_MS);
        return null;
    }

    /** The watch's call audio as a communication device; null unless the watch is Android's active call-audio device. */
    private static AudioDeviceInfo watchSco(AudioManager am, BluetoothDevice d) {
        for (AudioDeviceInfo i : am.getAvailableCommunicationDevices())
            if (i.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && d.getAddress().equalsIgnoreCase(i.getAddress())) return i;
        return null;
    }

    /** After the watch's voice request: the assistant is listening (or the wait ran out). Open
     *  the watch's call audio, once the watch is the active call-audio device. */
    private static void afterListening(Context c, AudioManager am, String why) {
        if (active == null) return;
        if (pendingWait != null) { MAIN.removeCallbacks(pendingWait); pendingWait = null; }
        if (recordingCallback != null) { am.unregisterAudioRecordingCallback(recordingCallback); recordingCallback = null; }
        Log.i(TAG, why + ": taking the call audio to the watch");
        AudioDeviceInfo sco = watchSco(am, active);
        if (sco != null) { openInAssistantMode(c, am, sco); return; }
        Log.i(TAG, "waiting for the watch to become the active call-audio device");
        deviceCallback = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                synchronized (AssistantBridge.class) {
                    if (active == null || deviceCallback != this) return;
                    AudioDeviceInfo s2 = watchSco(am, active);
                    if (s2 == null) return;
                    am.unregisterAudioDeviceCallback(this); deviceCallback = null;
                    MAIN.removeCallbacks(pendingWait); pendingWait = null;
                    openInAssistantMode(c, am, s2);
                }
            }
        };
        am.registerAudioDeviceCallback(deviceCallback, MAIN);
        pendingWait = () -> stop(c, "the watch didn't become the active call-audio device within " + VOICE_REQUEST_WAIT_MS + " ms");
        MAIN.postDelayed(pendingWait, VOICE_REQUEST_WAIT_MS);
    }

    /** While the assistant listens it holds the audio mode (7, assistant conversation, 0.0.34's
     *  log); taking communication mode from it closed the call audio again 1.6 s later. So first
     *  only ask for the watch as the communication device, leaving the mode to the assistant; if
     *  the call audio doesn't come up that way, fall back to communication mode. */
    private static void openInAssistantMode(Context c, AudioManager am, AudioDeviceInfo sco) {
        viaCall = false;
        Log.i(TAG, "audio mode " + am.getMode() + " (left as is); watch as communication device: " + am.setCommunicationDevice(sco));
        pendingLaunch = () -> {
            synchronized (AssistantBridge.class) {
                if (active == null) return;
                pendingLaunch = null;
                AudioDeviceInfo s2 = watchSco(am, active);
                if (s2 == null) { stopLocked(c, "the watch is no longer a call-audio device"); return; }
                Log.i(TAG, "no call audio within " + LINK_WAIT_MS + " ms in the assistant's mode: communication mode");
                openDirect(c, am, s2);
            }
        };
        MAIN.postDelayed(pendingLaunch, LINK_WAIT_MS);
    }

    /** Opens the watch's call audio ourselves: communication mode, the watch as the communication device. */
    private static void openDirect(Context c, AudioManager am, AudioDeviceInfo sco) {
        viaCall = false;
        savedMode = am.getMode();
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        Log.i(TAG, "audio mode " + am.getMode() + " (was " + savedMode + "); watch as communication device: " + am.setCommunicationDevice(sco));
        if (modeListener == null) {
            // The assistant puts the audio mode back to normal when it stops listening, and Android
            // then closes the call audio, so its spoken answer would play on the phone (0.0.31).
            modeListener = mode -> {
                synchronized (AssistantBridge.class) {
                    if (active == null || viaCall || mode == AudioManager.MODE_IN_COMMUNICATION) return;
                    if (mode == MODE_ASSISTANT_CONVERSATION || ++modeResets > REOPEN_MAX) {
                        // The assistant's own mode, or Android keeps putting it back: don't fight it (0.0.34).
                        stopLocked(c, "audio mode " + mode + " taken by another app");
                        return;
                    }
                    lastModeLoss = android.os.SystemClock.elapsedRealtime();
                    Log.i(TAG, "audio mode changed to " + mode + " (by the assistant?): back to communication");
                    am.setMode(AudioManager.MODE_IN_COMMUNICATION);
                }
            };
            am.addOnModeChangedListener(c.getMainExecutor(), modeListener);
        }
        pendingLaunch = () -> launch(c, "call audio didn't come up within " + LINK_WAIT_MS + " ms");
        MAIN.postDelayed(pendingLaunch, LINK_WAIT_MS);
    }

    /** The call audio closed. Right after another app changed the audio mode: open it again (up to
     *  REOPEN_MAX times); otherwise the watch hung up, or the link was lost: stop. */
    private static synchronized void callAudioDown(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        AudioDeviceInfo sco = am == null || active == null ? null : watchSco(am, active);
        boolean afterModeLoss = android.os.SystemClock.elapsedRealtime() - lastModeLoss < 2_000;
        if (sco != null && afterModeLoss && !viaCall && reopened < REOPEN_MAX) {
            reopened++;
            Log.i(TAG, "call audio closed after an audio-mode change: opening it again");
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            Log.i(TAG, "watch as communication device: " + am.setCommunicationDevice(sco));
            return;
        }
        stopLocked(c, "call audio went down");
    }

    /** ctx may be null (from the call, which has no context of ours): the one start() kept. */
    static synchronized void stop(Context ctx, String why) {
        Context c = ctx != null ? ctx.getApplicationContext() : app;
        if (c != null) stopLocked(c, why);
    }

    private static void stopLocked(Context c, String why) {
        if (pendingLaunch != null) { MAIN.removeCallbacks(pendingLaunch); pendingLaunch = null; }
        if (pendingStop != null) { MAIN.removeCallbacks(pendingStop); pendingStop = null; }
        if (pendingWait != null) { MAIN.removeCallbacks(pendingWait); pendingWait = null; }
        if (audioReceiver != null) { try { c.unregisterReceiver(audioReceiver); } catch (IllegalArgumentException ignored) {} audioReceiver = null; }
        AudioManager am0 = c.getSystemService(AudioManager.class);
        if (am0 != null && recordingCallback != null) { am0.unregisterAudioRecordingCallback(recordingCallback); recordingCallback = null; }
        if (am0 != null && deviceCallback != null) { am0.unregisterAudioDeviceCallback(deviceCallback); deviceCallback = null; }
        if (am0 != null && modeListener != null) { am0.removeOnModeChangedListener(modeListener); modeListener = null; }
        if (active == null) return;
        Log.i(TAG, "stopping (" + why + ")");
        active = null;
        if (viaCall) { viaCall = false; AssistantCall.end(); return; }
        AudioManager am = c.getSystemService(AudioManager.class);
        // MODE_NORMAL, not the mode found at start: that may be the assistant's, given up since.
        if (am != null) { am.clearCommunicationDevice(); am.setMode(AudioManager.MODE_NORMAL); }
    }

    /** The call audio is up (or the wait ran out): open the assistant. */
    private static synchronized void launch(Context c, String why) {
        if (pendingLaunch == null) return;                                   // already launched, or stopped
        MAIN.removeCallbacks(pendingLaunch); pendingLaunch = null;
        AudioManager am = c.getSystemService(AudioManager.class);
        if (viaCall) Log.i(TAG, "call audio through our own call, routed by Telecom");
        else if (am != null) {
            AudioDeviceInfo cd = am.getCommunicationDevice();
            Log.i(TAG, "communication device now: " + (cd == null ? "none" : cd.getType() + " " + cd.getAddress()) + ", mode " + am.getMode());
        }
        if (systemOpened) { Log.i(TAG, "the assistant was opened by Android, for the watch's voice request (" + why + ")"); return; }
        // Not ACTION_VOICE_COMMAND: Google's app takes that only from the system (0.0.28).
        // ASSIST goes to the default assistant (on the test phone Google's assist gateway);
        // VOICE_ASSIST there brings up a chooser, several apps take it.
        Intent i = new Intent(Intent.ACTION_ASSIST);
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
            String err = start(c, true);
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
