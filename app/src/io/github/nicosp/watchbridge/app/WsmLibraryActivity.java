package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** "Samsung's security library": what it is, whether it's there, and adding or removing it. */
public class WsmLibraryActivity extends Activity {
    private static final int REQ_PICK = 1;
    private LinearLayout root;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle("Samsung's security library");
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
        TextView t = Ui.text(this, card, bundled ? "Included in this build" : added ? "Added" : "Not added yet");
        t.setTextSize(19); t.setTypeface(null, android.graphics.Typeface.BOLD);
        Ui.text(this, card, "Galaxy watches check the phone with Samsung's security protocol before they connect. "
            + "Watch Bridge uses Samsung's own library for this step and nothing else. It can't be included in Watch Bridge, "
            + "so you add it once" + (engineOnly ? ": one file, libwsm2.so, " : " ") + "from Samsung Accessory Service, a free Samsung app.");
        Ui.note(this, card, "Only the build Watch Bridge has checked is accepted: it has no network, file or Android access (see SAMSUNG-BLOB.md).");

        if (!bundled) {
            Ui.button(this, root, "How to get it", v -> openHelp());
            Ui.header(this, root, added ? "Replace it" : "Add it");
            if (WsmLibrary.installedSamsungApp(this) != null) {
                Ui.button(this, root, "Use Samsung Accessory Service on this phone", v -> run(() -> WsmLibrary.addFromInstalled(this)));
            } else {
                Ui.note(this, root, "Install Samsung Accessory Service from Google Play (it works on any phone), then come back. "
                    + "You can uninstall it again once the library is added.");
                Ui.button(this, root, "Open Samsung Accessory Service in Google Play", v -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + WsmLibrary.SAMSUNG_PACKAGE))); }
                    catch (Exception e) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + WsmLibrary.SAMSUNG_PACKAGE))); }
                });
            }
            Ui.button(this, root, engineOnly ? "Choose libwsm2.so or an APK file…" : "Choose an APK file…", v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK));
            Ui.note(this, root, (engineOnly ? "libwsm2.so (from lib/arm64-v8a in Samsung Accessory Service), or an APK of Samsung Accessory Service"
                : "An APK of Samsung Accessory Service") + ", or an APK bundle (.apks, .xapk, .apkm).");
            if (added) Ui.button(this, root, "Remove it", v -> {
                WsmLibrary.remove(this); Ui.toast(this, "Removed. A connected watch keeps working until it disconnects."); render();
            });
        }
        setContentView(scroll);
    }

    /** Adds in the background, then loads the library once to prove it works. */
    private void run(java.util.concurrent.Callable<String> add) {
        Ui.toast(this, "Adding…");
        new Thread(() -> {
            String err;
            try { err = add.call(); } catch (Exception e) { err = e.toString(); }
            if (err == null) {
                try { io.github.nicosp.watchbridge.app.secure.WsmHost.check(this, WsmLibrary.engineFile(this)); }   // in the isolated process
                catch (Throwable e) { err = "The library was added but doesn't load on this phone: " + e.getMessage(); WsmLibrary.remove(this); }
            }
            String msg = err;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (msg == null) {
                    Ui.toast(this, "Samsung's security library added");
                    if (WatchService.isRunning()) startForegroundService(new Intent(this, WatchService.class));   // reconnect now
                    render();
                } else new android.app.AlertDialog.Builder(this).setTitle("Not added").setMessage(msg).setPositiveButton("OK", null)
                    .setNeutralButton("How to get it", (d, w) -> openHelp()).show();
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
        run(() -> { try (java.io.InputStream in = getContentResolver().openInputStream(u)) { return WsmLibrary.addFromStream(this, in); } });
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
}
