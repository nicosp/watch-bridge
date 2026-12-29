// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.HostManagerSession.PhoneApp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The phone apps made to work with an app on the watch, which the watch is told about so that its
 * apps can see whether their phone app is installed (HOSTMANAGER.md, "Phone companion apps"). As
 * Samsung's phone, only apps that ask for the companion permission count: no other app is named.
 * Sent on connecting, and when such an app is installed, updated or removed while connected.
 */
final class CompanionApps {
    private static final String TAG = "CompanionApps", PREFS = "companion_apps";
    static final String PERMISSION = "com.samsung.WATCH_APP_TYPE.Companion", MIN_VERSION = "gear_app_min_version";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();   // listing the apps takes a moment
    private CompanionApps() {}

    /** Whether an app asks for the companion permission (its requestedPermissions, null when it asks for none). */
    static boolean isCompanion(String[] requested) { return requested != null && Arrays.asList(requested).contains(PERMISSION); }

    /** The packages told to the watch before that aren't installed any more. */
    static Set<String> gone(Set<String> before, List<PhoneApp> now) {
        Set<String> out = new HashSet<>(before); for (PhoneApp a : now) out.remove(a.packageName);
        return out;
    }

    private static List<PhoneApp> installed(Context c) {
        PackageManager pm = c.getPackageManager();
        List<PhoneApp> out = new ArrayList<>();
        for (PackageInfo p : pm.getInstalledPackages(PackageManager.GET_PERMISSIONS | PackageManager.GET_META_DATA)) {
            if (!isCompanion(p.requestedPermissions) || p.applicationInfo == null) continue;
            ApplicationInfo a = p.applicationInfo;
            Object min = a.metaData == null ? null : a.metaData.get(MIN_VERSION);
            out.add(new PhoneApp(String.valueOf(pm.getApplicationLabel(a)), p.packageName, String.valueOf((int) p.getLongVersionCode()),
                min == null ? null : min.toString(), (a.flags & ApplicationInfo.FLAG_SYSTEM) != 0));
        }
        return out;
    }

    /** Sends the watch the current list, in the background. */
    static void send(Context ctx, HostManagerSession hm) {
        Context c = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                List<PhoneApp> now = installed(c);
                SharedPreferences prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                Set<String> gone = gone(prefs.getStringSet(hm.watchMac, Collections.emptySet()), now);
                if (WatchService.hostManagerSession() != hm) return;       // another connection by now
                List<HostManagerSession.Out> outs = hm.phoneApps(now, gone);
                if (outs.isEmpty() || !WatchService.sendHostManager(outs)) return;
                Set<String> told = new HashSet<>(); for (PhoneApp a : now) told.add(a.packageName);
                prefs.edit().putStringSet(hm.watchMac, told).apply();
                Log.i(TAG, "told the watch: " + now.size() + " installed, " + gone.size() + " removed");
            } catch (Exception e) { Log.w(TAG, "companion apps: " + e); }
        });
    }

    /** Forgetting a watch forgets what it was told. */
    static void forget(Context c, String watch) { if (watch != null) c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(watch).apply(); }

    /** Tells the connected watch when a companion app comes, changes or goes. */
    static BroadcastReceiver listen(Context c) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                if (Intent.ACTION_PACKAGE_REMOVED.equals(i.getAction()) && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;   // an update: ADDED follows
                String pkg = i.getData() == null ? null : i.getData().getSchemeSpecificPart();
                HostManagerSession hm = WatchService.hostManagerSession();
                if (pkg == null || hm == null) return;                     // not connected: told on the next connection
                IO.execute(() -> { if (concerns(x, hm, pkg)) send(x, hm); });
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED); f.addDataScheme("package");
        c.registerReceiver(r, f, Context.RECEIVER_EXPORTED);                // sent by the system only (protected broadcasts)
        return r;
    }
    private static boolean concerns(Context c, HostManagerSession hm, String pkg) {
        if (c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(hm.watchMac, Collections.emptySet()).contains(pkg)) return true;
        try { return isCompanion(c.getPackageManager().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions); }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }
}
