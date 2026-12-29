package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What the app remembers about watches, between connections: which watches reconnect silently,
 * and the one watch the user chose "Set up a new watch" for (OOBE.md). No WSM session keys: every
 * login is fresh.
 */
final class WatchStore {
    private static final String REMEMBERED_PREF = "remembered_watches", KEYS_PREF = "wsm_session_keys", NEW_WATCH_PREF = "new_watch";
    private WatchStore() {}

    private static SharedPreferences p(Context c, String name) { return c.getSharedPreferences(name, Context.MODE_PRIVATE); }

    // ---- remembered watches ----
    static Set<String> remembered(Context c) { return p(c, REMEMBERED_PREF).getStringSet("addrs", new HashSet<>()); }
    static void remember(Context c, String addr) {
        Set<String> s = new HashSet<>(remembered(c)); s.add(addr);
        p(c, REMEMBERED_PREF).edit().putStringSet("addrs", s).apply();
    }
    /** The watch Watch Bridge last connected to (the one in use), or null. */
    static String lastUsed(Context c) { return p(c, REMEMBERED_PREF).getString("last", null); }
    static void setLastUsed(Context c, String addr) { p(c, REMEMBERED_PREF).edit().putString("last", addr).apply(); }
    /** Whether a watch has been set up, so there is something to reconnect to (BootReceiver). */
    static boolean hasRemembered(Context c) {
        try { return !remembered(c).isEmpty(); }
        catch (IllegalStateException locked) { return false; }          // storage still locked after boot
    }
    static void forget(Context c, String addr) {
        Set<String> s = new HashSet<>(remembered(c)); s.remove(addr);
        SharedPreferences.Editor e = p(c, REMEMBERED_PREF).edit().putStringSet("addrs", s);
        if (addr.equalsIgnoreCase(lastUsed(c))) e.remove("last");
        e.apply();
        if (addr.equalsIgnoreCase(newWatchAddress(c))) setNewWatch(c, null);
        p(c, KEYS_PREF).edit().remove(addr).apply();
        FaceCache.forget(c, addr);
        AppIconCache.forget(c, addr);
        CompanionApps.forget(c, addr);
        WatchActions.forgetHealthSync(c, addr);
    }

    /** A watch that was reset is set up again: it has nothing of what we remember having sent. Contacts and calls
     *  need nothing here: the watch asks for all of them itself. */
    static void watchReset(Context c) { SmsHistory.watchReset(c); ReminderBridge.watchReset(c); }

    // ---- WSM session keys: no longer kept. Every login is fresh (WatchService), so a key stored by
    //      an older version is only deleted. ----
    static void forgetSessionKey(Context c, String addr) { p(c, KEYS_PREF).edit().remove(addr).apply(); }

    // ---- new-watch setup (OOBE.md) ----
    /** The one watch address the user chose "Set up a new watch" for (null = none). */
    static String newWatchAddress(Context c) { return p(c, NEW_WATCH_PREF).getString("addr", null); }
    static void setNewWatch(Context c, String addr) {
        SharedPreferences.Editor e = p(c, NEW_WATCH_PREF).edit();
        if (addr == null) e.remove("addr"); else e.putString("addr", addr.toUpperCase(Locale.ROOT));
        e.apply();
    }
}
