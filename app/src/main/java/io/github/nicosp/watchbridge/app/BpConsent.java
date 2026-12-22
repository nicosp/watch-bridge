package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.nicosp.watchbridge.services.BpProtocol;

import java.util.Calendar;

/** Blood pressure (docs/services/BP.md, beta) beside its switch and consent (Consent.BP): the calibration state. */
final class BpConsent {
    private BpConsent() {}
    private static SharedPreferences p(Context c) { return Consent.BP.prefs(c); }

    // ---- calibration state, as the watch reports it (information) or as we finished it
    /** The watch's last calibration (ms), or -1. */
    static long calibrationTime(Context c) { return p(c).getLong("cal_time", -1); }
    static boolean needsRecalibration(Context c) { return p(c).getBoolean("need_recal", false); }
    static void watchInfo(Context c, BpProtocol.WatchInfo w) {
        p(c).edit().putLong("cal_time", w.calibrationTime).putBoolean("need_recal", w.needToRecal)
            .putString("watch_app", w.appVersion).putLong("info_at", System.currentTimeMillis()).apply();
    }
    static void calibrated(Context c, long time) { p(c).edit().putLong("cal_time", time).putBoolean("need_recal", false).apply(); }
    /** When the calibration runs out (ms), or -1 if there is none. */
    static long validUntil(Context c) {
        long t = calibrationTime(c); if (t <= 0) return -1;
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(t);
        k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        k.add(Calendar.DAY_OF_MONTH, BpProtocol.VALID_DAYS);
        return k.getTimeInMillis();
    }
    /** For the diagnostics report: state only, never the date of birth or readings. */
    static String summary(Context c) {
        return "Blood pressure (beta): " + Consent.BP.summary(c) + ", calibrated " + (calibrationTime(c) > 0)
            + ", needs recalibration " + needsRecalibration(c) + ", Health Connect " + (Consent.BP.healthConnect(c) ? "on" : "off")
            + ", readings " + BpStore.count(c) + "\n";
    }
}
