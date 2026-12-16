package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchSettings;

import java.text.DateFormatSymbols;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * The watch's own settings (WatchSettings): Do Not Disturb, notifications, modes and power saving,
 * sound, display, gestures and the Home key, and wake-up. Read from the watch when the screen opens;
 * each change goes to the watch at once, and changes made on the watch show here. Needs a
 * connection. Only the three notification switches the watch never reports are kept on the phone
 * (AndroidHost.notiPref) and sent again on every connect, as Samsung's phone does.
 */
public final class WatchSettingsActivity extends Activity {
    private LinearLayout body;
    private TextView status;
    private boolean asked;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.wset_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body = Ui.column(this); root.addView(body);
        setContentView(scroll);
    }
    @Override protected void onResume() {
        super.onResume();
        WatchService.watchSettingsUi = () -> runOnUiThread(this::render);
        WatchService.statusUi = () -> runOnUiThread(this::render);           // notifications on/off, power saving
        HostManagerSession hm = live();
        if (hm != null && !asked && !hm.settings.known()) refresh();
        render();
    }
    @Override protected void onPause() { super.onPause(); WatchService.watchSettingsUi = null; WatchService.statusUi = null; }
    @Override protected void onStop() { super.onStop(); if (previewPlaying) stopPreview.run(); }   // as Samsung's volume screen
    /** A volume change makes the watch play a sample until told to stop: stop it after a short taste. */
    private boolean previewPlaying;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean tonePlaying;
    private final Runnable stopPreview = () -> {
        boolean tone = tonePlaying; previewPlaying = false; tonePlaying = false;
        HostManagerSession hm = live(); if (hm != null) WatchService.sendHostManager(hm.finishPreview(!tone));
    };
    /** A volume's sample is a short tone; a ringtone or notification sound gets a little longer to be heard. */
    private static final long PREVIEW_MS = 1500, TONE_PREVIEW_MS = 4000;
    private static final int MENU_REFRESH = 1;
    @Override public boolean onCreateOptionsMenu(Menu m) { Ui.barIcon(m, MENU_REFRESH, R.string.faces_refresh, R.drawable.ic_refresh); return true; }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_REFRESH) { refresh(); return true; }
        return super.onOptionsItemSelected(item);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }
    private void refresh() {
        HostManagerSession hm = live();
        if (hm == null || !WatchService.sendHostManager(hm.requestSettings())) { status.setText(R.string.faces_connect_first); return; }
        asked = true; status.setText(R.string.wset_asking);
    }
    private void set(String id, String value) {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); render(); return; }
        if (!WatchService.changeWatchSetting(hm, id, value)) { status.setText(R.string.faces_connect_first); render(); return; }
        status.setText(R.string.wset_sent);
        boolean tone = WatchSettings.RINGTONE.equals(id) || WatchSettings.NOTI_SOUND.equals(id);
        if (WatchSettings.VOLUMES.contains(id) || tone) {
            if (previewPlaying && tonePlaying != tone) { main.removeCallbacks(stopPreview); stopPreview.run(); }   // stop the other kind first
            previewPlaying = true; tonePlaying = tone;
            main.removeCallbacks(stopPreview); main.postDelayed(stopPreview, tone ? TONE_PREVIEW_MS : PREVIEW_MS);
        }
        render();
    }

    private void render() {
        body.removeAllViews();
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        WatchSettings s = hm.settings;
        if (!s.known()) { if (!asked) status.setText(""); return; }
        if (status.getText().toString().equals(getString(R.string.wset_asking))) status.setText("");

        LinearLayout dnd = Ui.section(this, body, getString(R.string.wset_dnd));
        boolean canSync = DndSync.available();
        Ui.Setting sync = Ui.setting(this, dnd, getString(R.string.wset_dnd_sync), getString(canSync ? R.string.wset_dnd_sync_detail : R.string.wset_dnd_sync_no_access),
            DndSync.on(this), false, on -> {
                Features.set(this, Features.DND_SYNC, on); hm.syncDnd = on;
                if (on) { DndSync.phoneChanged(this); status.setText(R.string.wset_dnd_sync_started); }
            });
        sync.setEnabled(canSync || DndSync.on(this));
        String until = s.get(WatchSettings.DND_UNTIL);
        boolean timed = s.on(WatchSettings.DND_NOW) && until != null && until.matches("\\d\\d:\\d\\d");
        if (s.has(WatchSettings.DND_NOW))
            Ui.setting(this, dnd, getString(R.string.wset_dnd_now), timed ? getString(R.string.wset_dnd_until_detail, time(until)) : getString(R.string.wset_dnd_now_detail),
                s.on(WatchSettings.DND_NOW), false, on -> set(WatchSettings.DND_NOW, String.valueOf(on)));
        if (s.has(WatchSettings.DND_UNTIL))
            Ui.navRow(this, dnd, 0, getString(R.string.wset_dnd_until), timed ? time(until) : getString(R.string.wset_dnd_until_choose), v -> {
                Calendar c = Calendar.getInstance(); c.add(Calendar.HOUR_OF_DAY, 1);
                pickTime(WatchSettings.DND_UNTIL, timed ? until : String.format(Locale.ROOT, "%02d:00", c.get(Calendar.HOUR_OF_DAY)));
            });
        toggle(dnd, s, WatchSettings.DND_SCHEDULED, R.string.wset_dnd_scheduled, 0);
        if (s.has(WatchSettings.DND_START) && s.has(WatchSettings.DND_END)) {
            boolean on = s.on(WatchSettings.DND_SCHEDULED);
            LinearLayout from = Ui.navRow(this, dnd, 0, getString(R.string.wset_dnd_from), time(s.get(WatchSettings.DND_START)), v -> pickTime(WatchSettings.DND_START, s.get(WatchSettings.DND_START)));
            LinearLayout to = Ui.navRow(this, dnd, 0, getString(R.string.wset_dnd_to), time(s.get(WatchSettings.DND_END)), v -> pickTime(WatchSettings.DND_END, s.get(WatchSettings.DND_END)));
            Ui.setRowEnabled(from, on); Ui.setRowEnabled(to, on);
            if (s.has(WatchSettings.DND_DAYS)) {
                LinearLayout days = Ui.navRow(this, dnd, 0, getString(R.string.wset_dnd_days), daysText(s.days(WatchSettings.DND_DAYS)), v -> pickDays(s.days(WatchSettings.DND_DAYS)));
                Ui.setRowEnabled(days, on);
            }
        }
        LinearLayout noti = Ui.section(this, body, getString(R.string.wset_noti));
        if (hm.notificationsOn != null)
            Ui.setting(this, noti, getString(R.string.wset_noti_on), getString(R.string.wset_noti_on_detail), hm.notificationsOn, false, on -> {
                HostManagerSession h = live();
                if (h == null || !WatchService.sendHostManager(h.setNotificationsOn(on))) { status.setText(R.string.faces_connect_first); render(); return; }
                status.setText(R.string.wset_sent);
            });
        notiPref(noti, HostManagerSession.NOTI_SCREEN_ON, false, R.string.wset_noti_screen, R.string.wset_noti_kept);
        notiPref(noti, HostManagerSession.NOTI_DETAILS, true, R.string.wset_noti_details, R.string.wset_noti_details_detail);
        notiPref(noti, HostManagerSession.NOTI_ONLY_WORN, true, R.string.wset_noti_only_worn, R.string.wset_noti_only_worn_detail);

        LinearLayout modes = Ui.section(this, body, getString(R.string.wset_modes));
        if (hm.powerSaving != null) {
            Ui.Setting ps = Ui.setting(this, modes, getString(R.string.wset_power_saving),
                getString(hm.powerSavingChanging ? R.string.wset_power_saving_changing : R.string.wset_power_saving_detail), hm.powerSaving, false, on -> {
                    if (!on) { powerSaving(false); return; }
                    new AlertDialog.Builder(this).setTitle(R.string.wset_power_saving).setMessage(R.string.wset_power_saving_message)
                        .setNegativeButton(android.R.string.cancel, (d, w) -> render()).setOnCancelListener(d -> render())
                        .setPositiveButton(R.string.wset_power_saving_confirm, (d, w) -> powerSaving(true)).show();
                });
            ps.setEnabled(!hm.powerSavingChanging);
        }
        toggle(modes, s, WatchSettings.THEATER, R.string.wset_theater, R.string.wset_theater_detail);
        if (s.has(WatchSettings.THEATER_HOURS)) {
            String[] hours = new String[4];
            for (int i = 0; i < hours.length; i++) hours[i] = getResources().getQuantityString(R.plurals.wset_hours, i + 1, i + 1);
            int at; try { at = Integer.parseInt(s.get(WatchSettings.THEATER_HOURS)) - 1; } catch (Exception e) { at = -1; }   // the index is the hours, 1-4
            final int chosen = at;
            Ui.navRow(this, modes, 0, getString(R.string.wset_theater_hours), chosen >= 0 && chosen < hours.length ? hours[chosen] : null,
                v -> choose(R.string.wset_theater_hours, hours, chosen, i -> set(WatchSettings.THEATER_HOURS, String.valueOf(i + 1))));
        }
        toggle(modes, s, WatchSettings.GOODNIGHT, R.string.wset_goodnight, R.string.wset_goodnight_detail);
        toggle(modes, s, WatchSettings.GOODNIGHT_DAILY, R.string.wset_goodnight_daily, R.string.wset_goodnight_daily_detail);

        LinearLayout sound = Ui.section(this, body, getString(R.string.wset_sound));
        if (s.has(WatchSettings.SOUND_MODE)) {
            String[] labels = { getString(R.string.wset_mode_sound), getString(R.string.wset_mode_vibrate), getString(R.string.wset_mode_mute) };
            List<String> values = WatchSettings.SETTINGS.get(WatchSettings.SOUND_MODE).values;
            int at = values.indexOf(s.get(WatchSettings.SOUND_MODE));
            Ui.navRow(this, sound, 0, getString(R.string.wset_sound_mode), at >= 0 ? labels[at] : s.get(WatchSettings.SOUND_MODE),
                v -> choose(R.string.wset_sound_mode, labels, at, i -> set(WatchSettings.SOUND_MODE, values.get(i))));
        }
        indexed(sound, s, WatchSettings.VIBRATION, R.string.wset_vibration, null);
        toggle(sound, s, WatchSettings.VIBRATE_WITH_SOUND, R.string.wset_vibrate_with_sound, 0);
        toggle(sound, s, WatchSettings.TOUCH_SOUND, R.string.wset_touch_sound, 0);
        int[] volNames = { R.string.wset_vol_ringtone, R.string.wset_vol_media, R.string.wset_vol_notification, R.string.wset_vol_system, R.string.wset_vol_bixby };
        for (int i = 0; i < volNames.length; i++) {
            String id = WatchSettings.VOLUMES.get(i); int name = volNames[i];
            if (s.has(id)) Ui.navRow(this, sound, 0, getString(name), getString(R.string.wset_volume_value, s.get(id), 15), v -> pickLevel(name, id, s.get(id), 0, 15));
        }
        indexed(sound, s, WatchSettings.RINGTONE, R.string.wset_ringtone, null);
        if (s.has(WatchSettings.NOTI_SOUND)) {
            String[] names = WatchSettings.notiSoundNames(hm.watchModel).toArray(new String[0]);
            int at; try { at = Integer.parseInt(s.get(WatchSettings.NOTI_SOUND).trim()); } catch (Exception e) { at = -1; }
            final int chosen = at;
            Ui.navRow(this, sound, 0, getString(R.string.wset_noti_sound), chosen >= 0 && chosen < names.length ? names[chosen] : null,
                v -> choose(R.string.wset_noti_sound, names, chosen, i -> set(WatchSettings.NOTI_SOUND, String.valueOf(i))));
        }
        indexed(sound, s, WatchSettings.RING_VIBRATION, R.string.wset_ring_vibration, null);
        indexed(sound, s, WatchSettings.NOTI_VIBRATION, R.string.wset_noti_vibration, null);
        toggle(sound, s, WatchSettings.LONG_VIBRATION, R.string.wset_long_vibration, 0);
        toggle(sound, s, WatchSettings.HOURLY_CHIME, R.string.wset_hourly_chime, 0);
        toggle(sound, s, WatchSettings.TICKING_SOUND, R.string.wset_ticking_sound, 0);
        toggle(sound, s, WatchSettings.SCREEN_LOCK_SOUND, R.string.wset_screen_lock_sound, 0);
        toggle(sound, s, WatchSettings.CHARGING_SOUND, R.string.wset_charging_sound, 0);
        toggle(sound, s, WatchSettings.KEYPAD_TONE, R.string.wset_keypad_tone, 0);
        toggle(sound, s, WatchSettings.VIBRATION_FEEDBACK, R.string.wset_vibration_feedback, 0);

        LinearLayout display = Ui.section(this, body, getString(R.string.wset_display));
        if (s.has(WatchSettings.BRIGHTNESS))
            Ui.navRow(this, display, 0, getString(R.string.wset_brightness), getString(R.string.wset_brightness_value, s.get(WatchSettings.BRIGHTNESS)), v -> pickBrightness(s));
        toggle(display, s, WatchSettings.AUTO_LOW_BRIGHTNESS, R.string.wset_auto_low, R.string.wset_auto_low_detail);
        indexed(display, s, WatchSettings.SCREEN_TIMEOUT, R.string.wset_timeout, this::seconds);
        if (s.has(WatchSettings.SHOW_LAST_APP)) {
            String[] within = { getString(R.string.wset_last_app_20s), getString(R.string.wset_last_app_2m), getString(R.string.wset_last_app_1h) };
            int at; try { at = Integer.parseInt(s.get(WatchSettings.SHOW_LAST_APP).trim()); } catch (Exception e) { at = -1; }
            final int chosen = at;
            Ui.navRow(this, display, 0, getString(R.string.wset_show_last_app), chosen >= 0 && chosen < within.length ? within[chosen] : null,
                v -> choose(R.string.wset_show_last_app, within, chosen, i -> set(WatchSettings.SHOW_LAST_APP, String.valueOf(i))));
        }
        toggle(display, s, WatchSettings.ALWAYS_ON, R.string.wset_always_on, R.string.wset_always_on_detail);
        toggle(display, s, WatchSettings.NOTI_INDICATOR, R.string.wset_noti_indicator, R.string.wset_noti_indicator_detail);
        toggle(display, s, WatchSettings.CHARGING_INFO, R.string.wset_charging_info, 0);
        toggle(display, s, WatchSettings.STATUS_ICONS, R.string.wset_status_icons, R.string.wset_status_icons_detail);
        toggle(display, s, WatchSettings.ONGOING_ICON, R.string.wset_ongoing_icon, R.string.wset_ongoing_icon_detail);
        if (s.has(WatchSettings.ONGOING_POSITION)) {
            String[] where = { getString(R.string.wset_ongoing_centre), getString(R.string.wset_ongoing_right), getString(R.string.wset_ongoing_left) };
            int at; try { at = Integer.parseInt(s.get(WatchSettings.ONGOING_POSITION)); } catch (Exception e) { at = -1; }
            final int chosen = at;
            Ui.navRow(this, display, 0, getString(R.string.wset_ongoing_position), chosen >= 0 && chosen < where.length ? where[chosen] : null,
                v -> choose(R.string.wset_ongoing_position, where, chosen, i -> set(WatchSettings.ONGOING_POSITION, String.valueOf(i))));
        }

        LinearLayout keys = Ui.section(this, body, getString(R.string.wset_keys));
        indexed(keys, s, WatchSettings.DOUBLE_PRESS, R.string.wset_double_press, null);
        indexed(keys, s, WatchSettings.PRESS_AND_HOLD, R.string.wset_press_and_hold, null);
        toggle(keys, s, WatchSettings.EASY_MUTE, R.string.wset_easy_mute, R.string.wset_easy_mute_detail);
        toggle(keys, s, WatchSettings.GESTURE_ANSWER, R.string.wset_gesture_answer, R.string.wset_gesture_answer_detail);
        toggle(keys, s, WatchSettings.TOUCH_SENSITIVITY, R.string.wset_touch_sensitivity, R.string.wset_touch_sensitivity_detail);

        LinearLayout wake = Ui.section(this, body, getString(R.string.wset_wake));
        toggle(wake, s, WatchSettings.WAKE_GESTURE, R.string.wset_wake_gesture, 0);
        toggle(wake, s, WatchSettings.WAKE_BEZEL, R.string.wset_wake_bezel, 0);
        toggle(wake, s, WatchSettings.WAKE_TOUCH, R.string.wset_wake_touch, 0);
        for (LinearLayout sec : new LinearLayout[] { dnd, noti, modes, sound, display, keys, wake })
            if (sec.getChildCount() == 0) { sec.setVisibility(View.GONE); View head = body.getChildAt(body.indexOfChild(sec) - 1); if (head != null) head.setVisibility(View.GONE); }
    }

    /** A notification switch the phone keeps: shown with Samsung's default until chosen; stored, then sent. */
    private void notiPref(LinearLayout sec, String key, boolean dflt, int title, int detail) {
        Boolean v = AndroidHost.notiPref(this, key);
        Ui.setting(this, sec, getString(title), detail == 0 ? null : getString(detail), v != null ? v : dflt, false, on -> {
            HostManagerSession h = live();
            if (h == null || !WatchService.sendHostManager(h.setNotiPref(key, on))) { status.setText(R.string.faces_connect_first); render(); return; }
            AndroidHost.setNotiPref(this, key, on);
            status.setText(R.string.wset_sent);
        });
    }
    private void powerSaving(boolean on) {
        HostManagerSession h = live();
        if (h == null || !WatchService.sendHostManager(h.setPowerSaving(on))) { status.setText(R.string.faces_connect_first); render(); return; }
        status.setText(R.string.wset_power_saving_sent);
        render();
    }
    private void pickLevel(int title, String id, String nowText, int min, int max) {
        int now; try { now = Integer.parseInt(nowText); } catch (Exception e) { now = min; }
        LinearLayout box = Ui.column(this); int p = Ui.dp(this, 24); box.setPadding(p, p / 2, p, 0);
        TextView label = new TextView(this); label.setText(getString(R.string.wset_volume_value, String.valueOf(now), max)); box.addView(label);
        SeekBar bar = new SeekBar(this); bar.setMax(max - min); bar.setProgress(now - min); box.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) { label.setText(getString(R.string.wset_volume_value, String.valueOf(v + min), max)); }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        final int was = now;
        new AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton(android.R.string.ok, (d, w) -> { if (bar.getProgress() + min != was) set(id, String.valueOf(bar.getProgress() + min)); })
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    private void toggle(LinearLayout sec, WatchSettings s, String id, int title, int detail) {
        if (!s.has(id)) return;
        Ui.setting(this, sec, getString(title), detail == 0 ? null : getString(detail), s.on(id), false, on -> set(id, String.valueOf(on)));
    }
    /** A choice from the watch's own list (attribute "index"); label turns an item into text, or null to show it as sent. */
    private void indexed(LinearLayout sec, WatchSettings s, String id, int title, Function<String, String> label) {
        if (!s.has(id)) return;
        List<String> items = s.items(id); if (items.isEmpty()) return;
        String[] labels = new String[items.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = label == null ? items.get(i) : label.apply(items.get(i));
        int at; try { at = Integer.parseInt(s.get(id)); } catch (Exception e) { at = -1; }
        final int chosen = at;
        Ui.navRow(this, sec, 0, getString(title), chosen >= 0 && chosen < labels.length ? labels[chosen] : null,
            v -> choose(title, labels, chosen, i -> set(id, String.valueOf(i))));
    }
    private void choose(int title, String[] labels, int chosen, IntConsumer pick) {
        new AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(labels, chosen, (d, i) -> { d.dismiss(); if (i != chosen) pick.accept(i); })
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    private void pickBrightness(WatchSettings s) {
        int now; try { now = Integer.parseInt(s.get(WatchSettings.BRIGHTNESS)); } catch (Exception e) { now = 5; }
        LinearLayout box = Ui.column(this); int p = Ui.dp(this, 24); box.setPadding(p, p / 2, p, 0);
        TextView label = new TextView(this); label.setText(getString(R.string.wset_brightness_value, String.valueOf(now))); box.addView(label);
        SeekBar bar = new SeekBar(this); bar.setMax(9); bar.setProgress(now - 1); box.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) { label.setText(getString(R.string.wset_brightness_value, String.valueOf(v + 1))); }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        final int was = now;
        new AlertDialog.Builder(this).setTitle(R.string.wset_brightness).setView(box)
            .setPositiveButton(android.R.string.ok, (d, w) -> { if (bar.getProgress() + 1 != was) set(WatchSettings.BRIGHTNESS, String.valueOf(bar.getProgress() + 1)); })
            .setNegativeButton(android.R.string.cancel, null).show();
    }
    /** The days of the week in the phone's order (its first day first), as Calendar.DAY_OF_WEEK - 1 (0 = Sunday, as the watch). */
    private static int[] weekOrder() {
        int first = Calendar.getInstance().getFirstDayOfWeek() - 1; int[] o = new int[7];
        for (int i = 0; i < 7; i++) o[i] = (first + i) % 7;
        return o;
    }
    private String daysText(boolean[] d) {
        int n = 0; for (boolean b : d) if (b) n++;
        if (n == 7) return getString(R.string.wset_days_every);
        if (n == 5 && !d[0] && !d[6]) return getString(R.string.wset_days_weekdays);
        if (n == 2 && d[0] && d[6]) return getString(R.string.wset_days_weekends);
        String[] names = DateFormatSymbols.getInstance().getShortWeekdays();      // index Calendar.SUNDAY (1) ..
        StringBuilder b = new StringBuilder();
        for (int i : weekOrder()) if (d[i]) b.append(b.length() == 0 ? "" : ", ").append(names[i + 1]);
        return b.toString();
    }
    private void pickDays(boolean[] now) {
        int[] order = weekOrder(); String[] names = DateFormatSymbols.getInstance().getWeekdays();
        String[] labels = new String[7]; boolean[] checked = new boolean[7];
        for (int i = 0; i < 7; i++) { labels[i] = names[order[i] + 1]; checked[i] = now[order[i]]; }
        AlertDialog d = new AlertDialog.Builder(this).setTitle(R.string.wset_dnd_days)
            .setMultiChoiceItems(labels, checked, (dlg, i, on) -> {
                checked[i] = on;
                boolean any = false; for (boolean c : checked) any |= c;
                ((AlertDialog) dlg).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(any);          // the watch needs at least one day
            })
            .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                boolean[] days = new boolean[7];
                for (int i = 0; i < 7; i++) days[order[i]] = checked[i];
                String v = WatchSettings.daysValue(days);
                if (v != null && !v.equals(WatchSettings.daysValue(now))) set(WatchSettings.DND_DAYS, v);
            })
            .setNegativeButton(android.R.string.cancel, null).create();
        d.show();
    }
    private void pickTime(String id, String hhmm) {
        int h = 0, m = 0;
        try { h = Integer.parseInt(hhmm.substring(0, 2)); m = Integer.parseInt(hhmm.substring(3, 5)); } catch (Exception ignored) {}
        new TimePickerDialog(this, (v, hh, mm) -> set(id, String.format(Locale.ROOT, "%02d:%02d", hh, mm)), h, m, DateFormat.is24HourFormat(this)).show();
    }
    /** "HH:mm" in the phone's time format. */
    private String time(String hhmm) {
        try {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, Integer.parseInt(hhmm.substring(0, 2))); c.set(Calendar.MINUTE, Integer.parseInt(hhmm.substring(3, 5)));
            return DateFormat.getTimeFormat(this).format(c.getTime());
        } catch (Exception e) { return hhmm; }
    }
    /** "30" -> "30 seconds", "300" -> "5 minutes". */
    private String seconds(String s) {
        try {
            int n = Integer.parseInt(s.trim());
            return n % 60 == 0 ? getResources().getQuantityString(R.plurals.wset_minutes, n / 60, n / 60) : getResources().getQuantityString(R.plurals.wset_seconds, n, n);
        } catch (Exception e) { return s; }
    }
}
