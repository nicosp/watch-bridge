package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.TizenPackage;

import java.util.Locale;

/**
 * Developer options: the detailed connection status, raw frame recording and the compatibility
 * options for testing with a real watch, the host-manager switch, per-permission requests,
 * manual connect / set-up per paired watch, and diagnostics export.
 */
public class DeveloperActivity extends Activity {
    private static final int REQ_EXPORT = 1, REQ_PACKAGE = 2;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { status.setText(WatchService.statusText()); ui.postDelayed(this, 2000); } };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.dev_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        Ui.header(this, root, getString(R.string.dev_connection_details));
        LinearLayout card = Ui.card(this, root, Ui.NEUTRAL);
        status = Ui.text(this, card, ""); status.setTextIsSelectable(true); status.setTypeface(Typeface.MONOSPACE); status.setTextSize(13);

        Ui.header(this, root, getString(R.string.dev_testing));
        Ui.switchRow(this, root, getString(R.string.dev_record_frames), Compat.frameCapture(this), on -> Compat.setFrameCapture(this, on));
        Ui.note(this, root, getString(R.string.dev_record_frames_note));
        Button del = Ui.button(this, root, recordingsLabel(), null);
        del.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage(R.string.dev_delete_recordings_confirm)
            .setPositiveButton(R.string.dev_delete_recordings_ok, (d, w) -> {
                int n = FrameRecorder.deleteAll(this);
                Ui.toast(this, getResources().getQuantityString(R.plurals.dev_recordings_deleted, n, n));
                del.setText(recordingsLabel());
            }).setNegativeButton(android.R.string.cancel, null).show());
        Ui.switchRow(this, root, getString(R.string.dev_log_handled), Compat.logHandled(this), on -> Compat.setLogHandled(this, on));
        Ui.note(this, root, getString(R.string.dev_log_handled_note));
        Ui.text(this, root, getString(R.string.dev_compat));
        Ui.note(this, root, getString(R.string.dev_compat_note));
        for (String[] o : Compat.OPTIONS) {
            Button cb = Ui.button(this, root, o[1] + ": " + o[2 + Compat.get(this, o[0])], null);
            cb.setOnClickListener(v -> { int nv = Compat.cycle(this, o[0], o.length - 2); cb.setText(o[1] + ": " + o[2 + nv]); });
        }
        Ui.switchRow(this, root, Features.label(this, "/system/hostmanager"), Features.enabled(this, "/system/hostmanager"),
            on -> Features.set(this, "/system/hostmanager", on));
        Ui.note(this, root, getString(R.string.dev_handshake_note));

        Ui.button(this, root, getString(WsmLibrary.bundled(this) ? R.string.dev_library_bundled : WsmLibrary.added(this) ? R.string.dev_library_added : R.string.dev_library_missing),
            v -> startActivity(new Intent(this, WsmLibraryActivity.class)));
        Ui.switchRow(this, root, getString(R.string.dev_wsm_java), Compat.wsmJava(this), on -> Compat.setWsmJava(this, on));
        Ui.note(this, root, getString(R.string.dev_wsm_java_note));

        Ui.header(this, root, getString(R.string.dev_permissions));
        Ui.button(this, root, getString(R.string.dev_ask_permissions),
            v -> startActivity(new Intent(this, MainActivity.class).putExtra("request_permissions", true)));

        Ui.header(this, root, getString(R.string.dev_paired_watches));
        Ui.note(this, root, getString(R.string.dev_paired_note));
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        boolean any = false;
        try {
            if (a != null) for (BluetoothDevice d : a.getBondedDevices()) {
                String name = d.getName();
                if (name == null || !name.toLowerCase(Locale.ROOT).matches(".*(galaxy|watch|gear).*")) continue;
                any = true;
                LinearLayout c = Ui.card(this, root, Ui.NEUTRAL);
                Ui.text(this, c, name + "  " + d.getAddress());
                Ui.button(this, c, getString(R.string.dev_connect), v -> {
                    startForegroundService(new Intent(this, WatchService.class).putExtra("watch_addr", d.getAddress()));
                    Ui.toast(this, getString(R.string.connecting_to, d.getAddress()));
                });
                Ui.button(this, c, getString(R.string.dev_set_up_as_watch), v -> startActivity(new Intent(this, MainActivity.class).putExtra("debug_associate", d.getAddress())));
            }
        } catch (SecurityException e) { Ui.note(this, root, getString(R.string.dev_allow_nearby)); any = true; }
        if (!any) Ui.note(this, root, getString(R.string.dev_no_paired));
        if (WatchStore.newWatchAddress(this) != null)
            Ui.button(this, root, getString(R.string.dev_cancel_new_watch, WatchStore.newWatchAddress(this)), v -> {
                WatchStore.setNewWatch(this, null); Ui.toast(this, getString(R.string.dev_cancelled)); recreate();
            });

        Ui.header(this, root, getString(R.string.dev_install_header));
        Ui.note(this, root, getString(R.string.dev_install_note));
        Ui.button(this, root, getString(R.string.dev_install_choose), v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_PACKAGE);
        });
        installStatus = Ui.note(this, root, "");

        Ui.header(this, root, getString(R.string.dev_diagnostics));
        Ui.button(this, root, getString(R.string.dev_export), v -> Ui.startExport(this, REQ_EXPORT));
        Ui.note(this, root, getString(R.string.dev_export_note));

        setContentView(scroll);
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }
    @Override public boolean onNavigateUp() { finish(); return true; }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_EXPORT && res == RESULT_OK) Ui.onExportResult(this, data);
        if (req == REQ_PACKAGE && res == RESULT_OK && data != null && data.getData() != null) confirmInstall(data.getData());
    }

    private TextView installStatus;
    /** Shows what the file is and how likely the watch is to accept it, then installs on confirmation. */
    private void confirmInstall(Uri uri) {
        installStatus.setText(R.string.install_reading);
        new Thread(() -> {
            TizenPackage p = PackageInstall.inspect(this, uri);
            String name = displayName(uri);
            HostManagerSession hm = WatchService.hostManagerSession();
            StringBuilder msg = new StringBuilder(PackageInstall.describe(this, p));
            if (hm != null && Boolean.FALSE.equals(TizenPackage.versionAtLeast(hm.tizenVersion, p.requiredVersion)))
                msg.append("\n\n").append(getString(R.string.install_too_old, hm.tizenVersion));
            if (hm == null || !hm.connected()) msg.append("\n\n").append(getString(R.string.install_not_connected));
            runOnUiThread(() -> {
                installStatus.setText("");
                AlertDialog.Builder d = new AlertDialog.Builder(this).setTitle(name).setMessage(msg.toString())
                    .setNegativeButton(android.R.string.cancel, null);
                if (p.installable() && hm != null && hm.connected())
                    d.setPositiveButton(R.string.install_on_watch, (x, y) -> {
                        installStatus.setText(R.string.install_starting);
                        new Thread(() -> PackageInstall.start(this, uri, name, p, (text, done) -> installStatus.setText(text))).start();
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
    private String recordingsLabel() {
        long[] s = FrameRecorder.saved(this);
        return getString(R.string.dev_delete_recordings, s[0], Formatter.formatShortFileSize(this, s[1]));
    }

}
