package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchBackup;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Back up the watch without Samsung's servers (WatchBackup): its settings, the order of faces, apps
 * and tiles, the face that shows, hidden apps, and the files of faces and apps Watch Bridge installed
 * (KeptPackages), in one zip the user saves where they like. Asks the watch for whatever the phone
 * doesn't know yet first. Restoring comes later.
 */
public final class BackupActivity extends Activity {
    private static final String TAG = "Backup";
    private static final int REQ_SAVE = 1;
    private static final long WAIT_MS = 90_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button start;
    private long asked;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.backup_intro));
        start = Ui.primaryButton(this, root, getString(R.string.backup_start), v -> begin());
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

    /** Asks the watch for what the phone doesn't know yet, then where to save. */
    private void begin() {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        Ui.setButtonEnabled(start, false);
        boolean sent = true;
        if (!hm.settings.known()) sent &= WatchService.sendHostManager(hm.requestSettings());
        if (!hm.faces.known()) sent &= WatchService.sendHostManager(hm.refreshFaces());
        if (!hm.apps.appsKnown() || (hm.supportsTiles() && hm.apps.tilesEditable() && !hm.apps.tilesKnown())) sent &= WatchService.sendHostManager(hm.refreshApps());
        if (!sent) { status.setText(R.string.faces_connect_first); Ui.setButtonEnabled(start, true); return; }
        status.setText(R.string.backup_asking);
        asked = System.currentTimeMillis();
        main.post(this::waitForWatch);
    }
    private void waitForWatch() {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); Ui.setButtonEnabled(start, true); return; }
        if (complete(hm)) { chooseFile(hm); return; }
        if (System.currentTimeMillis() - asked > WAIT_MS) { status.setText(R.string.backup_incomplete); Ui.setButtonEnabled(start, true); return; }
        main.postDelayed(this::waitForWatch, 1000);
    }
    private void chooseFile(HostManagerSession hm) {
        String model = hm.watchModel != null ? hm.watchModel.replaceAll("[^A-Za-z0-9-]", "") : "";
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, "watch-backup-" + (model.isEmpty() ? "" : model + "-") + day + ".zip");
        status.setText("");
        startActivityForResult(i, REQ_SAVE);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SAVE) return;
        Ui.setButtonEnabled(start, true);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !complete(hm)) { status.setText(R.string.faces_connect_first); return; }   // what the phone knew is gone
        Uri dest = data.getData();
        Ui.setButtonEnabled(start, false);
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
            runOnUiThread(() -> { status.setText(t); Ui.setButtonEnabled(start, true); });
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
}
