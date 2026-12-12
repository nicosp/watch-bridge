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
 * The watch's own settings (WatchSettings): Do Not Disturb, theater and goodnight modes, sound,
 * display and wake-up. Read from the watch when the screen opens; each change goes to the watch at
 * once, and changes made on the watch show here. Needs a connection; nothing is saved on the phone.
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
        HostManagerSession hm = live();
        if (hm != null && !asked && !hm.settings.known()) refresh();
        render();
    }
    @Override protected void onPause() { super.onPause(); WatchService.watchSettingsUi = null; }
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
        List<HostManagerSession.Out> outs = hm.changeSetting(id, value);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); render(); return; }
        status.setText(R.string.wset_sent);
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
        LinearLayout modes = Ui.section(this, body, getString(R.string.wset_modes));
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

        LinearLayout display = Ui.section(this, body, getString(R.string.wset_display));
        if (s.has(WatchSettings.BRIGHTNESS))
            Ui.navRow(this, display, 0, getString(R.string.wset_brightness), getString(R.string.wset_brightness_value, s.get(WatchSettings.BRIGHTNESS)), v -> pickBrightness(s));
        toggle(display, s, WatchSettings.AUTO_LOW_BRIGHTNESS, R.string.wset_auto_low, R.string.wset_auto_low_detail);
        indexed(display, s, WatchSettings.SCREEN_TIMEOUT, R.string.wset_timeout, this::seconds);
        toggle(display, s, WatchSettings.ALWAYS_ON, R.string.wset_always_on, R.string.wset_always_on_detail);
        toggle(display, s, WatchSettings.NOTI_INDICATOR, R.string.wset_noti_indicator, R.string.wset_noti_indicator_detail);

        LinearLayout wake = Ui.section(this, body, getString(R.string.wset_wake));
        toggle(wake, s, WatchSettings.WAKE_GESTURE, R.string.wset_wake_gesture, 0);
        toggle(wake, s, WatchSettings.WAKE_BEZEL, R.string.wset_wake_bezel, 0);
        toggle(wake, s, WatchSettings.WAKE_TOUCH, R.string.wset_wake_touch, 0);
        for (LinearLayout sec : new LinearLayout[] { dnd, modes, sound, display, wake })
            if (sec.getChildCount() == 0) { sec.setVisibility(View.GONE); View head = body.getChildAt(body.indexOfChild(sec) - 1); if (head != null) head.setVisibility(View.GONE); }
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
