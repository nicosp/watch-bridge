package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.ActivityManager;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.RequestTracker;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The health check: what would otherwise fail without a trace.
 * <ul>
 *   <li>per feature (SAP profile): messages from and to the watch, when it last worked, and its
 *       last error (a send that failed, a message dropped, one we couldn't route or understand);
 *       kept across restarts;</li>
 *   <li>live checks: a permission or access a feature that is on needs and no longer has, the
 *       notification listener disconnected, battery optimisation or background restrictions;</li>
 *   <li>call audio: whether Android's hands-free (HFP) link to the connected watch is up; the
 *       watch refuses calls without it, and Watch Bridge can't connect it itself;</li>
 *   <li>host-manager requests the watch didn't answer, or answered late (RequestTracker).</li>
 * </ul>
 * Shown in Developer options ▸ Health check and added to reports. Never holds message contents.
 */
final class Diag {
    private static final String TAG = "Diag", PREF = "diag";
    private Diag() {}

    static final class Traffic { long in, out, lastIn, lastOut, errors, lastErrorAt; String lastError; }
    private static final Map<String, Traffic> TRAFFIC = new LinkedHashMap<>();
    private static boolean loaded;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean saveQueued;

    // ---------------------------------------------------------------- recording
    /** Every whole message, both ways (SapConnection.MessageTap). error: why it failed, or null. */
    static void message(String profile, boolean outgoing, int bytes, String error) {
        long now = System.currentTimeMillis();
        synchronized (TRAFFIC) {
            Traffic t = traffic(profile);
            if (error != null) { t.errors++; t.lastErrorAt = now; t.lastError = (outgoing ? "send: " : "receive: ") + error; }
            else if (outgoing) { t.out++; t.lastOut = now; }
            else { t.in++; t.lastIn = now; }
        }
        if (error != null) Log.w(TAG, profile + (outgoing ? " send failed: " : " message dropped: ") + error);
        saveSoon();
    }
    /** Something about a feature went wrong after the message arrived (routing, not understood). */
    static void error(String profile, String what) {
        synchronized (TRAFFIC) { Traffic t = traffic(profile); t.errors++; t.lastErrorAt = System.currentTimeMillis(); t.lastError = what; }
        Log.w(TAG, profile + ": " + what);
        saveSoon();
    }
    private static Traffic traffic(String profile) {
        Traffic t = TRAFFIC.get(profile);
        if (t == null) { t = new Traffic(); TRAFFIC.put(profile, t); }
        return t;
    }

    /** Load what earlier runs recorded (once). */
    static void load(Context c) {
        synchronized (TRAFFIC) {
            if (loaded) return; loaded = true;
            SharedPreferences p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            for (String profile : Features.ALL.keySet()) {
                if (!p.contains(profile + ".in") && !p.contains(profile + ".errors")) continue;
                Traffic t = traffic(profile);
                t.in += p.getLong(profile + ".in", 0); t.out += p.getLong(profile + ".out", 0);
                t.lastIn = Math.max(t.lastIn, p.getLong(profile + ".lastIn", 0)); t.lastOut = Math.max(t.lastOut, p.getLong(profile + ".lastOut", 0));
                t.errors += p.getLong(profile + ".errors", 0);
                if (t.lastError == null) { t.lastError = p.getString(profile + ".lastError", null); t.lastErrorAt = p.getLong(profile + ".lastErrorAt", 0); }
            }
        }
    }
    private static void saveSoon() {
        Context c = WatchService.appContext(); if (c == null) return;
        synchronized (TRAFFIC) { if (saveQueued) return; saveQueued = true; }
        MAIN.postDelayed(() -> save(c), 30_000);                        // at most twice a minute
    }
    static void save(Context c) {
        SharedPreferences.Editor e = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit();
        synchronized (TRAFFIC) {
            saveQueued = false;
            for (Map.Entry<String, Traffic> en : TRAFFIC.entrySet()) {
                String k = en.getKey(); Traffic t = en.getValue();
                e.putLong(k + ".in", t.in).putLong(k + ".out", t.out).putLong(k + ".lastIn", t.lastIn).putLong(k + ".lastOut", t.lastOut)
                 .putLong(k + ".errors", t.errors).putLong(k + ".lastErrorAt", t.lastErrorAt).putString(k + ".lastError", t.lastError);
            }
        }
        e.apply();
    }
    /** Developer options: start the counts again. */
    static void clear(Context c) {
        synchronized (TRAFFIC) { TRAFFIC.clear(); }
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply();
    }
    static Map<String, Traffic> traffic() {
        Map<String, Traffic> m = new LinkedHashMap<>();
        synchronized (TRAFFIC) {
            for (Map.Entry<String, Traffic> e : TRAFFIC.entrySet()) {
                Traffic t = new Traffic(), o = e.getValue();
                t.in = o.in; t.out = o.out; t.lastIn = o.lastIn; t.lastOut = o.lastOut; t.errors = o.errors; t.lastErrorAt = o.lastErrorAt; t.lastError = o.lastError;
                m.put(e.getKey(), t);
            }
        }
        return m;
    }

    // ---------------------------------------------------------------- live checks
    static final class Check {
        final String title, detail; final boolean ok;
        Check(String title, String detail, boolean ok) { this.title = title; this.detail = detail; this.ok = ok; }
    }
    /** What a feature that is on needs from the phone. */
    private static final Map<String, String[]> NEEDS = new LinkedHashMap<>();
    static {
        NEEDS.put("/system/callhandler", new String[]{ Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE });
        NEEDS.put("/system/calendar", new String[]{ Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR });
        NEEDS.put("/app/minimessage", new String[]{ Manifest.permission.SEND_SMS });
        NEEDS.put("/system/b2contacts", new String[]{ Manifest.permission.READ_CONTACTS });
        NEEDS.put("/system/lbs-server", new String[]{ Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION });
        NEEDS.put("/system/watch_pedometer", MainActivity.HEALTH_PERMISSIONS);
    }

    static List<Check> checks(Context c) {
        List<Check> out = new ArrayList<>();
        out.add(new Check(c.getString(R.string.diag_check_bluetooth), null, granted(c, "android.permission.BLUETOOTH_CONNECT")));
        if (Build.VERSION.SDK_INT >= 33)
            out.add(new Check(c.getString(R.string.diag_check_notify), c.getString(R.string.diag_check_notify_detail), granted(c, Manifest.permission.POST_NOTIFICATIONS)));
        PowerManager pm = c.getSystemService(PowerManager.class);
        out.add(new Check(c.getString(R.string.diag_check_battery), c.getString(R.string.diag_check_battery_detail), pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName())));
        ActivityManager am = c.getSystemService(ActivityManager.class);
        out.add(new Check(c.getString(R.string.diag_check_background), c.getString(R.string.diag_check_background_detail), am == null || !am.isBackgroundRestricted()));
        if (Features.enabled(c, "/system/NotificationService")) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            boolean access = nm != null && nm.isNotificationListenerAccessGranted(new ComponentName(c, PhoneNotificationListener.class));
            boolean connected = PhoneNotificationListener.instance() != null;
            out.add(new Check(c.getString(R.string.diag_check_listener),
                !access ? c.getString(R.string.diag_check_listener_no_access) : connected ? null : c.getString(R.string.diag_check_listener_disconnected),
                access && connected));
        }
        if (Features.enabled(c, "/system/callhandler")) {
            Boolean audio = callAudio(c);
            if (audio != null) out.add(new Check(c.getString(R.string.diag_check_call_audio), c.getString(R.string.diag_check_call_audio_detail), audio));
        }
        for (Map.Entry<String, String[]> e : NEEDS.entrySet()) {
            if (!Features.enabled(c, e.getKey())) continue;
            if ("/system/watch_pedometer".equals(e.getKey()) && !HealthBridge.available(c)) continue;
            List<String> missing = new ArrayList<>();
            for (String p : e.getValue()) if (!granted(c, p)) missing.add(p.substring(p.lastIndexOf('.') + 1));
            out.add(new Check(Features.label(c, e.getKey()), missing.isEmpty() ? null : c.getString(R.string.diag_check_missing, String.join(", ", missing)), missing.isEmpty()));
        }
        return out;
    }
    /** Android's hands-free profile, once asked for (callAudio). */
    private static volatile BluetoothHeadset headset;
    private static volatile boolean headsetAsked;

    /** Whether call audio (HFP) to the connected watch is up; null when no watch is connected or
     *  Bluetooth can't be asked. The first call also asks Android for the profile (WatchService does
     *  that at start); until it arrives the answer is the adapter's: any hands-free device connected. */
    static Boolean callAudio(Context c) {
        if (!granted(c, "android.permission.BLUETOOTH_CONNECT")) return null;
        BluetoothManager bm = c.getSystemService(BluetoothManager.class);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null || !a.isEnabled()) return null;
        try {
            if (!headsetAsked) {
                headsetAsked = true;
                a.getProfileProxy(c.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                    @Override public void onServiceConnected(int profile, BluetoothProfile p) { headset = (BluetoothHeadset) p; }
                    @Override public void onServiceDisconnected(int profile) { headset = null; headsetAsked = false; }
                }, BluetoothProfile.HEADSET);
            }
            String addr = WatchService.connectedAddress();
            if (addr == null) return null;
            BluetoothHeadset h = headset;
            if (h != null) return h.getConnectionState(a.getRemoteDevice(addr)) == BluetoothProfile.STATE_CONNECTED;
            return a.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED;
        } catch (SecurityException | IllegalArgumentException e) { return null; }
    }
    /** Android's hands-free profile, or null until it has arrived (the first call asks for it). */
    static BluetoothHeadset headset(Context c) { callAudio(c); return headset; }
    /** WatchService: the hands-free link to a remembered watch changed; goes to the log (DiagLog). */
    static void callAudioChanged(int state, int previous) {
        Log.i(TAG, "call audio (hands-free) to the watch: " + hfpState(previous) + " -> " + hfpState(state));
    }
    private static String hfpState(int s) {
        switch (s) {
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            case BluetoothProfile.STATE_DISCONNECTED: return "disconnected";
            default: return String.valueOf(s);
        }
    }
    private static boolean granted(Context c, String p) { return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    // ---------------------------------------------------------------- requests
    /** WatchService, every 30 s while connected: note requests the watch hasn't answered. */
    static void checkRequests(HostManagerSession hm) {
        for (String s : hm.requests.overdue(System.currentTimeMillis())) error("/system/hostmanager", s);
    }

    // ---------------------------------------------------------------- text (reports)
    static String time(long t) { return t <= 0 ? "never" : new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(t)); }

    /** The whole health check as text, for reports. */
    static String text(Context c) {
        load(c);
        StringBuilder b = new StringBuilder("Health check, " + time(System.currentTimeMillis()) + "\n\nChecks:\n");
        for (Check k : checks(c)) b.append(k.ok ? "  ok    " : "  FAIL  ").append(k.title).append(k.detail != null && !k.ok ? " — " + k.detail : "").append('\n');
        b.append("\nFeatures (messages from / to the watch, last time, errors):\n");
        for (Map.Entry<String, Traffic> e : traffic().entrySet()) {
            Traffic t = e.getValue();
            b.append("  ").append(e.getKey()).append(Features.enabled(c, e.getKey()) ? "" : " (off)").append(": in ").append(t.in).append(" (").append(time(t.lastIn))
             .append("), out ").append(t.out).append(" (").append(time(t.lastOut)).append("), errors ").append(t.errors);
            if (t.lastError != null) b.append(" — last ").append(time(t.lastErrorAt)).append(": ").append(t.lastError);
            b.append('\n');
        }
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null) {
            b.append("\nWatch requests (sent, answered, late >").append(RequestTracker.LATE_MS / 1000).append(" s, unanswered >")
             .append(RequestTracker.OVERDUE_MS / 1000).append(" s, lost on disconnect, slowest):\n");
            for (Map.Entry<String, RequestTracker.Stat> e : hm.requests.stats().entrySet()) {
                RequestTracker.Stat s = e.getValue();
                b.append("  ").append(e.getKey()).append(": ").append(s.sent).append(", ").append(s.answered).append(", ").append(s.late).append(", ")
                 .append(s.unanswered).append(", ").append(s.lost).append(", ").append(s.slowestMs / 1000).append(" s\n");
            }
            for (Map.Entry<String, Long> e : hm.requests.waiting(System.currentTimeMillis()).entrySet())
                b.append("  waiting now: ").append(e.getKey()).append(" for ").append(e.getValue() / 1000).append(" s\n");
        }
        return b.toString();
    }
}
