// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.nicosp.watchbridge.R;

/**
 * Settings ▸ Notifications ▸ Apps: one switch per app that has posted a notification, newest first.
 * Off keeps that app's notifications on the phone only (NotificationForwarder.setForwarded). Apps
 * blocked on the watch show as off and can be turned back on here.
 */
public class NotificationAppsActivity extends Activity {
    /** One row, with what the search matches. */
    private static final class AppRow { final View row; final String match; AppRow(View row, String match) { this.row = row; this.match = match; } }
    private final List<AppRow> rows = new ArrayList<>();

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.noti_apps_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);

        Ui.note(this, root, getString(R.string.noti_apps_intro));
        Map<String, Long> seen = NotificationForwarder.seenApps(this);
        if (seen.isEmpty()) { Ui.note(this, root, getString(R.string.noti_apps_none)); return; }
        EditText search = new EditText(this);
        search.setHint(R.string.noti_apps_search); search.setSingleLine(true);
        root.addView(search);
        LinearLayout list = Ui.section(this, root, null);
        PackageManager pm = getPackageManager();
        for (Map.Entry<String, Long> e : seen.entrySet()) {
            String pkg = e.getKey();
            String label = pkg;
            try { ApplicationInfo ai = pm.getApplicationInfo(pkg, 0); label = pm.getApplicationLabel(ai).toString(); }
            catch (PackageManager.NameNotFoundException ignored) { continue; }   // uninstalled since: not listed
            Ui.Setting s = Ui.setting(this, list, label, detail(pkg, e.getValue()), !NotificationForwarder.isBlocked(this, pkg), false, on -> {
                NotificationForwarder.setForwarded(this, pkg, on);
            });
            rows.add(new AppRow(s.row, (label + " " + pkg).toLowerCase(Locale.ROOT)));
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b2, int d) {}
            @Override public void onTextChanged(CharSequence c, int a, int b2, int d) {}
            @Override public void afterTextChanged(Editable t) {
                String q = t.toString().trim().toLowerCase(Locale.ROOT);
                for (AppRow r : rows) r.row.setVisibility(q.isEmpty() || r.match.contains(q) ? View.VISIBLE : View.GONE);
            }
        });
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private String detail(String pkg, long when) {
        long now = System.currentTimeMillis();
        CharSequence ago = now - when < DateUtils.MINUTE_IN_MILLIS ? getString(R.string.diag_just_now)
            : DateUtils.getRelativeTimeSpanString(when, now, DateUtils.MINUTE_IN_MILLIS);
        String last = getString(R.string.noti_apps_last, ago);
        return NotificationForwarder.blockedOnWatch(this, pkg) ? last + "\n" + getString(R.string.noti_apps_blocked_on_watch) : last;
    }
}
