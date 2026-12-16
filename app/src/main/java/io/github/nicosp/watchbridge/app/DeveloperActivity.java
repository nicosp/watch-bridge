package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;

import java.util.Locale;

/**
 * Developer options: the detailed connection status, raw frame recording and the compatibility
 * options for testing with a real watch, the host-manager switch, per-permission requests,
 * manual connect / set-up per paired watch, and diagnostics export.
 */
public class DeveloperActivity extends Activity {
    private static final int REQ_EXPORT = 1;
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

        LinearLayout testing = Ui.section(this, root, getString(R.string.dev_testing));
        Ui.setting(this, testing, getString(R.string.dev_record_frames), getString(R.string.dev_record_frames_note),
            Compat.frameCapture(this), false, on -> Compat.setFrameCapture(this, on));
        LinearLayout[] del = new LinearLayout[1];
        del[0] = Ui.actionRow(this, testing, 0, recordingsLabel(), null, v -> new AlertDialog.Builder(this).setMessage(R.string.dev_delete_recordings_confirm)
            .setPositiveButton(R.string.dev_delete_recordings_ok, (d, w) -> {
                int n = FrameRecorder.deleteAll(this);
                Ui.toast(this, getResources().getQuantityString(R.plurals.dev_recordings_deleted, n, n));
                Ui.setTitle(del[0], recordingsLabel());
            }).setNegativeButton(android.R.string.cancel, null).show());
        Ui.setting(this, testing, getString(R.string.dev_log_handled), getString(R.string.dev_log_handled_note),
            Compat.logHandled(this), false, on -> Compat.setLogHandled(this, on));

        LinearLayout assist = Ui.section(this, root, getString(R.string.assist_title));
        Ui.note(this, root, getString(R.string.assist_note));
        Ui.setting(this, assist, getString(R.string.assist_from_watch), getString(R.string.assist_from_watch_note),
            AssistantBridge.enabled(this), false, on -> AssistantBridge.setEnabled(this, on));
        Ui.actionRow(this, assist, 0, getString(R.string.assist_start), getString(R.string.assist_start_note), v -> {
            String err = AssistantBridge.start(this);
            Ui.toast(this, err != null ? err : getString(R.string.assist_started));
        });
        Ui.actionRow(this, assist, 0, getString(R.string.assist_stop), null, v -> AssistantBridge.stop(this, "stop button"));

        LinearLayout compat = Ui.section(this, root, getString(R.string.dev_compat));
        Ui.note(this, root, getString(R.string.dev_compat_note));
        for (String[] o : Compat.OPTIONS) {                                 // tap: the next value
            LinearLayout[] row = new LinearLayout[1];
            row[0] = Ui.actionRow(this, compat, 0, o[1], o[2 + Compat.get(this, o[0])], v -> {
                int nv = Compat.cycle(this, o[0], o.length - 2); Ui.setDetail(row[0], o[2 + nv]); });
        }
        Ui.setting(this, compat, Features.label(this, "/system/hostmanager"), getString(R.string.dev_handshake_note),
            Features.enabled(this, "/system/hostmanager"), false, on -> Features.set(this, "/system/hostmanager", on));
        if (SamsungWsm.SUPPORTED) {                                        // not in the Play build
            Ui.navRow(this, compat, 0, getString(SamsungWsm.statusLabel(this)), null, v -> startActivity(SamsungWsm.libraryScreen(this)));
            Ui.setting(this, compat, getString(R.string.dev_wsm_java), getString(R.string.dev_wsm_java_note),
                Compat.wsmJava(this), false, on -> Compat.setWsmJava(this, on));
        }

        LinearLayout perms = Ui.section(this, root, getString(R.string.dev_permissions));
        Ui.navRow(this, perms, 0, getString(R.string.dev_ask_permissions), null,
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
                LinearLayout c = Ui.section(this, root, null);
                Ui.infoRow(this, c, name, d.getAddress());
                Ui.actionRow(this, c, 0, getString(R.string.dev_connect), null, v -> {
                    startForegroundService(new Intent(this, WatchService.class).putExtra("watch_addr", d.getAddress()));
                    Ui.toast(this, getString(R.string.connecting_to, d.getAddress()));
                });
                Ui.navRow(this, c, 0, getString(R.string.dev_set_up_as_watch), null, v -> startActivity(new Intent(this, MainActivity.class).putExtra("debug_associate", d.getAddress())));
            }
        } catch (SecurityException e) { Ui.note(this, root, getString(R.string.dev_allow_nearby)); any = true; }
        if (!any) Ui.note(this, root, getString(R.string.dev_no_paired));
        if (WatchStore.newWatchAddress(this) != null)
            Ui.actionRow(this, Ui.section(this, root, null), 0, getString(R.string.dev_cancel_new_watch, WatchStore.newWatchAddress(this)), null, v -> {
                WatchStore.setNewWatch(this, null); Ui.toast(this, getString(R.string.dev_cancelled)); recreate();
            });

        LinearLayout diag = Ui.section(this, root, getString(R.string.dev_diagnostics));
        Ui.navRow(this, diag, 0, getString(R.string.diag_title), getString(R.string.diag_title_detail), v -> startActivity(new Intent(this, HealthCheckActivity.class)));
        Ui.setting(this, diag, getString(R.string.diag_extra), getString(R.string.diag_extra_detail), Features.extraChecks(this), false,
            on -> Features.set(this, Features.EXTRA_CHECKS, on));
        Ui.navRow(this, diag, 0, getString(R.string.dev_export), getString(R.string.dev_export_note), v -> Ui.startExport(this, REQ_EXPORT));

        setContentView(scroll);
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }
    @Override public boolean onNavigateUp() { finish(); return true; }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_EXPORT && res == RESULT_OK) Ui.onExportResult(this, data);
    }

    private String recordingsLabel() {
        long[] s = FrameRecorder.saved(this);
        return getString(R.string.dev_delete_recordings, s[0], Formatter.formatShortFileSize(this, s[1]));
    }

}
