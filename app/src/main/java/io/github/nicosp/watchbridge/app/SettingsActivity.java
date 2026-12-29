package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.LinearLayout;

import io.github.nicosp.watchbridge.R;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** Settings: which features run and how. The main screen keeps the status and the everyday actions. */
public class SettingsActivity extends Screen {
    private static final int REQ_TASKS = 14, REQ_CYCLE = 15, REQ_SMS = 16, REQ_WIFI_DIRECT = 17, REQ_CAMERA_VIDEO = 18;
    private final Map<String, Ui.Setting> features = new HashMap<>();
    private static final int[] VIDEO_EARLY_MS = { 0, 400, 600, 800, 1000, 1200, 1400, 1700, 2000 };
    private LinearLayout videoDelay;
    private Ui.Setting quiet, smartRelay, healthFull, cycle, voiceAuto, history, wifiDirect, cameraVideo;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = page(8);

        // Grouped by topic; a setting that needs another sits indented under it and is greyed out while it's off.
        LinearLayout g = Ui.section(this, root, getString(R.string.settings_group_notifications));
        feature(g, "/system/NotificationService", R.string.feature_detail_notificationservice);
        quiet = Ui.setting(this, g, getString(R.string.main_quiet_notifications), getString(R.string.main_quiet_notifications_detail),
            Features.forwardQuiet(this), true, on -> { Features.set(this, Features.QUIET_NOTIFICATIONS, on); NotificationForwarder.optionsChanged(this); });
        Ui.navRow(this, g, 0, getString(R.string.noti_apps_title), getString(R.string.noti_apps_detail),
            v -> startActivity(new Intent(this, NotificationAppsActivity.class)));
        feature(g, "/system/callhandler", R.string.feature_detail_callhandler);
        feature(g, "/app/minimessage", R.string.feature_detail_minimessage);
        if (SmsHistory.declared(this))                                   // not in the Google Play build
            history = Ui.setting(this, g, getString(R.string.main_message_history), getString(R.string.main_message_history_detail, SmsHistory.DAYS),
                SmsHistory.on(this), true, on -> {
                    if (on && !SmsHistory.permitted(this)) { history.sw.setChecked(false); requestPermissions(new String[]{ Manifest.permission.READ_SMS }, REQ_SMS); return; }
                    Features.set(this, Features.MESSAGE_HISTORY, on);
                    if (on) SmsHistory.turnedOn(this); else SmsHistory.turnedOff();
                });
        feature(g, "/system/b2contacts", R.string.feature_detail_b2contacts);

        g = Ui.section(this, root, getString(R.string.settings_group_everyday));
        feature(g, "/system/fmp", R.string.feature_detail_fmp);
        feature(g, "/system/alarm", R.string.feature_detail_alarm);
        feature(g, "/system/music", R.string.feature_detail_music);
        feature(g, "/system/weather2", R.string.feature_detail_weather2);
        Ui.navRow(this, g, 0, getString(R.string.weather_cities_title), getString(R.string.weather_cities_settings_detail), v -> startActivity(new Intent(this, WeatherCitiesActivity.class)));
        feature(g, "/system/calendar", R.string.feature_detail_calendar);
        feature(g, ReminderBridge.PROFILE, R.string.feature_detail_reminder);

        g = Ui.section(this, root, getString(R.string.settings_group_phone));
        feature(g, "/system/context", R.string.feature_detail_context);
        smartRelay = Ui.setting(this, g, getString(R.string.main_smart_relay), getString(R.string.main_smart_relay_note),
            Features.smartRelay(this), true, on -> { Features.set(this, Features.SMART_RELAY, on); WatchService.smartRelayChanged(); });
        feature(g, "/wearable/cameracontrol", R.string.feature_detail_cameracontrol);
        cameraVideo = Ui.setting(this, g, getString(R.string.settings_camera_video), getString(R.string.settings_camera_video_detail), CameraVideo.enabled(this), true, on -> {
            if (on && checkSelfPermission(WifiDirect.permission()) != PackageManager.PERMISSION_GRANTED) {
                cameraVideo.sw.setChecked(false); requestPermissions(new String[]{ WifiDirect.permission() }, REQ_CAMERA_VIDEO); return;
            }
            CameraVideo.setEnabled(this, on); updateDependents();
            if (on && CameraVideo.wirelessDisplayOff(this)) askForWirelessDisplay(); });
        videoDelay = Ui.row(this, g, getString(R.string.settings_camera_delay), null, Ui.dp(this, 20));
        videoDelay.setOnClickListener(v -> chooseVideoDelay());
        showVideoDelay();
        feature(g, "/system/lbs-server", R.string.feature_detail_lbs_server);
        feature(g, "/system/webproxy", R.string.feature_detail_webproxy);

