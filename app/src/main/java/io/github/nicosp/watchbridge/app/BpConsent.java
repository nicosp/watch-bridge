package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Calendar;

/**
 * The blood-pressure feature's switch, the user's consent and the calibration state
 * (docs/services/bp/BP.md, beta). Off by default; it can be turned on only after the user accepted the
 * terms (BpConsentActivity) with a date of birth that makes them 22 or older, as for ECG.
 */
final class BpConsent {
    /** Raise when the terms text changes materially: everyone is asked again. */
    static final int TERMS_VERSION = 1;
    private static final String PREF = "bp";
    private BpConsent() {}
    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }

    static boolean accepted(Context c) { return c != null && p(c).getInt("terms", 0) >= TERMS_VERSION && p(c).contains("dob_y"); }
    static int[] dob(Context c) {
        SharedPreferences s = p(c);
        return s.contains("dob_y") ? new int[]{ s.getInt("dob_y", 0), s.getInt("dob_m", 0), s.getInt("dob_d", 1) } : null;
    }
    static boolean oldEnough(Context c) {
        int[] d = dob(c); if (d == null) return false;
        Calendar now = Calendar.getInstance();
        return EcgProtocol.oldEnough(d[0], d[1], d[2], now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH));
    }
    /** BP is on: switched on, terms accepted, old enough. */
    static boolean active(Context c) { return c != null && p(c).getBoolean("on", false) && accepted(c) && oldEnough(c); }

    static void accept(Context c, int y, int m0, int d) {
        p(c).edit().putInt("terms", TERMS_VERSION).putLong("accepted_at", System.currentTimeMillis())
            .putInt("dob_y", y).putInt("dob_m", m0).putInt("dob_d", d).putBoolean("on", true).apply();
        WatchService.reconnect();                                         // advertise the BP service now
    }
    static void setOn(Context c, boolean on) {
        if (on && !accepted(c)) return;
        p(c).edit().putBoolean("on", on).apply();
        WatchService.reconnect();
    }
    /** Withdraw consent: BP off, terms and date of birth forgotten (readings stay until deleted). */
    static void withdraw(Context c) {
        p(c).edit().remove("terms").remove("accepted_at").remove("dob_y").remove("dob_m").remove("dob_d")
            .putBoolean("on", false).putBoolean("hc", false).apply();
        WatchService.reconnect();
    }

    /** Also write readings to Health Connect (BloodPressureRecord). Default off. */
    static boolean healthConnect(Context c) { return p(c).getBoolean("hc", false); }
    static void setHealthConnect(Context c, boolean on) { p(c).edit().putBoolean("hc", on).apply(); }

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
        return "Blood pressure (beta): " + (p(c).getBoolean("on", false) ? "on" : "off") + ", terms " + (accepted(c) ? "accepted" : "not accepted")
            + ", age check " + (oldEnough(c) ? "ok" : "not ok") + ", calibrated " + (calibrationTime(c) > 0)
            + ", needs recalibration " + needsRecalibration(c) + ", Health Connect " + (healthConnect(c) ? "on" : "off")
            + ", readings " + BpStore.count(c) + "\n";
    }
}
