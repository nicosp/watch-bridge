package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.DeviceCare;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The watch's storage by kind and its running apps' memory (DeviceCare), as Samsung's "About watch ▸
 * Storage / RAM": clear the apps' caches (the watch's own clean-up, which deletes no files of yours),
 * and close running apps the user ticks (none ticked to start with: a closed app loses what it
 * hadn't saved). Needs a connection; nothing is kept on the phone.
 */
public final class WatchStorageActivity extends Activity {
    private LinearLayout storage, memory;
    private TextView status;
    private Button clean, close;
    private final Set<String> ticked = new LinkedHashSet<>();
    private boolean asked;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        storage = Ui.section(this, root, getString(R.string.storage_storage));
        Ui.note(this, root, getString(R.string.storage_clean_note));
        clean = Ui.button(this, root, getString(R.string.storage_clean), v -> confirmClean());
        memory = Ui.section(this, root, getString(R.string.storage_memory));
        Ui.note(this, root, getString(R.string.storage_close_note));
        close = Ui.button(this, root, getString(R.string.storage_close), v -> confirmClose());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        WatchService.careUi = id -> runOnUiThread(() -> answered(id));
        if (!asked) refresh();
        render();
    }
    @Override protected void onPause() { super.onPause(); WatchService.careUi = null; }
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
        if (hm == null || !WatchService.sendHostManager(hm.requestStorageAndMemory())) { status.setText(R.string.faces_connect_first); return; }
        asked = true; status.setText(R.string.storage_asking);
    }
    private void answered(String id) {
        switch (id) {
            case "mgr_storage_clean_now_res": status.setText(R.string.storage_cleaned); break;   // the watch sends its storage again by itself
            case "mgr_ram_clean_now_res": {
                status.setText(R.string.storage_closed);
                HostManagerSession hm = live(); if (hm != null) WatchService.sendHostManager(hm.requestStorageAndMemory());
                break;
            }
            default:
                if (getString(R.string.storage_asking).contentEquals(status.getText())) status.setText("");
        }
        render();
    }

    private String size(long bytes) { return Formatter.formatShortFileSize(this, bytes); }
    private void render() {
        storage.removeAllViews(); memory.removeAllViews();
        HostManagerSession hm = WatchService.hostManagerSession();
        DeviceCare.Storage st = hm == null ? null : hm.care.storage;
        if (st == null || st.total <= 0) Ui.infoRow(this, storage, getString(R.string.apps_no_list_yet), null);
        else {
            Ui.infoRow(this, storage, getString(R.string.storage_used, size(Math.max(st.used, 0)), size(st.total)),
                st.free >= 0 ? getString(R.string.storage_free, size(st.free)) : null);
            kind(R.string.storage_system, st.system); kind(R.string.storage_apps, st.apps); kind(R.string.storage_images, st.images);
            kind(R.string.storage_video, st.video); kind(R.string.storage_audio, st.audio); kind(R.string.storage_other, st.other);
            kind(R.string.storage_cache, st.cache);
        }
        Ui.setButtonEnabled(clean, live() != null && st != null);
        if (st != null && st.cache > 0) clean.setText(getString(R.string.storage_clean_size, size(st.cache)));
        else clean.setText(R.string.storage_clean);

        DeviceCare.Ram ram = hm == null ? null : hm.care.ram;
        List<String> running = new ArrayList<>();
        if (ram == null) Ui.infoRow(this, memory, getString(R.string.apps_no_list_yet), null);
        else {
            if (ram.total > 0) Ui.infoRow(this, memory, getString(R.string.storage_used, size(Math.max(ram.used, 0) * 1024), size(ram.total * 1024)), null);
            if (ram.apps.isEmpty()) Ui.infoRow(this, memory, getString(R.string.storage_no_apps), null);
            for (DeviceCare.RunningApp a : ram.apps) {
                running.add(a.className);
                CheckBox cb = new CheckBox(this);
                cb.setText(a.used > 0 ? getString(R.string.storage_app_memory, a.name, size(a.used * 1024)) : a.name);
                cb.setChecked(ticked.contains(a.className));
                cb.setOnCheckedChangeListener((v, on) -> { if (on) ticked.add(a.className); else ticked.remove(a.className); Ui.setButtonEnabled(close, live() != null && !ticked.isEmpty()); });
                int p = Ui.dp(this, 12); cb.setPadding(p, p / 2, p, p / 2);
                memory.addView(cb);
            }
        }
        ticked.retainAll(running);                                      // only apps still running
        Ui.setButtonEnabled(close, live() != null && !ticked.isEmpty());
    }
    private void kind(int label, long bytes) { if (bytes >= 0) Ui.infoRow(this, storage, getString(label), size(bytes)); }

    private void confirmClean() {
        new AlertDialog.Builder(this).setTitle(R.string.storage_clean_title).setMessage(R.string.storage_clean_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.storage_clean_confirm, (d, w) -> {
                HostManagerSession hm = live();
                if (hm == null || !WatchService.sendHostManager(hm.cleanStorage())) { status.setText(R.string.faces_connect_first); return; }
                status.setText(R.string.storage_cleaning);
            }).show();
    }
    private void confirmClose() {
        if (ticked.isEmpty()) return;
        new AlertDialog.Builder(this).setTitle(getResources().getQuantityString(R.plurals.storage_close_title, ticked.size(), ticked.size()))
            .setMessage(R.string.storage_close_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.storage_close_confirm, (d, w) -> {
                HostManagerSession hm = live();
                List<HostManagerSession.Out> outs = hm == null ? List.of() : hm.closeApps(new ArrayList<>(ticked));
                if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.storage_close_refused); return; }
                ticked.clear(); status.setText(R.string.storage_closing);
            }).show();
    }
}
