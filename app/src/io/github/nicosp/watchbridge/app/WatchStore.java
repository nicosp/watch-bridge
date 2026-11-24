package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What the app remembers about watches, between connections: which watches reconnect silently,
 * their WSM session keys (fast re-authentication, encrypted at rest with KeyVault), and the one
 * watch the user chose "Set up a new watch" for (OOBE.md).
 */
final class WatchStore {
    private static final String TAG = "WatchStore";
    private static final String REMEMBERED_PREF = "remembered_watches", KEYS_PREF = "wsm_session_keys", NEW_WATCH_PREF = "new_watch";
    private WatchStore() {}

    private static SharedPreferences p(Context c, String name) { return c.getSharedPreferences(name, Context.MODE_PRIVATE); }

    // ---- remembered watches ----
    static Set<String> remembered(Context c) { return p(c, REMEMBERED_PREF).getStringSet("addrs", new HashSet<>()); }
    static void remember(Context c, String addr) {
        Set<String> s = new HashSet<>(remembered(c)); s.add(addr);
        p(c, REMEMBERED_PREF).edit().putStringSet("addrs", s).apply();
    }
    /** Whether a watch has been set up, so there is something to reconnect to (BootReceiver). */
    static boolean hasRemembered(Context c) {
        try { return !remembered(c).isEmpty(); }
        catch (IllegalStateException locked) { return false; }          // storage still locked after boot
    }
    static void forget(Context c, String addr) {
        Set<String> s = new HashSet<>(remembered(c)); s.remove(addr);
        p(c, REMEMBERED_PREF).edit().putStringSet("addrs", s).apply();
        p(c, KEYS_PREF).edit().remove(addr).apply();
        FaceCache.forget(c, addr);
    }

    // ---- WSM session keys: the ESAP key re-establishes the secure session, so it is wrapped with a
    //      hardware-backed AndroidKeyStore key (AES-256-GCM) before touching disk ----
    static void saveSessionKey(Context c, String addr, byte[] key) {
        try {
            byte[] enc = KeyVault.encrypt(key);
            p(c, KEYS_PREF).edit().putString(addr, android.util.Base64.encodeToString(enc, android.util.Base64.NO_WRAP)).apply();
        } catch (Exception e) { Log.e(TAG, "saveSessionKey (not stored)", e); }
    }
    /** Drop only the stored session key (keep the watch), so the next connect re-pairs. Used when
     *  the WSM implementation changes: the stored key's format no longer matches (JavaWsmCrypto). */
    static void forgetSessionKey(Context c, String addr) { p(c, KEYS_PREF).edit().remove(addr).apply(); }
    static byte[] loadSessionKey(Context c, String addr) {
        String s = p(c, KEYS_PREF).getString(addr, null);
        if (s == null) return null;
        try { return KeyVault.decrypt(android.util.Base64.decode(s, android.util.Base64.NO_WRAP)); }
        catch (Exception e) {
            Log.w(TAG, "stored key unreadable (will re-pair): " + e);
            p(c, KEYS_PREF).edit().remove(addr).apply();
            return null;
        }
    }

    // ---- new-watch setup (OOBE.md) ----
    /** The one watch address the user chose "Set up a new watch" for (null = none). */
    static String newWatchAddress(Context c) { return p(c, NEW_WATCH_PREF).getString("addr", null); }
    static void setNewWatch(Context c, String addr) {
        SharedPreferences.Editor e = p(c, NEW_WATCH_PREF).edit();
        if (addr == null) e.remove("addr"); else e.putString("addr", addr.toUpperCase(Locale.ROOT));
        e.apply();
    }
}
