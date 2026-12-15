package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.TizenPackage;
import io.github.nicosp.watchbridge.services.WatchBackup;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Back up and restore the watch without Samsung's servers (WatchBackup): its settings, the order of
 * faces, apps and tiles, the face that shows, hidden apps, and the files of faces and apps Watch
 * Bridge installed (KeptPackages), in one zip the user saves where they like. Both first ask the
 * watch for whatever the phone doesn't know yet.
 * <p>
 * Restoring shows what it would change and, once confirmed: installs the faces and apps the watch
 * doesn't have (one at a time, as InstallActivity), hides and shows apps, then sets the orders, the
 * face and the settings that differ. Nothing is ever removed from the watch.
 */
public final class BackupActivity extends Activity {
    private static final String TAG = "Backup";
    private static final int REQ_SAVE = 1, REQ_OPEN = 2;
    private static final long WAIT_MS = 90_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button start, restore;
    private long asked;

    /** When this screen last came up: the watch's "open on phone" checks it opened (ContextLauncher.openOwn). */
    static volatile long resumedMs;
    @Override protected void onResume() { super.onResume(); resumedMs = System.currentTimeMillis(); }
    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.backup_beta));
        Ui.note(this, root, getString(R.string.backup_intro));
        start = Ui.primaryButton(this, root, getString(R.string.backup_start), v -> whenKnown(this::chooseFile));
        restore = Ui.button(this, root, getString(R.string.restore_start), v -> chooseBackup());
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        setContentView(scroll);
    }
    @Override protected void onDestroy() { super.onDestroy(); main.removeCallbacksAndMessages(null); }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private static HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }
    private static boolean complete(HostManagerSession hm) {
        return hm.settings.known() && hm.faces.known() && hm.apps.appsKnown() && (!hm.supportsTiles() || !hm.apps.tilesEditable() || hm.apps.tilesKnown());
    }

    private void busy(boolean on) { Ui.setButtonEnabled(start, !on); Ui.setButtonEnabled(restore, !on); }

    /** Asks the watch for what the phone doesn't know yet, then runs next (main thread) with the session. */
    private void whenKnown(java.util.function.Consumer<HostManagerSession> next) {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        busy(true);
        boolean sent = true;
        if (!hm.settings.known()) sent &= WatchService.sendHostManager(hm.requestSettings());
        if (!hm.faces.known()) sent &= WatchService.sendHostManager(hm.refreshFaces());
        if (!hm.apps.appsKnown() || (hm.supportsTiles() && hm.apps.tilesEditable() && !hm.apps.tilesKnown())) sent &= WatchService.sendHostManager(hm.refreshApps());
        if (!sent) { status.setText(R.string.faces_connect_first); busy(false); return; }
        status.setText(R.string.backup_asking);
        asked = System.currentTimeMillis();
        main.post(() -> waitForWatch(next));
    }
    private void waitForWatch(java.util.function.Consumer<HostManagerSession> next) {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); busy(false); return; }
        if (complete(hm)) { status.setText(""); next.accept(hm); return; }
        if (System.currentTimeMillis() - asked > WAIT_MS) { status.setText(R.string.backup_incomplete); busy(false); return; }
        main.postDelayed(() -> waitForWatch(next), 1000);
    }
    private void chooseFile(HostManagerSession hm) {
        String model = hm.watchModel != null ? hm.watchModel.replaceAll("[^A-Za-z0-9-]", "") : "";
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, "watch-backup-" + (model.isEmpty() ? "" : model + "-") + day + ".zip");
        startActivityForResult(i, REQ_SAVE);
    }
    private void chooseBackup() {
        if (live() == null) { status.setText(R.string.faces_connect_first); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
        startActivityForResult(i, REQ_OPEN);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        busy(false);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == REQ_OPEN) { readBackup(data.getData()); return; }
        if (req != REQ_SAVE) return;
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !complete(hm)) { status.setText(R.string.faces_connect_first); return; }   // what the phone knew is gone
        Uri dest = data.getData();
        busy(true);
        status.setText(R.string.backup_saving);
        new Thread(() -> {
            String text;
            try {
                WatchBackup b = write(hm, dest);
                text = getString(R.string.backup_done, b.settings.size(), b.faceOrder.size(), b.appOrder.size(), b.tileOrder.size(), b.packages.size());
            } catch (Exception e) {
                Log.w(TAG, "backup failed", e);
                text = getString(R.string.export_failed, e.getMessage());
            }
            String t = text;
            runOnUiThread(() -> { status.setText(t); busy(false); });
        }, "backup").start();
    }

    private WatchBackup write(HostManagerSession hm, Uri dest) throws Exception {
        WatchBackup b = WatchBackup.of(hm.settings, hm.faces, hm.apps, KeptPackages.list(this));
        b.model = hm.watchModel;
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT); iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        b.created = iso.format(new Date());
        b.appVersion = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        try (OutputStream os = getContentResolver().openOutputStream(dest); ZipOutputStream z = new ZipOutputStream(os)) {
            z.putNextEntry(new ZipEntry("backup.json"));
            z.write(b.toJson().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            byte[] buf = new byte[65536];
            for (WatchBackup.Pkg p : b.packages) {
                File f = KeptPackages.file(this, p);
                z.putNextEntry(new ZipEntry("packages/" + p.file));
                try (InputStream in = new FileInputStream(f)) { int n; while ((n = in.read(buf)) > 0) z.write(buf, 0, n); }
                z.closeEntry();
            }
        }
        Log.i(TAG, "backup saved: " + b.settings.size() + " settings, " + b.faceOrder.size() + " faces, " + b.appOrder.size() + " apps, "
            + b.tileOrder.size() + " tiles, " + b.packages.size() + " files");
        return b;
    }

    // ---- restore ----
    private static final long MAX_JSON = 1 << 20, MAX_PACKAGE = 200L << 20, INSTALL_WAIT_MIN = 15, LIST_WAIT_MS = 90_000, HIDE_WAIT_MS = 45_000;

    /** Reads backup.json and extracts the package files it names into cache/restore (off the main thread). */
    private void readBackup(Uri uri) {
        busy(true);
        status.setText(R.string.restore_reading);
        new Thread(() -> {
            File dir = new File(getCacheDir(), "restore");
            WatchBackup b = null; String problem = null;
            try { b = unzip(uri, dir); }
            catch (Exception e) { problem = e.getMessage(); Log.w(TAG, "can't read backup", e); }
            WatchBackup got = b; String why = problem;
            runOnUiThread(() -> {
                busy(false);
                if (got == null) { status.setText(getString(R.string.restore_cant_read, why)); return; }
                whenKnown(hm -> confirm(hm, got, dir));
            });
        }, "restore-read").start();
    }

    /** The backup in the zip, with only the packages whose file it holds (extracted to dir). */
    private WatchBackup unzip(Uri uri, File dir) throws Exception {
        File[] old = dir.listFiles(); if (old != null) for (File f : old) f.delete();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("can't create " + dir);
        String json = null;
        try (InputStream in = getContentResolver().openInputStream(uri); ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e; byte[] buf = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (name.equals("backup.json")) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream(); int n;
                    while ((n = z.read(buf)) > 0) { o.write(buf, 0, n); if (o.size() > MAX_JSON) throw new IllegalStateException("backup.json too large"); }
                    json = o.toString(StandardCharsets.UTF_8.name());
                } else if (name.startsWith("packages/") && WatchBackup.safeFileName(name.substring(9))) {
                    File f = new File(dir, name.substring(9)); long total = 0; int n;   // a plain name: stays in dir
                    try (OutputStream out = new FileOutputStream(f)) {
                        while ((n = z.read(buf)) > 0) { out.write(buf, 0, n); if ((total += n) > MAX_PACKAGE) throw new IllegalStateException(name + " too large"); }
                    }
                }
            }
        }
        if (json == null) throw new IllegalStateException(getString(R.string.restore_not_backup));
        WatchBackup b = WatchBackup.parse(json);
        b.packages.removeIf(p -> !new File(dir, p.file).isFile());
        return b;
    }

    /** Shows what the restore would change; restores on confirmation. */
    private void confirm(HostManagerSession hm, WatchBackup b, File dir) {
        busy(false);
        List<String> lines = new ArrayList<>();
        if (b.model != null && hm.watchModel != null && !b.model.equals(hm.watchModel)) lines.add(getString(R.string.restore_other_model, b.model, hm.watchModel));
        List<WatchBackup.Pkg> install = b.toInstall(hm.faces, hm.apps);
        if (!install.isEmpty()) {
            List<String> names = new ArrayList<>(); for (WatchBackup.Pkg p : install) names.add(p.label != null ? p.label : p.packageId);
            lines.add(getString(R.string.restore_will_install, String.join(", ", names)));
        }
        int settings = b.settingChanges(hm.settings).size();
        if (settings > 0) lines.add(getString(R.string.restore_will_settings, settings));
        int hides = b.hideChangesFor(hm.apps).size();
        if (hides > 0) lines.add(getString(R.string.restore_will_hide, hides));
        if (b.faceToShow(hm.faces) != null) lines.add(getString(R.string.restore_will_face));
        if (b.faceOrderFor(hm.faces) != null) lines.add(getString(R.string.restore_will_face_order));
        if (b.appOrderFor(hm.apps) != null) lines.add(getString(R.string.restore_will_app_order));
        if (b.tileOrderFor(hm.apps) != null && hm.supportsTiles()) lines.add(getString(R.string.restore_will_tile_order));
        if (!b.hiddenApps.isEmpty() && !hm.apps.hiddenKnown()) lines.add(getString(R.string.restore_hidden_unknown));
        boolean nothing = install.isEmpty() && settings == 0 && hides == 0 && b.faceToShow(hm.faces) == null && b.faceOrderFor(hm.faces) == null
            && b.appOrderFor(hm.apps) == null && (b.tileOrderFor(hm.apps) == null || !hm.supportsTiles());
        String from = b.created != null ? getString(R.string.restore_from, b.created.replace('T', ' ').replace("Z", " UTC")) + "\n\n" : "";
        AlertDialog.Builder d = new AlertDialog.Builder(this).setTitle(R.string.restore_title).setNegativeButton(android.R.string.cancel, null);
        if (nothing) d.setMessage(from + getString(R.string.restore_nothing));
        else d.setMessage(from + "• " + String.join("\n• ", lines) + "\n\n" + getString(R.string.restore_note))
            .setPositiveButton(R.string.restore_go, (x, y) -> {
                busy(true);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                new Thread(() -> {
                    String text;
                    try { text = restore(b, dir); }
                    catch (Exception e) { Log.w(TAG, "restore failed", e); text = getString(R.string.restore_failed, e.getMessage()); }
                    String t = text;
                    runOnUiThread(() -> { status.setText(t); busy(false); getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); });
                }, "restore").start();
            });
        d.show();
    }

    private void say(String text) { runOnUiThread(() -> status.setText(text)); }
    private HostManagerSession need() {
        HostManagerSession hm = live(); if (hm == null) throw new IllegalStateException(getString(R.string.restore_connection_gone)); return hm;
    }
    private void send(List<HostManagerSession.Out> outs) {
        if (!outs.isEmpty() && !WatchService.sendHostManager(outs)) throw new IllegalStateException(getString(R.string.restore_connection_gone));
    }

    /** The watch's app order shows the hide changes: hidden apps gone from it, shown ones back in it. */
    private static boolean settled(WatchBackup b, HostManagerSession hm, Map<String, Boolean> hide) {
        if (!b.hideChangesFor(hm.apps).isEmpty()) return false;
        for (Map.Entry<String, Boolean> e : hide.entrySet()) if (!e.getValue() && !hm.apps.inOrder(e.getKey())) return false;
        return true;
    }

    /** Runs the restore (its own thread); returns the summary. */
    private String restore(WatchBackup b, File dir) throws Exception {
        HostManagerSession hm = need();
        // 1. faces and apps the watch doesn't have, one at a time
        List<WatchBackup.Pkg> install = b.toInstall(hm.faces, hm.apps);
        int i = 0;
        for (WatchBackup.Pkg p : install) {
            String name = p.label != null ? p.label : p.packageId;
            say(getString(R.string.restore_installing, ++i, install.size(), name));
            Uri u = Uri.fromFile(new File(dir, p.file));
            TizenPackage tp = PackageInstall.inspect(this, u);
            if (!tp.installable()) { Log.w(TAG, "not installable: " + p.file + " " + tp.problems); continue; }
            CountDownLatch done = new CountDownLatch(1);
            int n = i;
            PackageInstall.start(this, u, p.file, tp, (text, end) -> {
                status.setText(getString(R.string.restore_installing_detail, n, install.size(), text));
                if (end) done.countDown();
            });
            if (!done.await(INSTALL_WAIT_MIN, TimeUnit.MINUTES)) Log.w(TAG, "no install result for " + p.file);
            need();
        }
        int notInstalled = 0;
        if (!install.isEmpty()) {                                        // the lists, with what was installed
            say(getString(R.string.restore_checking));
            send(hm.refreshFaces()); send(hm.refreshApps());
            long until = System.currentTimeMillis() + LIST_WAIT_MS;
            while (!b.toInstall(hm.faces, hm.apps).isEmpty() && System.currentTimeMillis() < until) Thread.sleep(1000);
            notInstalled = b.toInstall(hm.faces, hm.apps).size();
        }
        // 2. hidden apps (they leave the app order), confirmed by the order
        Map<String, Boolean> hide = b.hideChangesFor(hm.apps);
        boolean hideTook = true;
        if (!hide.isEmpty()) {
            say(getString(R.string.restore_hiding));
            send(hm.setAppsHidden(hide));
            long until = System.currentTimeMillis() + HIDE_WAIT_MS;
            while (!settled(b, hm, hide) && System.currentTimeMillis() < until) { Thread.sleep(5000); send(hm.refreshApps()); }
            hideTook = settled(b, hm, hide);
        }
        // 3. orders and the face that shows
        say(getString(R.string.restore_orders));
        int orders = 0;
        List<String> o = b.faceOrderFor(hm.faces);
        if (o != null) { send(hm.setFaceOrder(o)); orders++; }
        String face = b.faceToShow(hm.faces);
        if (face != null) { send(hm.setFace(face)); orders++; }
        o = b.appOrderFor(hm.apps);
        if (o != null) { send(hm.setAppOrder(o)); orders++; }
        o = hm.supportsTiles() ? b.tileOrderFor(hm.apps) : null;
        if (o != null) { send(hm.setTileOrder(o)); orders++; }
        // 4. settings
        int settings = 0;
        for (Map.Entry<String, String> e : b.settingChanges(hm.settings).entrySet())
            if (WatchService.changeWatchSetting(hm, e.getKey(), e.getValue())) settings++;
        if (settings > 0) {                                              // a volume or tone change plays a sample until told to stop
            try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
            send(hm.finishPreview(true)); send(hm.finishPreview(false));
        }
        Log.i(TAG, "restored: " + (install.size() - notInstalled) + "/" + install.size() + " installed, " + hide.size() + " hidden/shown (took " + hideTook
            + "), " + orders + " orders, " + settings + " settings");
        String text = getString(R.string.restore_done, install.size() - notInstalled, install.size(), settings, hide.size(), orders);
        if (!hideTook) text += "\n" + getString(R.string.restore_hide_unconfirmed);
        File[] left = dir.listFiles(); if (left != null) for (File f : left) f.delete();
        return text;
    }
}
