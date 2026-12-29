// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

import io.github.nicosp.watchbridge.R;

/**
 * "Watch logs": asks the watch for a zip of its own logs (WatchLogs) and shares or saves it only when the
 * user taps so. Unlike the report, nothing is masked: the watch's logs can hold personal data, which the screen says.
 */
public class WatchLogsActivity extends Screen {
    private TextView state;
    private static final int REQ_SAVE = 1;
    private Button get, share, save;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle(R.string.watchlogs_title);
        LinearLayout root = page(8);
        LinearLayout intro = Ui.card(this, root, Ui.NEUTRAL);
        Ui.text(this, intro, getString(R.string.watchlogs_intro));
        get = Ui.primaryButton(this, root, getString(R.string.watchlogs_get), v -> {
            if (!WatchLogs.request(this)) state.setText(R.string.watchlogs_not_connected);
        });
        state = Ui.note(this, root, "");
        share = Ui.primaryButton(this, root, getString(R.string.watchlogs_share), v -> share());
        save = Ui.primaryButton(this, root, getString(R.string.watchlogs_save), v -> save());
    }

    @Override protected void onResume() { super.onResume(); render(); }
    @Override public void watchLogsChanged() { render(); }

    private void render() {
        WatchLogs.State s = WatchLogs.state;
        boolean busy = s == WatchLogs.State.MAKING || s == WatchLogs.State.SENDING || s == WatchLogs.State.RECEIVING;
        Ui.setButtonEnabled(get, !busy);
        boolean have = s == WatchLogs.State.DONE && WatchLogs.file != null && WatchLogs.file.isFile();
        Ui.setButtonEnabled(share, have); Ui.setButtonEnabled(save, have);
        switch (s) {
            case MAKING: state.setText(R.string.watchlogs_making); break;
            case SENDING: state.setText(R.string.watchlogs_sending); break;
            case RECEIVING: state.setText(getString(R.string.watchlogs_receiving, Formatter.formatShortFileSize(this, WatchLogs.receivedBytes),
                Formatter.formatShortFileSize(this, WatchLogs.totalBytes))); break;
            case DONE: state.setText(getString(R.string.watchlogs_done, Formatter.formatShortFileSize(this, WatchLogs.receivedBytes))); break;
            case FAILED: state.setText(getString(R.string.watchlogs_failed, String.valueOf(WatchLogs.detail))); break;
            default: state.setText("");
        }
    }

    private void share() {
        if (WatchLogs.file == null) return;
        Uri u = ReportProvider.uriFor(WatchLogs.file);
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, u)
            .putExtra(Intent.EXTRA_SUBJECT, "Watch logs")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("watch logs", u));
        startActivity(Intent.createChooser(send, getString(R.string.watchlogs_share)));
    }

    /** Not every phone's share menu can save a file. */
    private void save() {
        if (WatchLogs.file == null) return;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, WatchLogs.file.getName()), REQ_SAVE);
    }
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        File from = WatchLogs.file; Uri to = data == null ? null : data.getData();
        if (req != REQ_SAVE || result != RESULT_OK || from == null || to == null) return;
        new Thread(() -> {
            boolean ok;
            try (InputStream in = new FileInputStream(from); OutputStream out = getContentResolver().openOutputStream(to, "wt")) { in.transferTo(out); ok = true; }
            catch (Exception e) { Log.w("WatchLogs", "saving the logs: " + e); ok = false; }
            int text = ok ? R.string.watchlogs_saved : R.string.watchlogs_save_failed;
            runOnUiThread(() -> { if (!isDestroyed()) state.setText(text); });
        }, "watchlogs-save").start();
    }
}
