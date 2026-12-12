package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.app.secure.WsmHost;

import java.io.InputStream;
import java.util.concurrent.Callable;

/** "Samsung's security library": what it is, whether it's there, and adding or removing it. */
public class WsmLibraryActivity extends Activity {
    private static final int REQ_PICK = 1;
    private LinearLayout root;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.lib_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        render();
    }

    private void render() {
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        boolean bundled = WsmLibrary.bundled(this), added = WsmLibrary.added(this), engineOnly = WsmLibrary.engineOnly(this);
        LinearLayout card = Ui.card(this, root, bundled || added ? Ui.OK : Ui.WARN);
        TextView t = Ui.text(this, card, getString(bundled ? R.string.lib_included : added ? R.string.lib_added : R.string.lib_not_added));
        t.setTextSize(19); t.setTypeface(null, Typeface.BOLD);
        Ui.text(this, card, getString(engineOnly ? R.string.lib_explain_engine : R.string.lib_explain));
        Ui.note(this, card, getString(R.string.lib_checked_only));

        if (!bundled) {
            Ui.navRow(this, Ui.section(this, root, null), 0, getString(R.string.lib_how_to_get), null, v -> openHelp());
            LinearLayout add = Ui.section(this, root, getString(added ? R.string.lib_replace : R.string.lib_add));
            if (WsmLibrary.installedSamsungApp(this) != null) {
                Ui.actionRow(this, add, 0, getString(R.string.lib_use_installed), null, v -> run(() -> WsmLibrary.addFromInstalled(this)));
            } else {
                Ui.navRow(this, add, 0, getString(R.string.lib_open_play), getString(R.string.lib_install_first), v -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + WsmLibrary.SAMSUNG_PACKAGE))); }
                    catch (Exception e) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + WsmLibrary.SAMSUNG_PACKAGE))); }
                });
            }
            Ui.navRow(this, add, 0, getString(engineOnly ? R.string.lib_choose_engine : R.string.lib_choose_apk),
                getString(engineOnly ? R.string.lib_choose_note_engine : R.string.lib_choose_note), v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK));
            if (added) Ui.actionRow(this, add, 0, getString(R.string.lib_remove), null, v -> {
                WsmLibrary.remove(this); Ui.toast(this, getString(R.string.lib_removed)); render();
            });
        }
        setContentView(scroll);
    }

    /** Adds in the background, then loads the library once to prove it works. */
    private void run(Callable<String> add) {
        Ui.toast(this, getString(R.string.lib_adding));
        new Thread(() -> {
            String err;
            try { err = add.call(); } catch (Exception e) { err = e.toString(); }
            if (err == null) {
                try { WsmHost.check(this, WsmLibrary.engineFile(this)); }   // in the isolated process
                catch (Throwable e) { err = getString(R.string.lib_doesnt_load, e.getMessage()); WsmLibrary.remove(this); }
            }
            String msg = err;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (msg == null) {
                    Ui.toast(this, getString(R.string.lib_added_toast));
                    if (WatchService.isRunning()) startForegroundService(new Intent(this, WatchService.class));   // reconnect now
                    render();
                } else new AlertDialog.Builder(this).setTitle(R.string.lib_not_added_title).setMessage(msg).setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.lib_how_to_get, (d, w) -> openHelp()).show();
            });
        }, "wsm-add").start();
    }

    private void openHelp() {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(WsmLibrary.HELP_URL))); }
        catch (Exception e) { Ui.toast(this, WsmLibrary.HELP_URL); }
    }

    @Override protected void onResume() { super.onResume(); if (root != null) render(); }   // back from Google Play
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        run(() -> { try (InputStream in = getContentResolver().openInputStream(u)) { return WsmLibrary.addFromStream(this, in); } });
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
}
