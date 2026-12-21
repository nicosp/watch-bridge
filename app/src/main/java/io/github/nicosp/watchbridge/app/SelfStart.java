package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * Whether the phone lets Watch Bridge start by itself. Android tells BootReceiver after a phone restart
 * and after an update; some phones hold that back (Xiaomi without Autostart), and then nothing
 * reconnects until the app is opened. No app can read such a setting, but a start that never came shows
 * it: each one BootReceiver gets is noted here, and the main screen looks for one that is missing.
 * A force stop also keeps a restart's start away, which this can't tell apart.
 */
final class SelfStart {
    private SelfStart() {}
    /** How long a start may take to come before it counts as held back. */
    static final long GRACE_MS = 2 * 60_000L;

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("self_start", Context.MODE_PRIVATE); }

    /** The phone started us, or the user says the setting is on now: nothing is missing up to here. */
    static void settled(Context c) {
        p(c).edit().putLong("update", info(c).lastUpdateTime).putInt("boot", boots(c)).remove("noticed_boot").remove("noticed_at").apply();
    }

    /** The main screen: whether the start after the last update or phone restart was held back. */
    static boolean blocked(Context c) {
        if (!WatchStore.hasRemembered(c)) { settled(c); return false; }      // no watch yet: nothing to start for
        SharedPreferences p = p(c);
        PackageInfo info = info(c);
        int boots = boots(c);
        // Never noted: a new install has had nothing to miss; an update to the first version with this has.
        boolean updateSeen = p.getLong("update", info.firstInstallTime) == info.lastUpdateTime;
        if (!p.contains("boot")) p.edit().putInt("boot", boots).apply();
        boolean bootSeen = p.getInt("boot", boots) == boots;
        long now = System.currentTimeMillis();
        // After a restart the start comes only once the phone is unlocked, at a time we don't know: count from first looking.
        if (!bootSeen && p.getInt("noticed_boot", -1) != boots) p.edit().putInt("noticed_boot", boots).putLong("noticed_at", now).apply();
        return blocked(updateSeen, now - info.lastUpdateTime, bootSeen, now - p.getLong("noticed_at", now));
    }
    static boolean blocked(boolean updateSeen, long sinceUpdate, boolean bootSeen, long sinceBootNoticed) {
        return !updateSeen && sinceUpdate >= GRACE_MS || !bootSeen && sinceBootNoticed >= GRACE_MS;
    }

    private static int boots(Context c) { return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0); }
    private static PackageInfo info(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0); }
        catch (PackageManager.NameNotFoundException e) { throw new IllegalStateException(e); }   // ourselves
    }
}
