package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.github.nicosp.watchbridge.R;

import java.util.Calendar;
import java.util.function.Consumer;

/** Small view helpers shared by the screens (no layout XML in this app; text is in app/res/values/strings.xml). */
final class Ui {
    private Ui() {}

    /** Follow the system's dark / light setting (call before super.onCreate), with the system's own
     *  themes; a theme change recreates the activity. */
    static void applyTheme(Activity a) {
        boolean night = (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        a.setTheme(night ? android.R.style.Theme_DeviceDefault : android.R.style.Theme_DeviceDefault_Light_DarkActionBar);
        if (night) a.getTheme().applyStyle(R.style.DarkNavigationBar, true);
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
        TextView v = new TextView(a); v.setText(t); v.setTextSize(17); v.setTypeface(null, Typeface.BOLD); v.setAccessibilityHeading(true); v.setTextColor(primary(a));
        v.setPadding(0, dp(a, 20), 0, dp(a, 6)); root.addView(v); return v;
    }
    static TextView text(Activity a, LinearLayout root, String t) {
        TextView v = new TextView(a); v.setText(t); v.setTextSize(15); v.setTextColor(primary(a)); v.setPadding(0, dp(a, 2), 0, dp(a, 2)); root.addView(v); return v;
    }
    static TextView note(Activity a, LinearLayout root, String t) {
        TextView v = new TextView(a); v.setText(t); v.setTextSize(13); v.setTextColor(secondary(a)); v.setPadding(0, dp(a, 2), 0, dp(a, 6)); root.addView(v); return v;
    }
    static Button button(Activity a, LinearLayout root, String t, View.OnClickListener l) {
        Button b = new Button(a); b.setText(t); b.setAllCaps(false); b.setOnClickListener(l); root.addView(b); return b;
    }
    static Switch switchRow(Activity a, LinearLayout root, String t, boolean on, Consumer<Boolean> change) {
        Switch s = new Switch(a); s.setText(t); s.setTextSize(15); s.setChecked(on);
        s.setPadding(0, dp(a, 6), 0, dp(a, 6)); s.setOnCheckedChangeListener((x, c) -> change.accept(c)); root.addView(s); return s;
    }
    /** The one action that moves a screen forward: filled with the theme's accent colour, its text
     *  black or white, whichever reads better on it; greyed out while disabled. */
    static Button primaryButton(Activity a, LinearLayout root, String t, View.OnClickListener l) {
        Button b = new Button(a); b.setText(t); b.setAllCaps(false); b.setOnClickListener(l);
        TypedArray ta = a.obtainStyledAttributes(new int[]{ android.R.attr.colorAccent });
        int accent; try { accent = ta.getColor(0, 0xFF3F51B5); } finally { ta.recycle(); }
        GradientDrawable bg = new GradientDrawable(); bg.setColor(accent); bg.setCornerRadius(dp(a, 24));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null));
        b.setTextColor(Color.luminance(accent) > 0.5f ? Color.BLACK : Color.WHITE);
        b.setMinHeight(dp(a, 48)); b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(a, 8), 0, dp(a, 4));
        root.addView(b, lp);
        return b;
    }
    /** Grey a primary button out (or back): a filled button shows no disabled look of its own. */
    static void setButtonEnabled(Button b, boolean on) { b.setEnabled(on); b.setAlpha(on ? 1f : 0.45f); }
    /** An indeterminate spinner (waiting for the watch). */
    static ProgressBar spinner(Activity a, LinearLayout root) {
        ProgressBar p = new ProgressBar(a); p.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40));
        lp.gravity = Gravity.CENTER_HORIZONTAL; lp.setMargins(0, dp(a, 16), 0, dp(a, 16));
        root.addView(p, lp);
        return p;
    }
    /** A rounded, lightly tinted panel; the tint is translucent so it works in light and dark themes. */
    static LinearLayout card(Activity a, LinearLayout root, int argb) {
        LinearLayout c = column(a);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(argb); bg.setCornerRadius(dp(a, 14)); c.setBackground(bg);
        int p = dp(a, 16); c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(a, 8), 0, dp(a, 8)); root.addView(c, lp); return c;
    }
    /** A title-bar icon (always shown, white: the action bar is dark in both themes). */
    static MenuItem barIcon(Menu m, int id, int title, int icon) {
        MenuItem it = m.add(0, id, 0, title);
        it.setIcon(icon).setIconTintList(ColorStateList.valueOf(Color.WHITE));
        it.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return it;
    }

    // ---------------------------------------------------------------- lists (main screen, Settings)
    /** The theme's secondary text colour, for icons and descriptions. */
    static ColorStateList secondary(Activity a) {
        TypedArray t = a.obtainStyledAttributes(new int[]{ android.R.attr.textColorSecondary });
        try { return t.getColorStateList(0); } finally { t.recycle(); }
    }
    /** A header (null: none) and, under it, a panel to hold rows (navRow, setting). */
    static LinearLayout section(Activity a, LinearLayout root, String title) {
        if (title != null) header(a, root, title);
        LinearLayout c = card(a, root, NEUTRAL);
        c.setPadding(0, dp(a, 4), 0, dp(a, 4));
        ((LinearLayout.LayoutParams) c.getLayoutParams()).setMargins(0, 0, 0, dp(a, 4));
        return c;
    }
    /** A tappable row: icon (0: none), title, a one-line description and a chevron. */
    static LinearLayout navRow(Activity a, LinearLayout root, int icon, String title, String detail, View.OnClickListener l) {
        return iconRow(a, root, icon, title, detail, true, l);
    }
    /** As navRow, without the chevron: the row acts at once instead of opening something. */
    static LinearLayout actionRow(Activity a, LinearLayout root, int icon, String title, String detail, View.OnClickListener l) {
        return iconRow(a, root, icon, title, detail, false, l);
    }
    private static LinearLayout iconRow(Activity a, LinearLayout root, int icon, String title, String detail, boolean chevron, View.OnClickListener l) {
        LinearLayout row = row(a, root, title, detail, 0);
        int s = dp(a, 24);
        if (icon != 0) {
            ImageView start = new ImageView(a); start.setImageResource(icon); start.setImageTintList(secondary(a));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s); lp.setMarginEnd(dp(a, 16));
            row.addView(start, 0, lp);
        }
        if (chevron) {
            ImageView end = new ImageView(a); end.setImageResource(R.drawable.ic_chevron_right); end.setImageTintList(secondary(a));
            row.addView(end, new LinearLayout.LayoutParams(s, s));
        }
        row.setOnClickListener(l);
        return row;
    }
    /** A switch with its title and description; the whole row toggles it. indent: it depends on the
     *  setting above, and is greyed out while that one is off (setEnabled). */
    static final class Setting {
        final LinearLayout row; final Switch sw;
        Setting(LinearLayout row, Switch sw) { this.row = row; this.sw = sw; }
        void setEnabled(boolean on) { setRowEnabled(row, on); sw.setEnabled(on); }
    }
    static Setting setting(Activity a, LinearLayout root, String title, String detail, boolean on, boolean indent, Consumer<Boolean> change) {
        LinearLayout row = row(a, root, title, detail, indent ? dp(a, 20) : 0);
        Switch sw = new Switch(a); sw.setChecked(on); sw.setContentDescription(title);
        sw.setOnCheckedChangeListener((x, c) -> change.accept(c));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(dp(a, 12)); row.addView(sw, lp);
        row.setOnClickListener(v -> sw.toggle());
        return new Setting(row, sw);
    }
    /** A date shown as a row (calendar icon, the date, a chevron); tap: the date picker dialog. */
    static final class DateChoice {
        int year, month, day;                                               // month 0-11, as DatePicker
        LinearLayout row;
    }
    static DateChoice dateRow(Activity a, LinearLayout root, int year, int month, int day, long maxDate) {
        DateChoice c = new DateChoice(); c.year = year; c.month = month; c.day = day;
        c.row = navRow(a, root, R.drawable.ic_calendar_month, formatDate(a, c), null, v -> {
            DatePickerDialog d = new DatePickerDialog(a, (dp, y, m, dd) -> {
                c.year = y; c.month = m; c.day = dd; setTitle(c.row, formatDate(a, c));
            }, c.year, c.month, c.day);
            d.getDatePicker().setMaxDate(maxDate);
            d.show();
        });
        return c;
    }
    private static String formatDate(Activity a, DateChoice c) {
        Calendar cal = Calendar.getInstance(); cal.clear(); cal.set(c.year, c.month, c.day);
        return DateFormat.getLongDateFormat(a).format(cal.getTime());
    }
    /** Rows of which one is chosen, each with a radio button at the end; [0] holds the chosen index. */
    static int[] choiceRows(Activity a, LinearLayout root, String[] labels, int chosen) {
        int[] at = { chosen };
        RadioButton[] buttons = new RadioButton[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int me = i;
            LinearLayout row = row(a, root, labels[i], null, 0);
            RadioButton rb = new RadioButton(a); rb.setChecked(i == chosen); rb.setContentDescription(labels[i]);
            buttons[i] = rb;
            View.OnClickListener pick = v -> { at[0] = me; for (int j = 0; j < buttons.length; j++) buttons[j].setChecked(j == me); };
            rb.setOnClickListener(pick); row.setOnClickListener(pick);
            row.addView(rb);
        }
        return at;
    }
    /** A row that only shows something (not tappable): title and description. */
    static LinearLayout infoRow(Activity a, LinearLayout root, String title, String detail) {
        LinearLayout row = row(a, root, title, detail, 0);
        row.setBackground(null); row.setClickable(false);
        return row;
    }
    /** Change a row's description (null hides it). */
    static void setDetail(LinearLayout row, String detail) {
        TextView d = (TextView) row.getTag();
        d.setText(detail); d.setVisibility(detail == null ? View.GONE : View.VISIBLE);
    }
    /** Change a row's title. */
    static void setTitle(LinearLayout row, String title) {
        TextView d = (TextView) row.getTag();
        ((TextView) ((LinearLayout) d.getParent()).getChildAt(0)).setText(title);
    }
    /** Grey a tappable row out (or back). */
    static void setRowEnabled(View row, boolean on) { row.setEnabled(on); row.setAlpha(on ? 1f : 0.45f); }
    /** A clickable horizontal row with a title over a description (null: none), filling the middle;
     *  the description's TextView is the row's tag (setDetail). */
    static LinearLayout row(Activity a, LinearLayout root, String title, String detail, int indent) {
        LinearLayout row = new LinearLayout(a); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(a, 56)); row.setPadding(dp(a, 16) + indent, dp(a, 10), dp(a, 16), dp(a, 10));
        TypedArray t = a.obtainStyledAttributes(new int[]{ android.R.attr.selectableItemBackground });
        try { row.setBackground(t.getDrawable(0)); } finally { t.recycle(); }
        LinearLayout text = column(a);
        TextView tv = new TextView(a); tv.setText(title); tv.setTextSize(16); tv.setTextColor(primary(a)); text.addView(tv);
        TextView d = new TextView(a); d.setText(detail); d.setTextSize(13); d.setTextColor(secondary(a)); text.addView(d);
        if (detail == null) d.setVisibility(View.GONE);
        row.setTag(d);
        row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    static final int OK = 0x332E7D32, WARN = 0x33F9A825, BAD = 0x33C62828, NEUTRAL = 0x22808080;

    /** Something the user asked for didn't work: what to do now, in a dialog that stays until read. retry: null for none. */
    static void problem(Activity a, String title, String text, Runnable retry) {
        if (a.isFinishing() || a.isDestroyed()) return;
        AlertDialog.Builder d = new AlertDialog.Builder(a).setTitle(title).setMessage(text)
            .setNegativeButton(retry == null ? android.R.string.ok : android.R.string.cancel, null);
        if (retry != null) d.setPositiveButton(R.string.action_try_again, (x, w) -> retry.run());
        d.show();
    }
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
            try { int n = DiagnosticsExport.write(a, data.getData()); a.runOnUiThread(() -> toast(a, a.getString(R.string.export_done, n))); }
            catch (Exception e) { a.runOnUiThread(() -> { Log.w("Ui", "export: " + e); problem(a, a.getString(R.string.save_failed_title), a.getString(R.string.save_failed), null); }); }
        }).start();
    }
}
