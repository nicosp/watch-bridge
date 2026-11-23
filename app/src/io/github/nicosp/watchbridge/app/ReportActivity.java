package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * "Send a report": builds the shareable report (Report: personal data removed), shows exactly what
 * will be sent, and hands it to the share sheet (e-mail, Drive, a chat app, …) only when the user
 * taps Share. The full, unredacted export stays in Developer options.
 */
public class ReportActivity extends Activity {
    private Report.Result report;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        setTitle("Send a report");
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this);
        int pad = Ui.dp(this, 16); root.setPadding(pad, pad / 2, pad, pad);
        scroll.addView(root);
        setContentView(scroll);

        LinearLayout intro = Ui.card(this, root, Ui.NEUTRAL);
        Ui.text(this, intro, "This report helps fix problems with your watch. Personal data is removed: "
            + "no message or notification text, contact names, phone numbers, e-mail or Bluetooth addresses, "
            + "and no health records. Check the preview below before you share it.");
        TextView state = Ui.note(this, root, "Preparing the report…");
        Button share = Ui.button(this, root, "Share…", v -> share());
        share.setEnabled(false);
        TextView preview = Ui.text(this, root, "");
        preview.setTypeface(android.graphics.Typeface.MONOSPACE); preview.setTextSize(11); preview.setTextIsSelectable(true);

        new Thread(() -> {
            try {
                Report.Result r = Report.build(this);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    report = r;
                    state.setText((r.recordings > 0 ? r.recordings + " connection recording(s) included, decoded without contents. "
                        : r.recordingOn ? "No connection recorded yet: reconnect the watch and try again. "
                        : "No connection recording: to include one, switch on recording in Developer options, reproduce the problem, then come back. ")
                        + (r.zip.length() / 1024 + 1) + " KB.");
                    preview.setText(r.preview);
                    share.setEnabled(true);
                });
            } catch (Exception e) {
                runOnUiThread(() -> state.setText("Could not prepare the report: " + e));
            }
        }, "report").start();
    }

    private void share() {
        if (report == null) return;
        Uri u = ReportProvider.uriFor(report.zip);
        Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, u)
            .putExtra(Intent.EXTRA_SUBJECT, "Watch Bridge report")
            .putExtra(Intent.EXTRA_TEXT, "Watch Bridge report (personal data removed). What happened:\n\n")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("report", u));          // so the grant reaches the chosen app
        startActivity(Intent.createChooser(send, "Share the report"));
    }

    @Override public boolean onNavigateUp() { finish(); return true; }
}
