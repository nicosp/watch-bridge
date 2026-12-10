package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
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
    private LinearLayout apps, tiles;
    private TextView status, tilesNote;
    private boolean asked;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.apps_intro));
        Ui.button(this, root, getString(R.string.faces_refresh), v -> refresh());
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Ui.header(this, root, getString(R.string.apps_apps));
        apps = Ui.column(this); root.addView(apps);
        Ui.header(this, root, getString(R.string.apps_tiles));
        tilesNote = Ui.note(this, root, "");
        tiles = Ui.column(this); root.addView(tiles);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        WatchService.appsUi = () -> runOnUiThread(this::render);
        WatchService.appsOrderUi = (isTiles, took) -> runOnUiThread(() -> status.setText(took ? R.string.apps_order_taken : R.string.apps_order_not_taken));
        HostManagerSession hm = live();
        if (hm != null && !asked && (!hm.apps.appsKnown() || !hm.apps.namesKnown() || (hm.supportsTiles() && !hm.apps.tilesKnown()))) refresh();
        render();
    }
    @Override protected void onPause() { super.onPause(); WatchService.appsUi = null; WatchService.appsOrderUi = null; }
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
        apps.removeAllViews(); tiles.removeAllViews(); tilesNote.setText("");
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        if (status.getText().toString().equals(getString(R.string.apps_asking)) && hm.apps.appsKnown()) status.setText("");
        if (!hm.apps.appsKnown()) Ui.note(this, apps, getString(R.string.apps_no_list_yet));
        List<WatchApps.App> al = hm.apps.apps();
        for (int i = 0; i < al.size(); i++) {
            final int at = i; WatchApps.App x = al.get(i);
            ItemRows.add(this, apps, x.name, null, i, al.size(), false, false, how -> moveApp(at, how, x.name));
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
            else Ui.text(this, tiles, x.app == null ? x.name : x.name + "\n" + x.app);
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
    private void moveTile(int i, int how, String name) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> keys = new ArrayList<>(); for (WatchApps.Tile x : hm.apps.tiles()) keys.add(x.key());
        List<String> order = ItemRows.moved(keys, i, how); if (order == null) return;
        List<HostManagerSession.Out> outs = hm.setTileOrder(order);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(getString(R.string.apps_moved, name));
    }
}
