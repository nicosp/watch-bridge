package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import io.github.nicosp.watchbridge.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Help: what to do when the watch disconnects, or notifications or calls don't work, with the
 *  settings screen for each. MainActivity's checklist uses the same texts when one applies. */
public class HelpActivity extends Activity {
    /** Samsung's apps that connect to the watch themselves. */
    private static final String[] SAMSUNG_APPS = {
        "com.samsung.android.app.watchmanager", "com.samsung.accessory",
        "com.samsung.android.gearnplugin", "com.samsung.android.gearrplugin", "com.samsung.android.gearpplugin",
        "com.samsung.android.geargplugin", "com.samsung.android.gearoplugin" };

    private LinearLayout root;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);
    }
    @Override protected void onResume() { super.onResume(); render(); }     // an app may have been removed meanwhile
    @Override public boolean onNavigateUp() { finish(); return true; }

    private void render() {
        root.removeAllViews();
        LinearLayout s = topic(R.string.help_connection, getString(R.string.help_connection_text) + "\n\n" + getString(makerText()));
        if (hasAutostart(this)) Ui.navRow(this, s, 0, getString(R.string.help_open_autostart), null, v -> openAutostart(this));
        Ui.navRow(this, s, 0, getString(R.string.help_open_app_info), null, v -> openAppInfo(this, getPackageName()));
        Ui.navRow(this, s, 0, getString(R.string.help_other_phones), "dontkillmyapp.com", v -> open(this, new Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com"))));

        s = topic(R.string.help_notifications, getString(R.string.help_notifications_text));
        Ui.navRow(this, s, 0, getString(R.string.help_open_notification_access), null, v -> open(this, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        Ui.navRow(this, s, 0, getString(R.string.help_open_app_info), null, v -> openAppInfo(this, getPackageName()));

        s = topic(R.string.help_calls, getString(R.string.help_calls_text));
        Ui.navRow(this, s, 0, getString(R.string.help_open_bluetooth), null, v -> open(this, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));

        List<String> samsung = samsungApps(this);
        s = topic(R.string.help_samsung, getString(samsung.isEmpty() ? R.string.help_samsung_none : R.string.help_samsung_text));
        for (String p : samsung) Ui.navRow(this, s, 0, appName(this, p), getString(R.string.help_samsung_open), v -> openAppInfo(this, p));

        s = Ui.section(this, root, getString(R.string.help_more));
        Ui.navRow(this, s, 0, getString(R.string.diag_title), getString(R.string.diag_title_detail), v -> startActivity(new Intent(this, HealthCheckActivity.class)));
        Ui.navRow(this, s, 0, getString(R.string.diag_send_report), getString(R.string.diag_send_report_detail), v -> startActivity(new Intent(this, ReportActivity.class)));
    }
    private LinearLayout topic(int title, String text) {
        LinearLayout s = Ui.section(this, root, getString(title));
        LinearLayout t = Ui.column(this);
        int p = Ui.dp(this, 16); t.setPadding(p, p / 2, p, p / 2);
        Ui.text(this, t, text);
        s.addView(t);
        return s;
    }

    /** The background settings to check on this maker's phones. */
    static int makerText() {
        switch (maker()) {
            case "xiaomi": return R.string.help_maker_xiaomi;
            case "samsung": return R.string.help_maker_samsung;
            default: return R.string.help_maker_other;
        }
    }
    /** Phone makers known to stop background apps beyond what Android does. */
    static boolean makerStopsApps() {
        switch (maker()) {
            case "xiaomi": case "samsung": case "oneplus": case "oppo": case "realme": case "vivo": case "huawei": case "honor": case "meizu": return true;
            default: return false;
        }
    }
    private static String maker() { return Build.MANUFACTURER.toLowerCase(Locale.ROOT); }

    /** Samsung's watch apps that are installed and not disabled. */
    static List<String> samsungApps(Context c) {
        List<String> found = new ArrayList<>();
        for (String p : SAMSUNG_APPS)
            try { if (c.getPackageManager().getApplicationInfo(p, 0).enabled) found.add(p); }
            catch (PackageManager.NameNotFoundException ignored) {}
        return found;
    }
    static String appName(Context c, String pkg) {
        try { return c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)).toString(); }
        catch (PackageManager.NameNotFoundException e) { return pkg; }
    }
    /** Xiaomi's list of apps that may start by themselves (its Security app). HyperOS 4 no longer has the switch in App info. */
    private static final Intent AUTOSTART = new Intent("miui.intent.action.OP_AUTO_START").setPackage("com.miui.securitycenter");
    static boolean hasAutostart(Context c) { return AUTOSTART.resolveActivity(c.getPackageManager()) != null; }
    /** The phone's autostart screen, or App info on a phone without one we know. */
    static void openAutostart(Activity a) {
        if (hasAutostart(a))
            try { a.startActivity(new Intent(AUTOSTART)); return; } catch (RuntimeException e) { Log.w("HelpActivity", "autostart screen: " + e); }
        openAppInfo(a, a.getPackageName());
    }
    static void openAppInfo(Activity a, String pkg) { open(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))); }
    static void open(Activity a, Intent i) {
        try { a.startActivity(i); } catch (RuntimeException e) { Ui.toast(a, a.getString(R.string.help_cant_open)); }
    }
}
