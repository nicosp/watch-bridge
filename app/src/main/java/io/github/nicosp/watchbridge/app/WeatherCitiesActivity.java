package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.OpenMeteo;

import java.util.ArrayList;
import java.util.List;

/**
 * Weather locations: the cities the watch's weather app shows after the current location. Opened
 * from Settings, and by the watch's own "Add location" (SHOW_SETTING_ON_DEVICE). Each change sends
 * the watch fresh weather.
 */
public final class WeatherCitiesActivity extends Activity {
    /** Open the "Add a city" box at once: the watch's own "Add location" button. */
    static final String EXTRA_ADD = "add";
    private LinearLayout list;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.weather_cities_intro, WeatherCities.MAX));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        list = Ui.section(this, root, getString(R.string.weather_cities_title));
        setContentView(scroll);
        render();
        if (b == null && getIntent().getBooleanExtra(EXTRA_ADD, false) && WeatherCities.list(this).size() < WeatherCities.MAX) ask();
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
    /** When this screen was last shown: ContextLauncher.openOwn checks it opened. */
    static volatile long resumedMs;
    @Override protected void onResume() { super.onResume(); resumedMs = System.currentTimeMillis(); }

    private void render() {
        list.removeAllViews();
        Ui.infoRow(this, list, getString(R.string.weather_cities_current), getString(R.string.weather_cities_current_detail));
        List<OpenMeteo.Place> cities = WeatherCities.list(this);
        for (int i = 0; i < cities.size(); i++) {
            final int at = i; OpenMeteo.Place pl = cities.get(i);
            ItemRows.add(this, list, pl.name, pl.label().equals(pl.name) ? null : pl.label(), i, cities.size(), false, true, how -> act(at, how));
        }
        if (cities.size() < WeatherCities.MAX) Ui.actionRow(this, list, R.drawable.ic_add, getString(R.string.weather_cities_add), null, v -> ask());
        else Ui.infoRow(this, list, getString(R.string.weather_cities_full, WeatherCities.MAX), null);
    }

    private void act(int i, int how) {
        List<OpenMeteo.Place> l = new ArrayList<>(WeatherCities.list(this));
        if (i >= l.size()) return;
        if (how == ItemRows.DELETE) l.remove(i);
        else { List<OpenMeteo.Place> m = ItemRows.moved(l, i, how); if (m == null) return; l = m; }
        WeatherCities.save(this, l);
        status.setText(R.string.weather_cities_sent);
        render();
    }

    private void ask() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        e.setHint(R.string.weather_cities_hint);
        LinearLayout box = new LinearLayout(this); int p = Ui.dp(this, 20); box.setPadding(p, p / 2, p, 0); box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog d = new AlertDialog.Builder(this)
            .setTitle(R.string.weather_cities_add)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.weather_cities_search, (dlg, w) -> search(e.getText().toString().trim()))
            .create();
        e.setOnEditorActionListener((v, id, ev) -> { if (id != EditorInfo.IME_ACTION_SEARCH) return false; d.dismiss(); search(e.getText().toString().trim()); return true; });
        if (d.getWindow() != null) d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        e.requestFocus();
    }

    /** Find the name off the main thread, then let the user pick one of the places found. */
    private void search(String name) {
        if (name.isEmpty()) return;
        status.setText(R.string.weather_cities_searching);
        new Thread(() -> {
            List<OpenMeteo.Place> found; String err = null;
            try { found = WeatherCities.search(this, name); } catch (Exception ex) { found = List.of(); err = ex.getMessage(); }
            List<OpenMeteo.Place> f = found; String failed = err;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (failed != null) { status.setText(getString(R.string.weather_cities_failed)); return; }
                if (f.isEmpty()) { status.setText(getString(R.string.weather_cities_none, name)); return; }
                status.setText("");
                String[] labels = new String[f.size()];
                for (int i = 0; i < labels.length; i++) labels[i] = f.get(i).label();
                new AlertDialog.Builder(this).setTitle(R.string.weather_cities_pick)
                    .setItems(labels, (dlg, which) -> add(f.get(which)))
                    .setNegativeButton(android.R.string.cancel, null).show();
            });
        }, "weather-search").start();
    }

    private void add(OpenMeteo.Place pl) {
        List<OpenMeteo.Place> l = new ArrayList<>(WeatherCities.list(this));
        if (WeatherCities.contains(l, pl)) { status.setText(getString(R.string.weather_cities_already, pl.name)); return; }
        if (l.size() >= WeatherCities.MAX) return;
        l.add(pl);
        WeatherCities.save(this, l);
        status.setText(R.string.weather_cities_sent);
        render();
    }
}
