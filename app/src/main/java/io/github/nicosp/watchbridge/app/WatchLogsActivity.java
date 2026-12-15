// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;

/**
 * "Watch logs": asks the watch for a zip of its own logs (WatchLogs) and shares it only when the user taps
 * Share. Unlike the report, nothing is masked: the watch's logs can hold personal data, which the screen says.
 */
public class WatchLogsActivity extends Activity {
    private TextView state;
    private Button get, share;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle(R.string.watchlogs_title);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);
        LinearLayout intro = Ui.card(this, root, Ui.NEUTRAL);
        Ui.text(this, intro, getString(R.string.watchlogs_intro));
        get = Ui.primaryButton(this, root, getString(R.string.watchlogs_get), v -> {
            if (!WatchLogs.request(this)) state.setText(R.string.watchlogs_not_connected);
        });
        state = Ui.note(this, root, "");
        share = Ui.primaryButton(this, root, getString(R.string.watchlogs_share), v -> share());
    }

    @Override protected void onResume() { super.onResume(); WatchLogs.ui = this::render; render(); }
    @Override protected void onPause() { super.onPause(); WatchLogs.ui = null; }

    private void render() {
        WatchLogs.State s = WatchLogs.state;
        boolean busy = s == WatchLogs.State.MAKING || s == WatchLogs.State.SENDING || s == WatchLogs.State.RECEIVING;
        Ui.setButtonEnabled(get, !busy);
        Ui.setButtonEnabled(share, s == WatchLogs.State.DONE && WatchLogs.file != null && WatchLogs.file.isFile());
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

    @Override public boolean onNavigateUp() { finish(); return true; }
}
