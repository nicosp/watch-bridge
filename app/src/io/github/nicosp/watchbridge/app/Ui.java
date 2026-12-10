package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.Consumer;

/** Small view helpers shared by the screens (no layout XML in this app; text is in app/res/values/strings.xml). */
final class Ui {
    private Ui() {}

    /** Follow the system's dark / light setting (call before super.onCreate). Chosen in code because the
     *  app defines no theme resources; a theme change recreates the activity. */
    static void applyTheme(Activity a) {
        int night = a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        a.setTheme(night == Configuration.UI_MODE_NIGHT_YES
            ? android.R.style.Theme_DeviceDefault : android.R.style.Theme_DeviceDefault_Light_DarkActionBar);
    }
    static int dp(Activity a, int v) { return (int) (v * a.getResources().getDisplayMetrics().density); }

    /** The theme's primary text colour (a plain TextView defaults to the secondary one). */
    static ColorStateList primary(Activity a) {
        TypedArray t = a.obtainStyledAttributes(new int[]{ android.R.attr.textColorPrimary });
        try { return t.getColorStateList(0); } finally { t.recycle(); }
    }
    static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    static TextView header(Activity a, LinearLayout root, String t) {
        TextView v = new TextView(a); v.setText(t); v.setTextSize(17); v.setTypeface(null, Typeface.BOLD); v.setTextColor(primary(a));
        v.setPadding(0, dp(a, 20), 0, dp(a, 6)); root.addView(v); return v;
    }
    static TextView text(Activity a, LinearLayout root, String t) {
        TextView v = new TextView(a); v.setText(t); v.setTextSize(15); v.setTextColor(primary(a)); v.setPadding(0, dp(a, 2), 0, dp(a, 2)); root.addView(v); return v;
    }
    static TextView note(Activity a, LinearLayout root, String t) {
        TextView v = new TextView(a); v.setText(t); v.setTextSize(13); v.setAlpha(0.75f); v.setPadding(0, dp(a, 2), 0, dp(a, 6)); root.addView(v); return v;
    }
    static Button button(Activity a, LinearLayout root, String t, View.OnClickListener l) {
        Button b = new Button(a); b.setText(t); b.setAllCaps(false); b.setOnClickListener(l); root.addView(b); return b;
    }
    static Switch switchRow(Activity a, LinearLayout root, String t, boolean on, Consumer<Boolean> change) {
        Switch s = new Switch(a); s.setText(t); s.setTextSize(15); s.setChecked(on);
        s.setPadding(0, dp(a, 6), 0, dp(a, 6)); s.setOnCheckedChangeListener((x, c) -> change.accept(c)); root.addView(s); return s;
    }
    /** A rounded, lightly tinted panel; the tint is translucent so it works in light and dark themes. */
    static LinearLayout card(Activity a, LinearLayout root, int argb) {
        LinearLayout c = column(a);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(argb); bg.setCornerRadius(dp(a, 14)); c.setBackground(bg);
        int p = dp(a, 16); c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(a, 8), 0, dp(a, 8)); root.addView(c, lp); return c;
    }
    static final int OK = 0x332E7D32, WARN = 0x33F9A825, BAD = 0x33C62828, NEUTRAL = 0x22808080;

    static void toast(Activity a, String m) { Toast.makeText(a, m, Toast.LENGTH_LONG).show(); }

    /** Export diagnostics: ask where to save, then write the zip (see onExportResult). */
    static void startExport(Activity a, int req) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, "watchbridge-diagnostics-" + System.currentTimeMillis() + ".zip");
        a.startActivityForResult(i, req);
    }
    static void onExportResult(Activity a, Intent data) {
        if (data == null || data.getData() == null) return;
        new Thread(() -> {
            try { int n = DiagnosticsExport.write(a, data.getData()); a.runOnUiThread(() -> toast(a, a.getString(io.github.nicosp.watchbridge.R.string.export_done, n))); }
            catch (Exception e) { a.runOnUiThread(() -> toast(a, a.getString(io.github.nicosp.watchbridge.R.string.export_failed, e.getMessage()))); }
        }).start();
    }
}
