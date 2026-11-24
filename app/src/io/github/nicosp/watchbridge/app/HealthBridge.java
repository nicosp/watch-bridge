package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import io.github.nicosp.watchbridge.app.health.HealthWriter;
import io.github.nicosp.watchbridge.services.HealthWireCodec;
import io.github.nicosp.watchbridge.services.ShealthSync;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Watch health -> Health Connect.
 *  - Full history (we play Samsung Health): per-minute step bins, HR, sleep + stages,
 *    exercise, floors, distance, calories — upserted by the watch's datauuid.
 *  - Daily summary (tile viewer) is only a FALLBACK: one upserted "steps today" record
 *    per day. Once the full sync has delivered step bins for a day, that day's summary
 *    record is deleted and summaries stop being written (no double counting).
 */
final class HealthBridge {
    private static final String TAG = "HealthBridge", PREF = "health_bridge";
    static final ShealthSync SYNC = new ShealthSync();
    private HealthBridge() {}

    private static volatile Boolean present;
    /**
     * Whether Android's own Health Connect API is on this phone (the "healthconnect" system service).
     * Where it isn't (e.g. Android 13, where Health Connect is a separate app with another API) the
     * watch's health data has nowhere to go, so health sync is off.
     */
    static boolean available(Context c) {
        Boolean p = present; if (p != null) return p;
        if (c == null) c = WatchService.appContext();
        if (c == null) return false;
        boolean has;
        try { has = c.getSystemService("healthconnect") != null; } catch (Throwable t) { has = false; }   // Context.HEALTHCONNECT_SERVICE
        present = has;
        if (!has) Log.i(TAG, "no Health Connect system service on this phone: health sync is off");
        return has;
    }

    static synchronized void onSyncRecords(Context ctx, List<ShealthSync.Rec> recs) {
        if (!available(ctx)) { Log.i(TAG, "watch history: " + recs.size() + " records, not saved (no Health Connect)"); return; }
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        Set<String> days = new HashSet<>(p.getStringSet("bin_days", new HashSet<>()));
        int n = 0;
        for (ShealthSync.Rec r : recs) if (r.kind == ShealthSync.Kind.STEPS) {
            String day = Instant.ofEpochMilli(r.start).atOffset(ZoneOffset.ofTotalSeconds(r.offsetMs / 1000)).toLocalDate().toString();
            if (days.add(day)) HealthWriter.deleteSummary(ctx, day);
            n++;
        }
        if (days.size() > 400) days.clear();
        p.edit().putStringSet("bin_days", days).putBoolean("full_sync_seen", p.getBoolean("full_sync_seen", false) || n > 0).apply();
        Log.i(TAG, "watch history: " + recs.size() + " records (" + n + " step bins)");
        HealthWriter.writeSync(ctx, recs);
    }

    static synchronized void onSummary(Context ctx, HealthWireCodec.Summary s) {
        if (s == null || s.timeMs <= 0 || !available(ctx)) return;
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        Log.i(TAG, "watch summary: " + s.steps + " steps, HR " + s.lastHeartRate + ", sleep " + (s.sleepMs / 60000) + " min, " + s.calories + " kcal");
        if (p.getBoolean("full_sync_seen", false)) return;            // full history works: the summary would double count
        ZoneOffset zone = ZoneOffset.ofTotalSeconds(s.offsetMs / 1000);
        String day = Instant.ofEpochMilli(s.timeMs).atOffset(zone).toLocalDate().toString();
        long midnight = LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli();
        HealthWriter.writeSummary(ctx, day, midnight, s.timeMs, s.offsetMs, s.steps, s.lastHeartRate);
    }
}
