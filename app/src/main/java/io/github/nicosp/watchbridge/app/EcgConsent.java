package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * The ECG feature's switch and the user's consent (docs/services/ecg/ECG.md). Off by default; it can be
 * turned on only after the user accepted the terms (EcgConsentActivity) and gave a date of birth
 * that makes them 22 or older. Withdrawing consent turns ECG off; recordings already received stay
 * until the user deletes them.
 */
final class EcgConsent {
    /** Raise when the terms text changes materially: everyone is asked again. */
    static final int TERMS_VERSION = 1;
    private static final String PREF = "ecg";
    private EcgConsent() {}

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }

    static boolean accepted(Context c) { return c != null && p(c).getInt("terms", 0) >= TERMS_VERSION && p(c).contains("dob_y"); }
    static long acceptedAt(Context c) { return p(c).getLong("accepted_at", 0); }
    /** Year, month (0-11), day; null if not given. */
    static int[] dob(Context c) {
        SharedPreferences s = p(c);
        return s.contains("dob_y") ? new int[]{ s.getInt("dob_y", 0), s.getInt("dob_m", 0), s.getInt("dob_d", 1) } : null;
    }
    static boolean oldEnough(Context c) {
        int[] d = dob(c); if (d == null) return false;
        Calendar now = Calendar.getInstance();
        return EcgProtocol.oldEnough(d[0], d[1], d[2], now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH));
    }
    static boolean leftWrist(Context c) { return p(c).getBoolean("left", true); }
    /** ECG is on: switched on, terms accepted, old enough. */
    static boolean active(Context c) { return c != null && p(c).getBoolean("on", false) && accepted(c) && oldEnough(c); }
    static boolean switchedOn(Context c) { return p(c).getBoolean("on", false); }

    /** The user accepted the terms on the consent screen: ECG turns on. */
    static void accept(Context c, int y, int m0, int d, boolean left) {
        p(c).edit().putInt("terms", TERMS_VERSION).putLong("accepted_at", System.currentTimeMillis())
            .putInt("dob_y", y).putInt("dob_m", m0).putInt("dob_d", d).putBoolean("left", left).putBoolean("on", true).apply();
        WatchService.reconnect();                                         // advertise the ECG service now
    }
    static void setOn(Context c, boolean on) {
        if (on && !accepted(c)) return;
        p(c).edit().putBoolean("on", on).apply();
        WatchService.reconnect();
    }
    /** Withdraw consent: ECG off, terms and date of birth forgotten (recordings stay until deleted). */
    static void withdraw(Context c) {
        p(c).edit().remove("terms").remove("accepted_at").remove("dob_y").remove("dob_m").remove("dob_d")
            .putBoolean("on", false).putBoolean("hc", false).remove("hc_pending").apply();
        WatchService.reconnect();
    }

    /** Also write each recording to Health Connect's medical records (Android 16+). Default off. */
    static boolean healthConnect(Context c) { return p(c).getBoolean("hc", false); }
    static void setHealthConnect(Context c, boolean on) { SharedPreferences.Editor e = p(c).edit().putBoolean("hc", on); if (!on) e.remove("hc_pending"); e.apply(); }
    /** Recordings (EcgStore ids) that should be in Health Connect but aren't yet (a write failed). */
    static Set<String> hcPending(Context c) { return new HashSet<>(p(c).getStringSet("hc_pending", Collections.emptySet())); }
    static synchronized void hcPending(Context c, Collection<String> add, Collection<String> remove) {
        Set<String> s = hcPending(c); s.addAll(add); s.removeAll(remove);
        p(c).edit().putStringSet("hc_pending", s).apply();
    }
    static String hcSource(Context c) { return p(c).getString("hc_source", null); }
    static void setHcSource(Context c, String id) { p(c).edit().putString("hc_source", id).apply(); }

    /** For the diagnostics report: state only, never the date of birth. */
    static String summary(Context c) {
        return "ECG: " + (switchedOn(c) ? "on" : "off") + ", terms " + (accepted(c) ? "accepted" : "not accepted")
            + ", age check " + (oldEnough(c) ? "ok" : "not ok") + ", Health Connect " + (healthConnect(c) ? "on" : "off")
            + ", recordings " + EcgStore.count(c) + "\n";
    }
}
