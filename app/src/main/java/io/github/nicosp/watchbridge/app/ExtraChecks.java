package io.github.nicosp.watchbridge.app;

import android.app.ActivityManager;
import android.app.usage.UsageStatsManager;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchSettings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Developer options ▸ Extra checks (off by default): more than the health check (Diag) keeps.
 * <ul>
 *   <li>Read-back: a few seconds after a watch setting is changed, the phone asks the watch for its
 *       settings again and notes any that didn't stick (Diag error and log).</li>
 *   <li>Connection history: when the link came up and went down, why, and for how long (last 50;
 *       repeated failed attempts are counted in one entry).</li>
 *   <li>Phone details: what Android may do to a background app (battery optimisation, background
 *       restriction, standby bucket, Doze, power saving), for reports.</li>
 * </ul>
 */
final class ExtraChecks {
    private static final String TAG = "ExtraChecks", PREF = "extra_checks";
    private static final int KEEP = 50;
    static final long READ_BACK_DELAY_MS = 5_000, READ_BACK_TIMEOUT_MS = 60_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private ExtraChecks() {}

    static boolean on(Context c) { return Features.extraChecks(c); }

    // ---------------------------------------------------------------- 4. read-back
    private static final Map<String, String> EXPECTED = new LinkedHashMap<>();   // setting id -> value sent
    private static long expectedSince;
    private static final Runnable TIMEOUT = ExtraChecks::timedOut;
    private static final Runnable ASK = () -> {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null && hm.connected()) WatchService.sendHostManager(hm.requestSettings());
        MAIN.postDelayed(TIMEOUT, READ_BACK_TIMEOUT_MS);
    };

    /** A watch setting was sent (WatchService.changeWatchSetting). */
    static void expect(Context c, String id, String value) {
        if (!on(c)) return;
        synchronized (EXPECTED) { EXPECTED.put(id, value); expectedSince = System.currentTimeMillis(); }
        MAIN.removeCallbacks(ASK); MAIN.removeCallbacks(TIMEOUT);
        MAIN.postDelayed(ASK, READ_BACK_DELAY_MS);                    // one read-back after the last of several changes
    }
    /** The watch sent a whole settings category: compare what we sent for it. */
    static void onSettings(HostManagerSession hm, String category) {
        if (!hm.settings.lastWasFullSync()) return;
        synchronized (EXPECTED) {
            for (Iterator<Map.Entry<String, String>> it = EXPECTED.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, String> e = it.next();
                WatchSettings.Def d = WatchSettings.SETTINGS.get(e.getKey());
                if (d == null || !d.category.equals(category)) continue;
                it.remove();
                String now = hm.settings.get(e.getKey());
                if (e.getValue().equals(now)) Log.i(TAG, "read-back: " + e.getKey() + " = " + now + ", as sent");
                else Diag.error("/system/hostmanager", "read-back: " + e.getKey() + " sent " + e.getValue() + ", the watch has " + now);
            }
        }
    }
    private static void timedOut() {
        synchronized (EXPECTED) {
            if (EXPECTED.isEmpty() || System.currentTimeMillis() - expectedSince < READ_BACK_TIMEOUT_MS) return;
            Diag.error("/system/hostmanager", "read-back: the watch didn't send its settings back (" + String.join(", ", EXPECTED.keySet()) + ")");
            EXPECTED.clear();
        }
    }

    // ---------------------------------------------------------------- 5. connection history
    static void up(Context c, String how) {
        if (!on(c)) return;
        JSONArray h = history(c);
        long gap = 0;
        JSONObject last = h.length() > 0 ? h.optJSONObject(h.length() - 1) : null;
        if (last != null && !"up".equals(last.optString("kind"))) gap = System.currentTimeMillis() - lastDown(h);
        add(c, h, "up", how + (gap > 0 ? ", " + (gap / 1000) + " s after it went down" : ""));
    }
    static void down(Context c, Exception cause) {
        if (!on(c)) return;
        JSONArray h = history(c);
        long since = 0;
        for (int i = h.length() - 1; i >= 0; i--) if ("up".equals(h.optJSONObject(i).optString("kind"))) { since = h.optJSONObject(i).optLong("t"); break; }
        String why = cause == null ? "closed" : String.valueOf(cause.getMessage() != null ? cause.getMessage() : cause);
        add(c, h, "down", why + (since > 0 ? ", after " + ((System.currentTimeMillis() - since) / 60_000) + " min" : ""));
    }
    static void failed(Context c, String why) {
        if (!on(c)) return;
        JSONArray h = history(c);
        JSONObject last = h.length() > 0 ? h.optJSONObject(h.length() - 1) : null;
        if (last != null && "failed".equals(last.optString("kind"))) {        // one entry for a run of attempts
            try { last.put("n", last.optInt("n", 1) + 1).put("last", System.currentTimeMillis()).put("detail", why); } catch (Exception ignored) {}
            save(c, h); return;
        }
        add(c, h, "failed", why);
    }
    private static long lastDown(JSONArray h) {
        for (int i = h.length() - 1; i >= 0; i--) { JSONObject o = h.optJSONObject(i); if ("down".equals(o.optString("kind"))) return o.optLong("t"); }
        return System.currentTimeMillis();
    }
    private static synchronized JSONArray history(Context c) {
        try { return new JSONArray(c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("history", "[]")); } catch (Exception e) { return new JSONArray(); }
    }
    private static synchronized void add(Context c, JSONArray h, String kind, String detail) {
        try { h.put(new JSONObject().put("t", System.currentTimeMillis()).put("kind", kind).put("detail", detail)); } catch (Exception ignored) {}
        while (h.length() > KEEP) h.remove(0);
        save(c, h);
    }
    private static synchronized void save(Context c, JSONArray h) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("history", h.toString()).apply();
    }
    /** Newest first, for the screen and reports. */
    static List<String> historyLines(Context c) {
        JSONArray h = history(c); List<String> out = new ArrayList<>();
        for (int i = h.length() - 1; i >= 0; i--) {
            JSONObject o = h.optJSONObject(i);
            String kind = o.optString("kind"), d = o.optString("detail");
            if ("failed".equals(kind) && o.optInt("n", 1) > 1) d = o.optInt("n") + " attempts, last " + Diag.time(o.optLong("last")) + ": " + d;
            out.add(Diag.time(o.optLong("t")) + "  " + kind + "  " + d);
        }
        return out;
    }
    static void clear(Context c) { c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().apply(); }

    // ---------------------------------------------------------------- 6. phone details
    static List<String[]> phone(Context c) {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{ "Phone", Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")" });
        PowerManager pm = c.getSystemService(PowerManager.class);
        if (pm != null) {
            out.add(new String[]{ "Battery optimisation", pm.isIgnoringBatteryOptimizations(c.getPackageName()) ? "off for Watch Bridge" : "ON for Watch Bridge" });
            out.add(new String[]{ "Power saving", pm.isPowerSaveMode() ? "on" : "off" });
            out.add(new String[]{ "Doze", pm.isDeviceIdleMode() ? "idle now" : "not idle" });
        }
        ActivityManager am = c.getSystemService(ActivityManager.class);
        if (am != null) out.add(new String[]{ "Background use", am.isBackgroundRestricted() ? "RESTRICTED" : "allowed" });
        UsageStatsManager us = c.getSystemService(UsageStatsManager.class);
        if (us != null) out.add(new String[]{ "Standby bucket", bucket(us.getAppStandbyBucket()) });
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        out.add(new String[]{ "Bluetooth", bt == null ? "none" : bt.isEnabled() ? "on" : "off" });
        out.add(new String[]{ "Health Connect", HealthBridge.available(c) ? "available" : "not available" });
        return out;
    }
    private static String bucket(int b) {
        switch (b) {
            case UsageStatsManager.STANDBY_BUCKET_ACTIVE: return "active";
            case UsageStatsManager.STANDBY_BUCKET_WORKING_SET: return "working set";
            case UsageStatsManager.STANDBY_BUCKET_FREQUENT: return "frequent";
            case UsageStatsManager.STANDBY_BUCKET_RARE: return "RARE (jobs and alarms held back)";
            case UsageStatsManager.STANDBY_BUCKET_RESTRICTED: return "RESTRICTED";
            case 5: return "exempted";                                   // STANDBY_BUCKET_EXEMPTED (hidden): never held back
            default: return String.valueOf(b);
        }
    }

    /** For reports: "" when off. */
    static String text(Context c) {
        if (!on(c)) return "";
        StringBuilder b = new StringBuilder("\nExtra checks\n\nPhone:\n");
        for (String[] p : phone(c)) b.append("  ").append(p[0]).append(": ").append(p[1]).append('\n');
        b.append("\nConnection history (newest first):\n");
        for (String l : historyLines(c)) b.append("  ").append(l).append('\n');
        return b.toString();
    }
}
