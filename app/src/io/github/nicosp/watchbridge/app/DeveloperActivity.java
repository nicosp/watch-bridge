package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Developer options: the detailed connection status, raw frame recording and the compatibility
 * options for testing with a real watch, the host-manager switch, per-permission requests,
 * manual connect / set-up per paired watch, and diagnostics export.
 */
public class DeveloperActivity extends Activity {
    private static final int REQ_EXPORT = 1, REQ_PACKAGE = 2;
    private TextView status;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable tick = new Runnable() { @Override public void run() { status.setText(WatchService.statusText()); ui.postDelayed(this, 2000); } };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle("Developer options");
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);

        Ui.header(this, root, "Connection details");
        LinearLayout card = Ui.card(this, root, Ui.NEUTRAL);
        status = Ui.text(this, card, ""); status.setTextIsSelectable(true); status.setTypeface(android.graphics.Typeface.MONOSPACE); status.setTextSize(13);

        Ui.header(this, root, "Testing with a real watch");
        Ui.switchRow(this, root, "Record raw Bluetooth frames (includes message contents)", Compat.frameCapture(this), on -> Compat.setFrameCapture(this, on));
        Ui.note(this, root, "Recordings go into Export diagnostics; read them with capture/decode-frames.sh.");
        Ui.text(this, root, "Compatibility options");
        Ui.note(this, root, "Each starts as Samsung does it. Change one only when a maintainer asks you to.");
        for (String[] o : Compat.OPTIONS) {
            Button cb = Ui.button(this, root, o[1] + ": " + o[2 + Compat.get(this, o[0])], null);
            cb.setOnClickListener(v -> { int nv = Compat.cycle(this, o[0], o.length - 2); cb.setText(o[1] + ": " + o[2 + nv]); });
        }
        Ui.switchRow(this, root, Features.ALL.get("/system/hostmanager"), Features.enabled(this, "/system/hostmanager"),
            on -> Features.set(this, "/system/hostmanager", on));
        Ui.note(this, root, "Without the setup handshake most watches won't stay connected; switch it off only to test.");

        Ui.button(this, root, "Samsung's security library: " + (WsmLibrary.bundled(this) ? "bundled" : WsmLibrary.added(this) ? "added" : "missing"),
            v -> startActivity(new Intent(this, WsmLibraryActivity.class)));

        Ui.header(this, root, "Permissions");
        Ui.button(this, root, "Ask for each permission (if the setup dialog wasn't available)",
            v -> startActivity(new Intent(this, MainActivity.class).putExtra("request_permissions", true)));

        Ui.header(this, root, "Paired watches");
        Ui.note(this, root, "Connect starts a connection now. Set up makes it this phone's watch (automatic reconnects and permissions).");
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        boolean any = false;
        try {
            if (a != null) for (BluetoothDevice d : a.getBondedDevices()) {
                String name = d.getName();
                if (name == null || !name.toLowerCase(java.util.Locale.ROOT).matches(".*(galaxy|watch|gear).*")) continue;
                any = true;
                LinearLayout c = Ui.card(this, root, Ui.NEUTRAL);
                Ui.text(this, c, name + "  " + d.getAddress());
                Ui.button(this, c, "Connect", v -> {
                    startForegroundService(new Intent(this, WatchService.class).putExtra("watch_addr", d.getAddress()));
                    Ui.toast(this, "Connecting to " + d.getAddress() + "…");
                });
                Ui.button(this, c, "Set up as this phone's watch", v -> startActivity(new Intent(this, MainActivity.class).putExtra("debug_associate", d.getAddress())));
            }
        } catch (SecurityException e) { Ui.note(this, root, "Allow the nearby-devices permission to list paired watches."); any = true; }
        if (!any) Ui.note(this, root, "No paired Galaxy watch.");
        if (WatchStore.newWatchAddress(this) != null)
            Ui.button(this, root, "Cancel new-watch setup (" + WatchStore.newWatchAddress(this) + ")", v -> {
                WatchStore.setNewWatch(this, null); Ui.toast(this, "Cancelled"); recreate();
            });

        Ui.header(this, root, "Install a watch face or app file (experimental)");
        Ui.note(this, root, "Sends a .tpk or .wgt file you already have to the watch, as Galaxy Wearable installed Galaxy Store downloads. "
            + "The watch checks the file's signature: files with their original Galaxy Store signature should install; files signed for other "
            + "watches, or built yourself, are refused. Faces you install can be removed from the Watch faces screen; remove apps on the watch itself.");
        Ui.button(this, root, "Choose a .tpk or .wgt file…", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_PACKAGE);
        });
        installStatus = Ui.note(this, root, "");

        Ui.header(this, root, "Diagnostics");
        Ui.button(this, root, "Export full diagnostics (logs, raw watch messages)", v -> Ui.startExport(this, REQ_EXPORT));
        Ui.note(this, root, "Not redacted: share it only privately, if a maintainer asks. For a public issue use Send a report in the main menu.");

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

    private android.widget.TextView installStatus;
    /** Shows what the file is and how likely the watch is to accept it, then installs on confirmation. */
    private void confirmInstall(android.net.Uri uri) {
        installStatus.setText("Reading the file…");
        new Thread(() -> {
            io.github.nicosp.watchbridge.services.TizenPackage p = PackageInstall.inspect(this, uri);
            String name = displayName(uri);
            io.github.nicosp.watchbridge.services.HostManagerSession hm = WatchService.hostManagerSession();
            StringBuilder msg = new StringBuilder(p.summary());
            if (hm != null && Boolean.FALSE.equals(io.github.nicosp.watchbridge.services.TizenPackage.versionAtLeast(hm.tizenVersion, p.requiredVersion)))
                msg.append("\n\nThis watch runs Tizen ").append(hm.tizenVersion).append(": too old for this package.");
            if (hm == null || !hm.connected()) msg.append("\n\nThe watch isn't connected: connect it first.");
            runOnUiThread(() -> {
                installStatus.setText("");
                android.app.AlertDialog.Builder d = new android.app.AlertDialog.Builder(this).setTitle(name).setMessage(msg.toString())
                    .setNegativeButton("Cancel", null);
                if (p.installable() && hm != null && hm.connected())
                    d.setPositiveButton("Install on the watch", (x, y) -> {
                        installStatus.setText("Starting…");
                        new Thread(() -> PackageInstall.start(this, uri, name, p, (text, done) -> installStatus.setText(text))).start();
                    });
                d.show();
            });
        }).start();
    }
    private String displayName(android.net.Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{ android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        String s = uri.getLastPathSegment(); return s != null ? s : "package";
    }
}
