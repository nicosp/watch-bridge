package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The watch's apps and tiles (WatchApps): touch and hold (or the accessibility actions) to move
 * one, open an app on the watch, hide it, or uninstall one the watch marks as removable. Each move
 * sends the whole list, as Samsung's phone, then asks the watch for its order to check it took.
 * Needs a connection; nothing is saved on the phone.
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
        WatchService.appRemovedUi = (pkg, ok) -> runOnUiThread(() -> status.setText(getString(ok ? R.string.apps_uninstalled : R.string.apps_uninstall_failed, nameOf(pkg))));
        WatchService.appLaunchedUi = r -> runOnUiThread(() -> {
            String name = opening; opening = null; if (name == null) return;
            boolean ok = r.isEmpty() || "success".equalsIgnoreCase(r) || "1".equals(r) || "true".equalsIgnoreCase(r);
            status.setText(ok ? getString(R.string.apps_opened, name) : getString(R.string.apps_open_failed, name));
        });
        HostManagerSession hm = live();
        if (hm != null && hm.apps.icons().isEmpty()) hm.apps.restoreIcons(AppIconCache.load(this, hm.watchMac));   // the watch's icons come late
        if (hm != null && !asked && (!hm.apps.appsKnown() || !hm.apps.namesKnown() || (hm.supportsTiles() && !hm.apps.tilesKnown()))) refresh();
        render();
    }
    @Override protected void onPause() {
        super.onPause(); WatchService.appsUi = null; WatchService.appsOrderUi = null; WatchService.hideUi = null; WatchService.appRemovedUi = null; WatchService.appLaunchedUi = null; main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck);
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
            WatchApps.Info info = hm.apps.info(x.packageName);
            List<String> extras = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
            if (info != null && !info.noDisplay) { extras.add(getString(R.string.apps_open)); acts.add(() -> open(x)); }
            if (canHide) { extras.add(getString(hid ? R.string.apps_show : R.string.apps_hide)); acts.add(() -> hide(x, !hid)); }
            if (hm.apps.removable(x.packageName)) { extras.add(getString(R.string.apps_uninstall)); acts.add(() -> confirmUninstall(x)); }
            List<String> detail = new ArrayList<>();
            if (info != null && info.version != null) detail.add(getString(R.string.apps_version, info.version));
            if (hid) detail.add(getString(R.string.apps_hidden_mark));
            ItemRows.add(this, apps, icon(hm, x.packageName), x.name, detail.isEmpty() ? null : String.join(" · ", detail), i, al.size(), false, false, extras,
                how -> { int k = how - ItemRows.EXTRA; if (k >= 0 && k < acts.size()) acts.get(k).run(); else moveApp(at, how, x.name); });
        }
        List<WatchApps.App> hiddenOnly = new ArrayList<>();             // hidden apps the order leaves out
        for (WatchApps.App x : hm.apps.hiddenApps()) if (!listed.contains(x.className)) hiddenOnly.add(x);
        if (!hiddenOnly.isEmpty()) {
            LinearLayout hidden = Ui.section(this, hiddenBox, getString(R.string.apps_hidden_header));
            Ui.note(this, hiddenBox, getString(R.string.apps_hidden_note));
            for (WatchApps.App x : hiddenOnly)
                ItemRows.add(this, hidden, icon(hm, x.packageName), x.name, null, 0, 1, true, false, List.of(getString(R.string.apps_show)), how -> hide(x, false));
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

    private static Bitmap icon(HostManagerSession hm, String pkg) {
        byte[] png = hm.apps.icon(pkg);
        return png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
    }
    private String nameOf(String pkg) {
        HostManagerSession hm = WatchService.hostManagerSession();
        WatchApps.Info i = hm == null ? null : hm.apps.info(pkg);
        return i != null ? i.name : pending.getOrDefault(pkg, pkg);
    }
    private String opening;
    private final Map<String, String> pending = new HashMap<>();   // package -> name, for the answer after the app is gone
    private void open(WatchApps.App x) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<HostManagerSession.Out> outs = hm.openApp(x.packageName);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        opening = x.name; status.setText(getString(R.string.apps_opening, x.name));
    }
    private void confirmUninstall(WatchApps.App x) {
        new AlertDialog.Builder(this).setTitle(getString(R.string.apps_uninstall_title, x.name)).setMessage(R.string.apps_uninstall_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.apps_uninstall_confirm, (d, w) -> {
                HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
                List<HostManagerSession.Out> outs = hm.removeApp(x.packageName);
                if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
                pending.put(x.packageName, x.name);
                status.setText(getString(R.string.apps_uninstalling, x.name));
            }).show();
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
