package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;

/** One recording: the watch's result, the waveform on ECG paper, export (PDF, CSV), Health Connect, delete. */
public final class EcgRecordingActivity extends Activity {
    static final String EXTRA_ID = "id";
    private static final int REQ_PDF = 1, REQ_CSV = 2;
    private Recording rec;
    private String id;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        id = getIntent().getStringExtra(EXTRA_ID);
        rec = id == null ? null : EcgStore.load(this, id);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        setContentView(scroll);
        if (rec == null) { Ui.text(this, root, getString(R.string.ecg_missing)); return; }

        Ui.header(this, root, EcgProtocol.isoTime(rec.startTime, rec.timeOffset).substring(0, 16).replace('T', ' '));
        LinearLayout card = Ui.card(this, root, Ui.NEUTRAL);
        Ui.text(this, card, getString(R.string.ecg_result, EcgProtocol.classificationName(rec.classification)));
        Ui.text(this, card, getString(R.string.ecg_avg_hr, rec.avgHeartRate));
        Ui.note(this, card, getString(R.string.ecg_details, EcgProtocol.fmt(rec.sampleRate),
            EcgProtocol.fmt(Math.round(EcgProtocol.durationSeconds(rec) * 10) / 10.0), rec.appVersion));
        if (!rec.symptoms.isEmpty()) Ui.note(this, card, getString(R.string.ecg_symptoms, rec.symptoms));
        Ui.note(this, root, getString(R.string.ecg_result_note));

        if (rec.samples.length == 0) Ui.note(this, root, getString(R.string.ecg_no_waveform));
        else {
            EcgWaveView wave = new EcgWaveView(this); wave.show(rec);
            root.addView(wave, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            Ui.note(this, root, getString(R.string.ecg_scale));
        }

        LinearLayout actions = Ui.section(this, root, null);
        Ui.actionRow(this, actions, 0, getString(R.string.ecg_export_pdf), null, v -> create("application/pdf", EcgExport.fileName(rec, "pdf"), REQ_PDF));
        Ui.actionRow(this, actions, 0, getString(R.string.ecg_export_csv), null, v -> create("text/csv", EcgExport.fileName(rec, "csv"), REQ_CSV));
        if (EcgHealthConnect.permitted(this))
            Ui.actionRow(this, actions, 0, getString(R.string.ecg_hc_save), null, v -> EcgHealthConnect.write(this, Collections.singletonList(rec),
                err -> runOnUiThread(() -> Ui.toast(this, err == null ? getString(R.string.ecg_hc_written, 1) : getString(R.string.ecg_hc_failed, err)))));
        Ui.actionRow(this, actions, 0, getString(R.string.ecg_delete), null, v -> new AlertDialog.Builder(this)
            .setMessage(R.string.ecg_delete_confirm)
            .setPositiveButton(R.string.ecg_delete, (x, y) -> { EcgStore.delete(this, id); finish(); })
            .setNegativeButton(android.R.string.cancel, null).show());
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private void create(String type, String name, int req) {
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
            .putExtra(Intent.EXTRA_TITLE, name), req);
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null || data.getData() == null || rec == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try (OutputStream o = getContentResolver().openOutputStream(uri, "wt")) {
                if (o == null) throw new IOException("cannot open");
                if (req == REQ_PDF) EcgExport.pdf(this, rec, o); else EcgExport.csv(rec, o);
                runOnUiThread(() -> Ui.toast(this, getString(R.string.ecg_exported)));
            } catch (Exception e) { Log.w("EcgRecording", "export: " + e); runOnUiThread(() -> Ui.problem(this, getString(R.string.save_failed_title), getString(R.string.save_failed), null)); }
        }, "ecg-export").start();
    }
}
