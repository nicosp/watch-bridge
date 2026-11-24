package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** Per-feature on/off switches (so a misbehaving feature can be turned off without a rebuild). */
final class Features {
    private static final String PREF = "features";
    /** profile -> label shown in the UI (the host manager keeps the watch's connection itself). */
    static final Map<String, String> ALL = new LinkedHashMap<>();
    static {
        ALL.put("/system/hostmanager", "Watch setup handshake (host manager)");
        ALL.put("/system/NotificationService", "Notifications");
        ALL.put("/system/callhandler", "Calls");
        ALL.put("/system/fmp", "Find my phone");
        ALL.put("/system/alarm", "Alarms");
        ALL.put("/system/music", "Music control");
        ALL.put("/system/weather2", "Weather");
        ALL.put("/system/calendar", "Calendar");
        ALL.put("/system/watch_pedometer", "Health sync");
        ALL.put("/system/b2contacts", "Contacts on the watch");
        ALL.put("/system/voicememo", "Voice memos from the watch");
        ALL.put("/app/gallery/receiver", "Pictures from the watch");
        ALL.put("/app/gallery/transfer", "Send photos to the watch");
        ALL.put("/system/musictransfer", "Send music to the watch");
        ALL.put("/app/minimessage", "Reply to SMS from the watch");
        ALL.put("/system/webproxy", "Internet for watch apps (through the phone)");
        ALL.put("/system/lbs-server", "Share the phone's location with the watch");
        ALL.put("/wearable/cameracontrol", "Camera remote (the watch takes pictures with the phone's camera)");
    }
    static final String HEALTH_FULL = "health_full_sync";
    private Features() {}

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    /** Opt-in features (privacy): default off. */
    private static final java.util.Set<String> OPT_IN = new java.util.HashSet<>(java.util.Arrays.asList("/system/lbs-server"));
    static final String HEALTH = "/system/watch_pedometer";
    /** Whether this phone can do the feature at all. Health sync writes to Android's Health Connect
     *  API: without it the sync is off, so the watch's health data isn't even requested. */
    static boolean available(Context c, String profile) { return !HEALTH.equals(profile) || HealthBridge.available(c); }
    static boolean enabled(Context c, String profile) {
        if (!available(c, profile)) return false;
        return c == null ? !OPT_IN.contains(profile) : p(c).getBoolean(profile, !OPT_IN.contains(profile));
    }
    static void set(Context c, String key, boolean on) {
        p(c).edit().putBoolean(key, on).apply();
        if (!on && key.equals("/system/lbs-server")) LocationBridge.stopAll(c);   // stop GPS right away
    }
    /** Play Samsung Health (full history) vs daily summary only. Default: full. */
    static boolean healthFull(Context c) { if (!HealthBridge.available(c)) return false; return c == null ? CaptureConfig.HEALTH_REPORT_SHEALTH_INSTALLED : p(c).getBoolean(HEALTH_FULL, CaptureConfig.HEALTH_REPORT_SHEALTH_INSTALLED); }
    static String summary(Context c) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : ALL.entrySet())
            b.append(enabled(c, e.getKey()) ? "on  " : "OFF ").append(e.getValue()).append(available(c, e.getKey()) ? "" : " (no Health Connect on this phone)").append('\n');
        b.append(healthFull(c) ? "on  " : "OFF ").append("Health: full history (we act as Samsung Health)\n");
        return b.toString();
    }
}
