package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchApps;

import java.util.ArrayList;
import java.util.List;

/**
 * The order of the watch's apps and tiles (WatchApps): touch and hold (or the accessibility
 * actions) to move one. Each move sends the whole list, as Samsung's phone, then asks the watch
 * for its order to check it took. Needs a connection; nothing is saved on the phone.
 */
public final class AppOrderActivity extends Activity {
    private LinearLayout apps, tiles, hiddenBox;
    private TextView status, tilesNote;
    private boolean asked;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hideNoAnswer = () -> status.setText(R.string.apps_hide_no_answer);
    private final Runnable recheck = () -> { HostManagerSession hm = live(); if (hm != null) WatchService.sendHostManager(hm.recheckHidden()); };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.apps_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        apps = Ui.section(this, root, getString(R.string.apps_apps));
        hiddenBox = Ui.column(this); root.addView(hiddenBox);
        tiles = Ui.section(this, root, getString(R.string.apps_tiles));
        tilesNote = Ui.note(this, root, "");
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        WatchService.appsUi = () -> runOnUiThread(this::render);
        WatchService.appsOrderUi = (isTiles, took) -> runOnUiThread(() -> status.setText(took ? R.string.apps_order_taken : R.string.apps_order_not_taken));
        WatchService.hideUi = (cls, took) -> runOnUiThread(() -> { main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck); status.setText(took ? R.string.apps_hide_taken : R.string.apps_hide_not_taken); });
        HostManagerSession hm = live();
        if (hm != null && !asked && (!hm.apps.appsKnown() || !hm.apps.namesKnown() || (hm.supportsTiles() && !hm.apps.tilesKnown()))) refresh();
        render();
    }
    @Override protected void onPause() {
        super.onPause(); WatchService.appsUi = null; WatchService.appsOrderUi = null; WatchService.hideUi = null; main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck);
    }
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
        if (hm == null || !WatchService.sendHostManager(hm.refreshApps())) { status.setText(R.string.faces_connect_first); return; }
        asked = true; status.setText(R.string.apps_asking);
    }

    private void render() {
        renderLists();
        apps.setVisibility(apps.getChildCount() > 0 ? View.VISIBLE : View.GONE);   // no empty panels
        tiles.setVisibility(tiles.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }
    private void renderLists() {
        apps.removeAllViews(); tiles.removeAllViews(); hiddenBox.removeAllViews(); tilesNote.setText("");
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        if (status.getText().toString().equals(getString(R.string.apps_asking)) && hm.apps.appsKnown()) status.setText("");
        if (!hm.apps.appsKnown()) Ui.infoRow(this, apps, getString(R.string.apps_no_list_yet), null);
        List<WatchApps.App> al = hm.apps.apps();
        boolean canHide = hm.apps.hiddenKnown();
        List<String> listed = new ArrayList<>();
        for (int i = 0; i < al.size(); i++) {
            final int at = i; WatchApps.App x = al.get(i); listed.add(x.className);
            boolean hid = hm.apps.hidden(x.className);
            ItemRows.add(this, apps, x.name, hid ? getString(R.string.apps_hidden_mark) : null, i, al.size(), false, false,
                canHide ? getString(hid ? R.string.apps_show : R.string.apps_hide) : null,
                how -> { if (how == ItemRows.EXTRA) hide(x, !hid); else moveApp(at, how, x.name); });
        }
        List<WatchApps.App> hiddenOnly = new ArrayList<>();             // hidden apps the order leaves out
        for (WatchApps.App x : hm.apps.hiddenApps()) if (!listed.contains(x.className)) hiddenOnly.add(x);
        if (!hiddenOnly.isEmpty()) {
            LinearLayout hidden = Ui.section(this, hiddenBox, getString(R.string.apps_hidden_header));
            Ui.note(this, hiddenBox, getString(R.string.apps_hidden_note));
            for (WatchApps.App x : hiddenOnly)
                ItemRows.add(this, hidden, x.name, null, 0, 1, true, false, getString(R.string.apps_show), how -> hide(x, false));
        }
        if (!hm.supportsTiles()) { tilesNote.setText(R.string.apps_no_tiles); return; }
        if (!hm.apps.tilesKnown()) { tilesNote.setText(R.string.apps_no_list_yet); return; }
        if (hm.apps.tiles().isEmpty()) { tilesNote.setText(R.string.apps_no_tiles); return; }
        boolean editable = hm.apps.tilesEditable();
        if (!editable) tilesNote.setText(R.string.apps_tiles_locked);
        List<WatchApps.Tile> tl = hm.apps.tiles();
        for (int i = 0; i < tl.size(); i++) {
            final int at = i; WatchApps.Tile x = tl.get(i);
            if (editable) ItemRows.add(this, tiles, x.name, x.app, i, tl.size(), false, false, how -> moveTile(at, how, x.name));
            else Ui.infoRow(this, tiles, x.name, x.app);
        }
    }

    private void moveApp(int i, int how, String name) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> keys = new ArrayList<>(); for (WatchApps.App x : hm.apps.apps()) keys.add(x.key());
        List<String> order = ItemRows.moved(keys, i, how); if (order == null) return;
        List<HostManagerSession.Out> outs = hm.setAppOrder(order);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(getString(R.string.apps_moved, name));
    }
    private void hide(WatchApps.App x, boolean hide) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<HostManagerSession.Out> outs = hm.setAppHidden(x.className, hide);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(getString(hide ? R.string.apps_hiding : R.string.apps_showing, x.name));
        main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck);
        for (long ms : new long[] { 5_000, 15_000, 30_000 }) main.postDelayed(recheck, ms);   // the watch updates its order a little later
        main.postDelayed(hideNoAnswer, 40_000);
    }
    private void moveTile(int i, int how, String name) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> keys = new ArrayList<>(); for (WatchApps.Tile x : hm.apps.tiles()) keys.add(x.key());
        List<String> order = ItemRows.moved(keys, i, how); if (order == null) return;
        List<HostManagerSession.Out> outs = hm.setTileOrder(order);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(getString(R.string.apps_moved, name));
    }
}
