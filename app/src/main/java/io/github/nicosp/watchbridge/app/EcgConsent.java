package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** ECG (docs/services/ECG.md) beside its switch and consent (Consent.ECG): the wrist, and what Health Connect still lacks. */
final class EcgConsent {
    private EcgConsent() {}
    private static SharedPreferences p(Context c) { return Consent.ECG.prefs(c); }

    static boolean leftWrist(Context c) { return p(c).getBoolean("left", true); }
    static void setLeftWrist(Context c, boolean left) { p(c).edit().putBoolean("left", left).apply(); }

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
        return "ECG: " + Consent.ECG.summary(c) + ", Health Connect " + (Consent.ECG.healthConnect(c) ? "on" : "off")
            + ", recordings " + EcgStore.count(c) + "\n";
    }
}
