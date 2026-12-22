package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Calendar;

/**
 * The switch and the user's consent of a medical feature: ECG (docs/services/ECG.md) and blood
 * pressure (docs/services/BP.md, beta), each with its own terms. Off by default; it can be turned on
 * only after the user accepted the terms (ConsentActivity) with a date of birth that makes them 22 or
 * older. Withdrawing turns it off; what was already received stays until the user deletes it.
 */
final class Consent {
    static final Consent ECG = new Consent("ecg"), BP = new Consent("bp");
    /** Raise when the terms text changes materially: everyone is asked again. */
    private static final int TERMS_VERSION = 1;

    private final String pref;
    private Consent(String pref) { this.pref = pref; }
    /** Also holds the feature's other settings (EcgConsent, BpConsent). */
    SharedPreferences prefs(Context c) { return c.getSharedPreferences(pref, Context.MODE_PRIVATE); }

    boolean accepted(Context c) { return c != null && prefs(c).getInt("terms", 0) >= TERMS_VERSION && prefs(c).contains("dob_y"); }
    /** Year, month (0-11), day; null if not given. */
    int[] dob(Context c) {
        SharedPreferences s = prefs(c);
        return s.contains("dob_y") ? new int[]{ s.getInt("dob_y", 0), s.getInt("dob_m", 0), s.getInt("dob_d", 1) } : null;
    }
    boolean oldEnough(Context c) { int[] d = dob(c); return d != null && oldEnough(d[0], d[1], d[2]); }
    /** Whether someone born then (month 0-11) is old enough today. */
    static boolean oldEnough(int y, int m0, int d) {
        Calendar now = Calendar.getInstance();
        return EcgProtocol.oldEnough(y, m0, d, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH));
    }
    boolean switchedOn(Context c) { return prefs(c).getBoolean("on", false); }
    /** Switched on, terms accepted, old enough. */
    boolean active(Context c) { return c != null && switchedOn(c) && accepted(c) && oldEnough(c); }

    /** The user accepted the terms on the consent screen: the feature turns on. */
    void accept(Context c, int y, int m0, int d) {
        prefs(c).edit().putInt("terms", TERMS_VERSION).putLong("accepted_at", System.currentTimeMillis())
            .putInt("dob_y", y).putInt("dob_m", m0).putInt("dob_d", d).putBoolean("on", true).apply();
        WatchService.reconnect();                                         // advertise the service now
    }
    void setOn(Context c, boolean on) {
        if (on && !accepted(c)) return;
        prefs(c).edit().putBoolean("on", on).apply();
        WatchService.reconnect();
    }
    /** Off, terms and date of birth forgotten. */
    void withdraw(Context c) {
        prefs(c).edit().remove("terms").remove("accepted_at").remove("dob_y").remove("dob_m").remove("dob_d").putBoolean("on", false).apply();
        setHealthConnect(c, false);
        WatchService.reconnect();
    }

    /** Also write to Health Connect. Default off. */
    boolean healthConnect(Context c) { return prefs(c).getBoolean("hc", false); }
    void setHealthConnect(Context c, boolean on) {
        SharedPreferences.Editor e = prefs(c).edit().putBoolean("hc", on);
        if (!on) e.remove("hc_pending");                                  // EcgConsent.hcPending
        e.apply();
    }

    /** For the diagnostics report: state only, never the date of birth. */
    String summary(Context c) {
        return (switchedOn(c) ? "on" : "off") + ", terms " + (accepted(c) ? "accepted" : "not accepted") + ", age check " + (oldEnough(c) ? "ok" : "not ok");
    }
}
