package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;

import io.github.nicosp.watchbridge.R;

import java.time.LocalDate;
import java.util.Map;

/** Settings: which features run and how. The main screen keeps the status and the everyday actions. */
public class SettingsActivity extends Activity {
    private static final int REQ_TASKS = 14, REQ_CYCLE = 15;
    private Switch cycleSwitch, reminderSwitch;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        Ui.header(this, root, getString(R.string.settings_features));
        for (Map.Entry<String, String> e : Features.ALL.entrySet()) {
            if (e.getKey().equals("/system/hostmanager")) continue;          // a developer switch (Developer options)
            Switch sw = Ui.switchRow(this, root, Features.label(this, e.getKey()), Features.enabled(this, e.getKey()), on -> {
                if (on && e.getKey().equals(ReminderBridge.PROFILE) && !remindersCanStart()) return;   // switched back off by it
                Features.set(this, e.getKey(), on);
                if (on && e.getKey().equals(ReminderBridge.PROFILE)) remindersStartNow(); });
            sw.setEnabled(Features.available(this, e.getKey()));            // off and greyed out if the phone can't do it
            if (e.getKey().equals(ReminderBridge.PROFILE)) reminderSwitch = sw;
        }
        Ui.switchRow(this, root, getString(R.string.main_quiet_notifications), Features.forwardQuiet(this), on -> {
            Features.set(this, Features.QUIET_NOTIFICATIONS, on); NotificationForwarder.optionsChanged(this); });
        Ui.switchRow(this, root, getString(R.string.main_smart_relay), Features.smartRelay(this), on -> {
            Features.set(this, Features.SMART_RELAY, on); WatchService.smartRelayChanged(); });
        Ui.note(this, root, getString(R.string.main_smart_relay_note));

        Ui.header(this, root, getString(R.string.settings_health));
        Ui.switchRow(this, root, getString(R.string.main_health_full), Features.healthFull(this), on -> Features.set(this, Features.HEALTH_FULL, on))
            .setEnabled(HealthBridge.available(this));
        if (!HealthBridge.available(this))
            Ui.note(this, root, getString(R.string.main_health_unavailable));
        cycleSwitch = Ui.switchRow(this, root, getString(R.string.main_cycle), CycleBridge.on(this), on -> {
            if (on && !CycleBridge.permitted(this)) { cycleSwitch.setChecked(false); requestPermissions(CycleBridge.toRequest(), REQ_CYCLE); return; }
            CycleBridge.set(this, on);
            if (on) askIfNoHistory(); });
        cycleSwitch.setEnabled(CycleBridge.available(this));
        Ui.note(this, root, getString(R.string.main_cycle_note));

        Ui.header(this, root, getString(R.string.main_voice_memos));
        int vs = getSharedPreferences("voicememo", MODE_PRIVATE).getInt("transfer_state", 0);
        Ui.switchRow(this, root, getString(R.string.main_voice_auto), vs != 2,
            on -> getSharedPreferences("voicememo", MODE_PRIVATE).edit().putInt("transfer_state", on ? 0 : 2).apply());

        Ui.note(this, root, getString(R.string.main_changes_apply));
        setContentView(scroll);
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) { finish(); return true; }
        return super.onOptionsItemSelected(item);
    }

    // ---------------------------------------------------------------- cycle tracking
    /** Cycle tracking just turned on: with no period in Health Connect, ask for the last one. */
    private void askIfNoHistory() {
        CycleBridge.hasHistory(this, has -> { if (!has) runOnUiThread(() -> { if (!isFinishing()) askPeriodStart(this, true); }); });
    }
    /** The date picker for a period start; first: explain that the watch needs one (with Skip). Also used by the main screen. */
    static void askPeriodStart(Activity a, boolean first) {
        if (!CycleBridge.active(a)) return;
        LocalDate today = LocalDate.now();
        DatePickerDialog d = new DatePickerDialog(a, (dp, y, mo, day) -> {
            LocalDate picked = LocalDate.of(y, mo + 1, day);
            CycleBridge.periodStarted(a, picked.toEpochDay());
            Ui.toast(a, a.getString(R.string.main_cycle_logged, picked.toString()));
        }, today.getYear(), today.getMonthValue() - 1, today.getDayOfMonth());
        d.getDatePicker().setMaxDate(System.currentTimeMillis());
        if (first) { d.setTitle(R.string.cycle_ask_title); d.setMessage(a.getString(R.string.cycle_ask_dialog)); }
        d.setButton(DatePickerDialog.BUTTON_NEGATIVE, a.getString(first ? R.string.cycle_ask_skip : android.R.string.cancel), (x, y) -> {});
        d.show();
    }

    // ---------------------------------------------------------------- reminders need Tasks.org
    /** Turning reminders on: Tasks.org must be installed (else offer it) and its permissions granted (else ask). */
    private boolean remindersCanStart() {
        if (!ReminderBridge.installed(this)) {
            reminderSwitch.setChecked(false);
            new AlertDialog.Builder(this).setTitle(R.string.reminders_need_tasks_title).setMessage(R.string.reminders_need_tasks)
                .setPositiveButton(R.string.reminders_get_play, (d, w) -> openStore("market://details?id=" + ReminderBridge.PKG,
                    "https://play.google.com/store/apps/details?id=" + ReminderBridge.PKG))
                .setNeutralButton(R.string.reminders_get_fdroid, (d, w) -> openStore("https://f-droid.org/packages/" + ReminderBridge.PKG + "/", null))
                .setNegativeButton(android.R.string.cancel, null).show();
            return false;
        }
        if (!ReminderBridge.permitted(this)) {
            reminderSwitch.setChecked(false);
            requestPermissions(new String[]{ ReminderBridge.READ, ReminderBridge.WRITE }, REQ_TASKS);
            return false;
        }
        return true;
    }
    /** Connected already: start now rather than at the next connection. */
    private void remindersStartNow() {
        ServiceChannel ch = WatchService.channelFor(ReminderBridge.PROFILE);
        if (ch != null) ReminderBridge.onConnected(this, ch);
    }
    private void openStore(String url, String fallback) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { if (fallback != null) openStore(fallback, null); else Ui.toast(this, e.getMessage()); }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CYCLE) {
            if (CycleBridge.permitted(this)) cycleSwitch.setChecked(true);   // its listener turns it on and asks for a period
            else Ui.toast(this, getString(R.string.main_cycle_denied));
        } else if (req == REQ_TASKS) {
            if (ReminderBridge.permitted(this)) reminderSwitch.setChecked(true);
            else Ui.toast(this, getString(R.string.reminders_need_permission));
        }
    }
}
