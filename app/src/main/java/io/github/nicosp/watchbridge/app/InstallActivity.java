// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.TizenPackage;

/**
 * Install a watch app or watch face file (.tpk / .wgt) the user already has (services/packages/
 * INSTALL.md): chosen here, or opened or shared from a file manager or browser.
 */
public class InstallActivity extends Activity {
    private static final int REQ_PACKAGE = 1;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.install_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        Ui.note(this, root, getString(R.string.dev_install_note));
        Ui.primaryButton(this, root, getString(R.string.dev_install_choose), v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_PACKAGE);
        });
        status = Ui.note(this, root, "");
        setContentView(scroll);
        if (b == null) { Uri u = incoming(getIntent()); if (u != null) confirmInstall(u); }
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); Uri u = incoming(i); if (u != null) confirmInstall(u); }
    @Override public boolean onNavigateUp() { finish(); return true; }

    /** A file opened (VIEW) or shared (SEND) with Watch Bridge. */
    private static Uri incoming(Intent i) {
        if (i == null) return null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) return i.getData();
        if (Intent.ACTION_SEND.equals(i.getAction())) return i.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        return null;
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PACKAGE && res == RESULT_OK && data != null && data.getData() != null) confirmInstall(data.getData());
    }

    /** Shows what the file is and how likely the watch is to accept it, then installs on confirmation. */
    private void confirmInstall(Uri uri) {
        status.setText(R.string.install_reading);
        new Thread(() -> {
            TizenPackage p = PackageInstall.inspect(this, uri);
            String name = displayName(uri);
            HostManagerSession hm = WatchService.hostManagerSession();
            StringBuilder msg = new StringBuilder(PackageInstall.describe(this, p));
            if (hm != null && Boolean.FALSE.equals(TizenPackage.versionAtLeast(hm.tizenVersion, p.requiredVersion)))
                msg.append("\n\n").append(getString(R.string.install_too_old, hm.tizenVersion));
            if (hm == null || !hm.connected()) msg.append("\n\n").append(getString(R.string.install_not_connected));
            runOnUiThread(() -> {
                if (isFinishing()) return;
                status.setText("");
                AlertDialog.Builder d = new AlertDialog.Builder(this).setTitle(name).setMessage(msg.toString())
                    .setNegativeButton(android.R.string.cancel, null);
                if (p.installable() && hm != null && hm.connected())
                    d.setPositiveButton(R.string.install_on_watch, (x, y) -> {
                        status.setText(R.string.install_starting);
                        new Thread(() -> PackageInstall.start(this, uri, name, p, (text, done) -> status.setText(text))).start();
                    });
                d.show();
            });
        }).start();
    }
    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        String s = uri.getLastPathSegment(); return s != null ? s : "package";
    }
}
