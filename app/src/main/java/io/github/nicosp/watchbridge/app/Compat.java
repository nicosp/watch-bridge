package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Compatibility options for choices the decompiled phone code can't settle (only the watch can).
 * Each defaults to Samsung's behaviour; the first real session can flip them without a rebuild.
 * Read on use, so most apply to the next message; the WSM identity applies to the next connection.
 */
final class Compat {
    private Compat() {}
    /** key -> {label, values...}; the first value is the default (Samsung's behaviour). */
    static final String[][] OPTIONS = {
        { "noti_title_body", "Notification line 1/2 (TITLE/BODY)", "as Samsung (ticker / empty)", "fill with title / text" },
        { "oobe_unknown_lock", "New-watch setup when the lock state isn't reported", "refuse (safe)", "allow" },
        // The phone's maker as the watch sees it (device status "vendor"). Many watch apps behave
        // differently for "samsung" (reminder sync works only then; services/reminder/REMINDER.md);
        // "Google" is what a Pixel reports. The default stays this phone's own until "samsung" proves
        // to have no drawbacks. Takes effect at the next connection. (Values only appended: the
        // index is stored.)
        { "host_vendor", "Phone maker told to the watch (next connection)", "this phone's", "samsung (experiment)", "Google" },
    };
    private static SharedPreferences p(Context c) { return c.getSharedPreferences("compat", Context.MODE_PRIVATE); }
    /** Index of the chosen value (0 = default). */
    static int get(Context c, String key) { return c == null ? 0 : p(c).getInt(key, 0); }
    static int cycle(Context c, String key, int count) { int v = (get(c, key) + 1) % count; p(c).edit().putInt(key, v).apply(); return v; }
    static boolean frameCapture(Context c) { return c != null && p(c).getBoolean("frame_capture", false); }
    /** Use the open-source WSM (JavaWsmCrypto) instead of Samsung's library: the default. Only for
     *  watches that speak WSM v2 (SAP version 773 and later); v1 watches always use the library. */
    static boolean wsmJava(Context c) { return c == null || p(c).getBoolean("wsm_java", true); }
    static void setWsmJava(Context c, boolean on) { p(c).edit().putBoolean("wsm_java", on).apply(); }
    static void setFrameCapture(Context c, boolean on) { p(c).edit().putBoolean("frame_capture", on).apply(); }
    /** Log every watch message Watch Bridge understands and handles; on by default (off: only the ones it doesn't). */
    static boolean logHandled(Context c) { return c == null || p(c).getBoolean("log_handled", true); }
    static void setLogHandled(Context c, boolean on) { p(c).edit().putBoolean("log_handled", on).apply(); }
    static String summary(Context c) {
        StringBuilder b = new StringBuilder();
        for (String[] o : OPTIONS) b.append(o[1]).append(": ").append(o[2 + get(c, o[0])]).append('\n');
        b.append("Raw frame capture: ").append(frameCapture(c) ? "on" : "off").append('\n');
        b.append("Log handled watch messages: ").append(logHandled(c) ? "on" : "off").append('\n');
        return b.append("WSM implementation: ").append(wsmJava(c) ? "open-source (Java)" : "Samsung library").append('\n').toString();
    }
    // ---- the decisions
    static boolean notiFillTitleBody(Context c) { return get(c, "noti_title_body") == 1; }
    static boolean oobeAllowUnknownLock(Context c) { return get(c, "oobe_unknown_lock") == 1; }
    /** The vendor to report instead of this phone's maker, or null for this phone's. */
    static String hostVendor(Context c) { int v = get(c, "host_vendor"); return v == 1 ? "samsung" : v == 2 ? "Google" : null; }
}