        g = Ui.section(this, root, getString(R.string.settings_health));
        feature(g, Features.HEALTH, R.string.feature_detail_watch_pedometer);
        healthFull = Ui.setting(this, g, getString(R.string.main_health_full), getString(R.string.main_health_full_detail),
            Features.healthFull(this), true, on -> { Features.set(this, Features.HEALTH_FULL, on); updateDependents(); });
        cycle = Ui.setting(this, g, getString(R.string.main_cycle), getString(R.string.main_cycle_note), CycleBridge.on(this), true, on -> {
            if (on && !CycleBridge.permitted(this)) { cycle.sw.setChecked(false); requestPermissions(CycleBridge.toRequest(), REQ_CYCLE); return; }
            CycleBridge.set(this, on);
            if (on) askIfNoHistory(); });
        if (!HealthBridge.available(this)) Ui.note(this, root, getString(R.string.main_health_unavailable));

        g = Ui.section(this, root, getString(R.string.settings_group_files));
        feature(g, "/system/voicememo", R.string.feature_detail_voicememo);
        int vs = getSharedPreferences("voicememo", MODE_PRIVATE).getInt("transfer_state", 0);
        voiceAuto = Ui.setting(this, g, getString(R.string.main_voice_auto), getString(R.string.main_voice_auto_detail), vs != 2, true,
            on -> getSharedPreferences("voicememo", MODE_PRIVATE).edit().putInt("transfer_state", on ? 0 : 2).apply());
        feature(g, "/app/gallery/receiver", R.string.feature_detail_gallery_receiver);
        feature(g, "/app/gallery/transfer", R.string.feature_detail_gallery_transfer);
        feature(g, "/system/musictransfer", R.string.feature_detail_musictransfer);
        wifiDirect = Ui.setting(this, g, getString(R.string.settings_wifi_direct), getString(R.string.settings_wifi_direct_detail), WifiDirect.enabled(this), false, on -> {
            if (on && checkSelfPermission(WifiDirect.permission()) != PackageManager.PERMISSION_GRANTED) {
                wifiDirect.sw.setChecked(false); requestPermissions(new String[]{ WifiDirect.permission() }, REQ_WIFI_DIRECT); return;
            }
            WifiDirect.setEnabled(this, on); });
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) wifiDirect.setEnabled(false);

        // A feature added to Features.ALL but not placed above still gets its switch.
        LinearLayout other = null;
        for (String profile : Features.ALL.keySet()) {
            if (profile.equals("/system/hostmanager") || features.containsKey(profile)) continue;   // host manager: Developer options
            if (other == null) other = Ui.section(this, root, getString(R.string.settings_group_other));
            feature(other, profile, 0);
        }
        updateDependents();

        Ui.note(this, root, getString(R.string.main_changes_apply));
        about(root);
    }

    private String seconds(int ms) { return getString(ms == CameraVideo.EARLY_MS ? R.string.camera_delay_usual : R.string.camera_delay_seconds, ms / 1000f); }
    private void showVideoDelay() { Ui.setDetail(videoDelay, getString(R.string.settings_camera_delay_detail, seconds(CameraVideo.earlyMs(this)))); }
    private void chooseVideoDelay() {
        String[] labels = new String[VIDEO_EARLY_MS.length]; int now = -1;
        for (int i = 0; i < labels.length; i++) { labels[i] = seconds(VIDEO_EARLY_MS[i]); if (VIDEO_EARLY_MS[i] == CameraVideo.earlyMs(this)) now = i; }
        new AlertDialog.Builder(this).setTitle(R.string.settings_camera_delay)
            .setSingleChoiceItems(labels, now, (d, i) -> { d.dismiss(); CameraVideo.setEarlyMs(this, VIDEO_EARLY_MS[i]); showVideoDelay(); })
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** The watch connects to the port that Android announces only while the phone's own wireless display is on. */
    private void askForWirelessDisplay() {
        new AlertDialog.Builder(this).setTitle(R.string.camera_video_display_title).setMessage(R.string.camera_video_display_text)
            .setPositiveButton(R.string.camera_video_display_open, (d, w) -> {
                try { startActivity(new Intent(android.provider.Settings.ACTION_CAST_SETTINGS)); }
                catch (android.content.ActivityNotFoundException e) { Ui.toast(this, getString(R.string.camera_video_display_none)); }
            })
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    /** About: which version this is (users quote it in reports), where the source and help are, the licence. */
    private void about(LinearLayout root) {
        LinearLayout g = Ui.section(this, root, getString(R.string.about_title));
        Ui.infoRow(this, g, getString(R.string.about_version), version(this));
        if (getResources().getBoolean(R.bool.check_updates))
            updates = Ui.actionRow(this, g, 0, getString(R.string.updates_check), getString(R.string.updates_check_detail), v -> checkForUpdates());
        Ui.navRow(this, g, 0, getString(R.string.about_source), PROJECT_URL, v -> openStore(PROJECT_URL, null));
        Ui.infoRow(this, g, getString(R.string.about_licence), getString(R.string.about_licence_detail));
        Ui.infoRow(this, g, getString(R.string.about_libraries), getString(R.string.about_libraries_detail));
    }
    private LinearLayout updates;
    private void checkForUpdates() {
        Ui.setRowEnabled(updates, false);
        Ui.setDetail(updates, getString(R.string.updates_checking));
        new Thread(() -> {
            String latest = null;
            try { latest = Updates.latest(); } catch (Exception e) { Log.w("Updates", "check for updates: " + e); }
            final String found = latest;
            runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) updatesAnswer(found); });
        }, "updates").start();
    }
    /** latest: the newest release's version, or null when the check failed. */
    private void updatesAnswer(String latest) {
        Ui.setRowEnabled(updates, true);
        String mine = version(this);
        if (latest == null) { Ui.setDetail(updates, getString(R.string.updates_failed)); return; }
        if (!Updates.newer(latest, mine)) { Ui.setDetail(updates, getString(R.string.updates_none)); return; }
        Ui.setDetail(updates, getString(R.string.updates_available, latest));
        new AlertDialog.Builder(this).setTitle(getString(R.string.updates_available, latest))
            .setMessage(getString(R.string.updates_available_detail, mine, latest))
            .setPositiveButton(R.string.updates_open, (d, w) -> openStore(Updates.LATEST, null))
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    static final String PROJECT_URL = "https://github.com/nicosp/watch-bridge";
    /** The version a release was built as (the tag, without "v"); "dev" in a local build. */
    static String version(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return "dev".equals(v) ? c.getString(R.string.about_version_dev) : v;
        } catch (Exception e) { return "?"; }
    }

    /** A feature's switch (detail 0: no description); off and greyed out if the phone can't do it. */
    private void feature(LinearLayout group, String profile, int detail) {
        Ui.Setting st = Ui.setting(this, group, Features.label(this, profile), detail == 0 ? null : getString(detail), Features.enabled(this, profile), false, on -> {
            if (on && profile.equals(ReminderBridge.PROFILE) && !remindersCanStart()) return;   // switched back off by it
            Features.set(this, profile, on);
            if (on && profile.equals(ReminderBridge.PROFILE)) remindersStartNow();
            updateDependents(); });
        if (!Features.available(this, profile)) st.setEnabled(false);
        features.put(profile, st);
    }
    /** Grey out the settings whose parent is off. */
    private void updateDependents() {
        quiet.setEnabled(Features.enabled(this, "/system/NotificationService"));
        smartRelay.setEnabled(Features.enabled(this, "/system/context"));
        boolean video = Features.enabled(this, "/wearable/cameracontrol") && getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
        cameraVideo.setEnabled(video);
        Ui.setRowEnabled(videoDelay, video && CameraVideo.enabled(this));
        if (history != null) history.setEnabled(Features.enabled(this, "/app/minimessage"));
        boolean health = Features.enabled(this, Features.HEALTH) && HealthBridge.available(this);
        healthFull.setEnabled(health);
        cycle.setEnabled(health && Features.healthFull(this) && CycleBridge.available(this));
        voiceAuto.setEnabled(Features.enabled(this, "/system/voicememo"));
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
            features.get(ReminderBridge.PROFILE).sw.setChecked(false);
            new AlertDialog.Builder(this).setTitle(R.string.reminders_need_tasks_title).setMessage(R.string.reminders_need_tasks)
                .setPositiveButton(R.string.reminders_get_play, (d, w) -> openStore("market://details?id=" + ReminderBridge.PKG,
                    "https://play.google.com/store/apps/details?id=" + ReminderBridge.PKG))
                .setNeutralButton(R.string.reminders_get_fdroid, (d, w) -> openStore("https://f-droid.org/packages/" + ReminderBridge.PKG + "/", null))
                .setNegativeButton(android.R.string.cancel, null).show();
            return false;
        }
        if (!ReminderBridge.permitted(this)) {
            features.get(ReminderBridge.PROFILE).sw.setChecked(false);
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
        catch (Exception e) { if (fallback != null) openStore(fallback, null); else Ui.toast(this, getString(R.string.no_app_for_link)); }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CYCLE) {
            if (CycleBridge.permitted(this)) cycle.sw.setChecked(true);   // its listener turns it on and asks for a period
            else Ui.toast(this, getString(R.string.main_cycle_denied));
        } else if (req == REQ_SMS) {
            if (SmsHistory.permitted(this)) history.sw.setChecked(true);   // its listener turns it on
            else Ui.toast(this, getString(R.string.main_message_history_denied));
        } else if (req == REQ_WIFI_DIRECT) {
            if (checkSelfPermission(WifiDirect.permission()) == PackageManager.PERMISSION_GRANTED) wifiDirect.sw.setChecked(true);
            else Ui.toast(this, getString(R.string.settings_wifi_direct_denied));
        } else if (req == REQ_CAMERA_VIDEO) {
            if (checkSelfPermission(WifiDirect.permission()) == PackageManager.PERMISSION_GRANTED) cameraVideo.sw.setChecked(true);
            else Ui.toast(this, getString(R.string.settings_wifi_direct_denied));
        } else if (req == REQ_TASKS) {
            if (ReminderBridge.permitted(this)) features.get(ReminderBridge.PROFILE).sw.setChecked(true);
            else Ui.toast(this, getString(R.string.reminders_need_permission));
        }
    }
}
