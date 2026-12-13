package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.nicosp.watchbridge.R;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Per-feature on/off switches (so a misbehaving feature can be turned off without a rebuild). */
final class Features {
    private static final String PREF = "features";
    /** profile -> English name, in screen order (reports; the screens use label()). */
    static final Map<String, String> ALL = new LinkedHashMap<>();
    private static final Map<String, Integer> LABELS = new HashMap<>();
    static {
        ALL.put("/system/hostmanager", "Watch setup handshake (host manager)");
        ALL.put("/system/NotificationService", "Notifications");
        ALL.put("/system/callhandler", "Calls");
        ALL.put("/system/fmp", "Find my phone");
        ALL.put("/system/alarm", "Alarms");
        ALL.put("/system/music", "Music control");
        ALL.put("/system/weather2", "Weather");
        ALL.put("/system/calendar", "Calendar");
        ALL.put("/system/reminder", "Reminders (kept in Tasks.org)");
        ALL.put("/system/watch_pedometer", "Health sync");
        ALL.put("/system/b2contacts", "Contacts on the watch");
        ALL.put("/system/voicememo", "Voice memos from the watch");
        ALL.put("/app/gallery/receiver", "Pictures from the watch");
        ALL.put("/app/gallery/transfer", "Send photos to the watch");
        ALL.put("/system/musictransfer", "Send music to the watch");
        ALL.put("/app/minimessage", "Reply to SMS from the watch");
        ALL.put("/system/webproxy", "Internet for watch apps (through the phone)");
        ALL.put("/system/lbs-server", "Share the phone's location with the watch");
        ALL.put("/system/context", "Open on phone (calendar events, call log, contacts, apps)");
        ALL.put("/wearable/cameracontrol", "Camera remote (the watch takes pictures with the phone's camera)");
    }
    static {
        LABELS.put("/system/hostmanager", R.string.feature_system_hostmanager);
        LABELS.put("/system/NotificationService", R.string.feature_system_notificationservice);
        LABELS.put("/system/callhandler", R.string.feature_system_callhandler);
        LABELS.put("/system/fmp", R.string.feature_system_fmp);
        LABELS.put("/system/alarm", R.string.feature_system_alarm);
        LABELS.put("/system/music", R.string.feature_system_music);
        LABELS.put("/system/weather2", R.string.feature_system_weather2);
        LABELS.put("/system/calendar", R.string.feature_system_calendar);
        LABELS.put("/system/reminder", R.string.feature_system_reminder);
        LABELS.put("/system/watch_pedometer", R.string.feature_system_watch_pedometer);
        LABELS.put("/system/b2contacts", R.string.feature_system_b2contacts);
        LABELS.put("/system/voicememo", R.string.feature_system_voicememo);
        LABELS.put("/app/gallery/receiver", R.string.feature_app_gallery_receiver);
        LABELS.put("/app/gallery/transfer", R.string.feature_app_gallery_transfer);
        LABELS.put("/system/musictransfer", R.string.feature_system_musictransfer);
        LABELS.put("/app/minimessage", R.string.feature_app_minimessage);
        LABELS.put("/system/webproxy", R.string.feature_system_webproxy);
        LABELS.put("/system/lbs-server", R.string.feature_system_lbs_server);
        LABELS.put("/system/context", R.string.feature_system_context);
        LABELS.put("/wearable/cameracontrol", R.string.feature_wearable_cameracontrol);
    }
    /** The switch's label, in the phone's language. */
    static String label(Context c, String profile) { Integer id = LABELS.get(profile); return id == null ? ALL.get(profile) : c.getString(id); }
    static final String HEALTH_FULL = "health_full_sync";
    /** Forward low-importance (silent) notifications too. Default: off. */
    static final String QUIET_NOTIFICATIONS = "forward_quiet_notifications";
    /** Smart relay: open the watch's app on the phone when the phone is picked up (needs "Open on phone"). */
    static final String EXTRA_CHECKS = "extra_checks";
    /** Developer options ▸ Extra checks (ExtraChecks): read-back, connection history, phone details. Off by default. */
    static boolean extraChecks(Context c) { return c != null && p(c).getBoolean(EXTRA_CHECKS, false); }
    static final String DND_SYNC = "dnd_sync";
    /** Do Not Disturb follows between phone and watch (DndSync); off by default. */
    static boolean dndSync(Context c) { return c != null && p(c).getBoolean(DND_SYNC, false); }
    static final String MESSAGE_HISTORY = "message_history";
    /** The phone's texts in the watch's Messages app (SmsHistory); off by default. */
    static boolean messageHistory(Context c) { return c != null && p(c).getBoolean(MESSAGE_HISTORY, false); }
    static final String SMART_RELAY = "smart_relay";
    static boolean smartRelay(Context c) { return c != null && p(c).getBoolean(SMART_RELAY, false); }
    static boolean forwardQuiet(Context c) { return c != null && p(c).getBoolean(QUIET_NOTIFICATIONS, false); }
    private Features() {}

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    /** Opt-in features (privacy): default off. */
    private static final Set<String> OPT_IN = new HashSet<>(Arrays.asList("/system/lbs-server", "/system/reminder"));   // reminders: needs Tasks.org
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
        b.append(forwardQuiet(c) ? "on  " : "OFF ").append("Notifications: include silent ones\n");
        b.append(smartRelay(c) ? "on  " : "OFF ").append("Open on phone: when the phone is picked up\n");
        if (c != null) b.append(EcgConsent.summary(c)).append(BpConsent.summary(c));
        return b.toString();
    }
}
