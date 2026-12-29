package io.github.nicosp.watchbridge.app;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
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
 * one, open an app on the watch, hide it, or uninstall one the watch marks as removable; add and
 * remove tiles. Each change sends the whole list, as Samsung's phone, then asks the watch for its
 * order to check it took.
 * Needs a connection; nothing is saved on the phone.
 */
public final class AppOrderActivity extends Screen {
    private LinearLayout sort, apps, tiles, hiddenBox;
    private TextView status, tilesNote;
    private boolean asked, sorting;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hideNoAnswer = () -> status.setText(R.string.apps_hide_no_answer);
    private final Runnable recheck = () -> { HostManagerSession hm = live(); if (hm != null) WatchService.sendHostManager(hm.recheckHidden()); };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = page(16);
        Ui.note(this, root, getString(R.string.apps_intro));
        status = statusNote(root);
        sort = Ui.column(this); root.addView(sort);
        apps = Ui.section(this, root, getString(R.string.apps_apps));
        hiddenBox = Ui.column(this); root.addView(hiddenBox);
        tiles = Ui.section(this, root, getString(R.string.apps_tiles));
        tilesNote = Ui.note(this, root, "");
    }

    @Override protected void onResume() {
        super.onResume();
        HostManagerSession hm = live();
        if (hm != null && hm.apps.icons().isEmpty()) hm.apps.restoreIcons(AppIconCache.load(this, hm.watchMac));   // the watch's icons come late
        if (hm != null && !hm.apps.namesKnown()) hm.apps.restoreNames(AppIconCache.loadList(this, hm.watchMac));   // until the watch's list comes
        if (hm != null && !asked && (!hm.apps.appsKnown() || !hm.apps.namesKnown() || (hm.supportsTiles() && !hm.apps.tilesKnown()))) refresh();
        else if (hm != null) {                                               // e.g. an app installed since
            List<HostManagerSession.Out> ask = new ArrayList<>(hm.missingIconRequests());
            ask.addAll(hm.sizeRequests(false));
            if (!ask.isEmpty()) WatchService.sendHostManager(ask);
        }
        render();
    }
    @Override protected void onPause() {
        super.onPause(); main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck);
    }
    @Override public void appsChanged() { render(); }
    @Override public void appOrderAnswered(boolean isTiles, boolean took) { status.setText(took ? R.string.apps_order_taken : R.string.apps_order_not_taken); }
    @Override public void appSortAnswered(boolean took) {
        if (sorting) status.setText(took ? R.string.apps_hide_taken : R.string.apps_hide_not_taken);
        sorting = false;
    }
    @Override public void appHideAnswered(String cls, boolean took) {
        main.removeCallbacks(hideNoAnswer); main.removeCallbacks(recheck);
        status.setText(took ? R.string.apps_hide_taken : R.string.apps_hide_not_taken);
    }
    @Override public void appRemoved(String pkg, boolean ok) { status.setText(getString(ok ? R.string.apps_uninstalled : R.string.apps_uninstall_failed, nameOf(pkg))); }
    @Override public void appLaunched(String r) {
        String name = opening; opening = null; if (name == null) return;
        boolean ok = r.isEmpty() || "success".equalsIgnoreCase(r) || "1".equals(r) || "true".equalsIgnoreCase(r);
        status.setText(ok ? getString(R.string.apps_opened, name) : getString(R.string.apps_open_failed, name));
    }
    @Override boolean hasRefresh() { return true; }

    @Override void refresh() {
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
        sort.removeAllViews(); apps.removeAllViews(); tiles.removeAllViews(); hiddenBox.removeAllViews(); tilesNote.setText("");
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        if (status.getText().toString().equals(getString(R.string.apps_asking)) && hm.apps.appsKnown()) status.setText("");
        if (!hm.apps.appsKnown()) Ui.infoRow(this, apps, getString(R.string.apps_no_list_yet), null);
        if (hm.sortByRecents != null)
            Ui.setting(this, sort, getString(R.string.apps_sort_recent), getString(R.string.apps_sort_recent_detail), hm.sortByRecents, false, this::sortByRecent);
        List<WatchApps.App> al = hm.apps.apps();
        boolean canHide = hm.apps.hiddenKnown();
        List<String> listed = new ArrayList<>();
        for (int i = 0; i < al.size(); i++) {
            WatchApps.App x = al.get(i); listed.add(x.className);
            boolean hid = hm.apps.hidden(x.className);
            WatchApps.Info info = hm.apps.info(x.packageName);
            List<String> extras = new ArrayList<>(); List<Runnable> acts = new ArrayList<>();
            if (info != null && !info.noDisplay) { extras.add(getString(R.string.apps_open)); acts.add(() -> open(x)); }
            if (canHide) { extras.add(getString(hid ? R.string.apps_show : R.string.apps_hide)); acts.add(() -> hide(x, !hid)); }
            if (hm.apps.removable(x.packageName)) { extras.add(getString(R.string.apps_uninstall)); acts.add(() -> confirmUninstall(x)); }
            List<String> detail = new ArrayList<>();
            if (info != null && info.version != null) detail.add(getString(R.string.apps_version, info.version));
            long size = hm.apps.size(x.packageName);
            if (size > 0) detail.add(Formatter.formatShortFileSize(this, size));
            if (hid) detail.add(getString(R.string.apps_hidden_mark));
            ItemRows.add(this, apps, icon(hm, x.packageName), x.name, detail.isEmpty() ? null : String.join(" · ", detail), i, al.size(), false, false, extras,
                how -> { int k = how - ItemRows.EXTRA; if (k >= 0 && k < acts.size()) acts.get(k).run(); else moveApp(x.key(), how, x.name); });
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
        boolean settling = hm.apps.tilesSettling();
        boolean editable = hm.apps.tilesEditable() && !settling;
        if (!hm.apps.tilesEditable()) tilesNote.setText(R.string.apps_tiles_locked);
        else if (settling) tilesNote.setText(R.string.apps_tiles_settling);
        List<WatchApps.Tile> tl = hm.apps.tiles();
        if (tl.isEmpty()) Ui.infoRow(this, tiles, getString(R.string.apps_tiles_empty), null);
        for (int i = 0; i < tl.size(); i++) {
            final int at = i; WatchApps.Tile x = tl.get(i);
            if (editable) ItemRows.add(this, tiles, tileIcon(hm, x.widgetId, x.packageName), x.name, x.app, i, tl.size(), false, false, List.of(getString(R.string.apps_tile_remove)),
                how -> { if (how == ItemRows.EXTRA) removeTile(at, x.name); else moveTile(at, how, x.name); });
            else Ui.infoRow(this, tiles, x.name, x.app);
        }
        if (editable && hm.apps.namesKnown()) Ui.button(this, tiles, getString(R.string.apps_tile_add), v -> chooseTile());
    }
    private static Bitmap tileIcon(HostManagerSession hm, String widgetId, String packageName) {
        byte[] png = hm.apps.tileIcon(widgetId, packageName);
        return png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
    }
    /** Offers the tiles the watch can take, then adds the chosen one at the end. */
    private void chooseTile() {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        if (hm.apps.tiles().size() >= WatchApps.MAX_TILES) { status.setText(getString(R.string.apps_tile_full, WatchApps.MAX_TILES)); return; }
        List<WatchApps.TileType> add = hm.apps.addableTiles();
        if (add.isEmpty()) { status.setText(R.string.apps_tile_none_to_add); return; }
        Map<String, Integer> perApp = new HashMap<>();
        for (WatchApps.TileType t : add) perApp.merge(t.app, 1, Integer::sum);
        String[] labels = new String[add.size()];
        for (int i = 0; i < labels.length; i++) {                         // the app's name only where one app has several tiles
            WatchApps.TileType t = add.get(i);
            labels[i] = perApp.get(t.app) > 1 && !t.name.equals(t.app) ? t.name + " (" + t.app + ")" : t.name;
        }
        new AlertDialog.Builder(this).setTitle(R.string.apps_tile_add_title).setNegativeButton(android.R.string.cancel, null)
            .setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                @Override public View getView(int i, View old, ViewGroup parent) {
                    TextView v = (TextView) super.getView(i, old, parent);
                    Bitmap b = tileIcon(hm, add.get(i).widgetId, add.get(i).packageName);
                    Drawable d = b == null ? new ColorDrawable(Color.TRANSPARENT) : new BitmapDrawable(getResources(), b);    // keeps the names in line
                    int size = Ui.dp(AppOrderActivity.this, 36);
                    d.setBounds(0, 0, size, size);
                    v.setCompoundDrawablesRelative(d, null, null, null);
                    v.setCompoundDrawablePadding(Ui.dp(AppOrderActivity.this, 16));
                    return v;
                }
            }, (d, which) -> {
                HostManagerSession h = live(); if (h == null) { status.setText(R.string.faces_connect_first); return; }
                List<String> keys = new ArrayList<>(); for (WatchApps.Tile x : h.apps.tiles()) keys.add(x.key());
                keys.add(add.get(which).key());
                sendTiles(h, keys, getString(R.string.apps_tile_adding, labels[which]));
            }).show();
    }
    private void removeTile(int i, String name) {
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> keys = new ArrayList<>(); for (WatchApps.Tile x : hm.apps.tiles()) keys.add(x.key());
        if (i < 0 || i >= keys.size()) return;
        keys.remove(i);
        sendTiles(hm, keys, getString(R.string.apps_tile_removing, name));
    }
    private void sendTiles(HostManagerSession hm, List<String> keys, String doing) {
        List<HostManagerSession.Out> outs = hm.setTiles(keys);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(doing);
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
    private void sortByRecent(boolean on) {
        HostManagerSession hm = live();
        List<HostManagerSession.Out> outs = hm == null ? List.of() : hm.setSortByRecents(on);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { render(); status.setText(R.string.faces_connect_first); return; }
        sorting = true; status.setText(R.string.apps_sort_checking);
    }
    private void moveApp(String key, int how, String name) {   // by key: the list can change while the menu is open
        HostManagerSession hm = live(); if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> keys = new ArrayList<>(); for (WatchApps.App x : hm.apps.apps()) keys.add(x.key());
        List<String> order = ItemRows.moved(keys, keys.indexOf(key), how); if (order == null) return;
        if (!WatchService.sendAppOrder(hm, order)) { status.setText(R.string.faces_connect_first); return; }   // also turns "last used apps first" off
        status.setText(getString(R.string.apps_moved_app, name));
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
