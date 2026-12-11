package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.BpProtocol.Reading;
import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Date;
import java.util.List;

/**
 * Blood pressure (beta, untested): the switch (behind the consent screen), calibration with a cuff,
 * Health Connect, and the readings received from the watch, newest first. The watch's
 * "open the phone app" button opens this screen.
 */
public final class BpActivity extends Activity {
    private static final int REQ_CONSENT = 1, REQ_HC = 2;
    private LinearLayout list;
    private Switch on, hc;
    private Button calibrate, withdraw;
    private TextView calStatus;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        LinearLayout beta = Ui.card(this, root, Ui.WARN);
        Ui.text(this, beta, getString(R.string.bp_beta));
        Ui.text(this, beta, getString(R.string.bp_disclaimer));
        on = Ui.switchRow(this, root, getString(R.string.bp_switch), BpConsent.active(this), want -> {
            if (want && !BpConsent.accepted(this)) { on.setChecked(false); startActivityForResult(new Intent(this, BpConsentActivity.class), REQ_CONSENT); return; }
            if (want && !BpConsent.oldEnough(this)) { on.setChecked(false); Ui.toast(this, getString(R.string.bp_too_young)); return; }
            BpConsent.setOn(this, want); render();
        });
        Ui.note(this, root, getString(R.string.bp_switch_note));

        Ui.header(this, root, getString(R.string.bp_calibration));
        calStatus = Ui.text(this, root, "");
        calibrate = Ui.button(this, root, getString(R.string.bp_calibrate), v -> startActivity(new Intent(this, BpCalibrationActivity.class)));

        Ui.header(this, root, getString(R.string.bp_readings));
        hc = Ui.switchRow(this, root, getString(R.string.bp_hc_switch), BpConsent.healthConnect(this) && BpHealthConnect.permitted(this), want -> {
            if (want && !BpHealthConnect.permitted(this)) { hc.setChecked(false); requestPermissions(new String[]{ BpHealthConnect.PERMISSION }, REQ_HC); return; }
            BpConsent.setHealthConnect(this, want);
        });
        Ui.note(this, root, getString(BpHealthConnect.available(this) ? R.string.bp_hc_note : R.string.bp_hc_unavailable));
        list = Ui.column(this); root.addView(list);

        Ui.header(this, root, getString(R.string.ecg_manage));
        Ui.button(this, root, getString(R.string.bp_delete_all), v -> new AlertDialog.Builder(this)
            .setMessage(R.string.bp_delete_all_confirm)
            .setPositiveButton(R.string.ecg_delete, (x, y) -> { BpStore.deleteAll(this); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        withdraw = Ui.button(this, root, getString(R.string.ecg_withdraw), v -> new AlertDialog.Builder(this)
            .setMessage(R.string.bp_withdraw_confirm)
            .setPositiveButton(R.string.ecg_withdraw, (x, y) -> { BpConsent.withdraw(this); on.setChecked(false); hc.setChecked(false); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        BpBridge.listUi = () -> runOnUiThread(this::render);
        on.setChecked(BpConsent.active(this));
        hc.setChecked(BpConsent.healthConnect(this) && BpHealthConnect.permitted(this));
        render();
    }
    @Override protected void onPause() { super.onPause(); BpBridge.listUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_CONSENT && res == RESULT_OK) { on.setChecked(BpConsent.active(this)); render(); }
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req != REQ_HC) return;
        boolean ok = BpHealthConnect.permitted(this);
        BpConsent.setHealthConnect(this, ok);
        hc.setChecked(ok);
        if (ok) {                                                           // what is already here goes too
            List<Reading> all = BpStore.all(this);
            if (!all.isEmpty()) BpHealthConnect.write(this, all, err -> runOnUiThread(() ->
                Ui.toast(this, err == null ? getString(R.string.bp_hc_written, all.size()) : getString(R.string.ecg_hc_failed, err))));
        }
    }

    private String date(long ms) { return DateFormat.getMediumDateFormat(this).format(new Date(ms)); }

    private void render() {
        boolean active = BpConsent.active(this);
        long cal = BpConsent.calibrationTime(this), until = BpConsent.validUntil(this);
        String s;
        if (BpConsent.needsRecalibration(this)) s = getString(R.string.bp_cal_needed_update);
        else if (cal <= 0) s = getString(R.string.bp_cal_none);
        else if (until <= System.currentTimeMillis()) s = getString(R.string.bp_cal_expired, date(cal));
        else s = getString(R.string.bp_cal_valid, date(cal), date(until));
        calStatus.setText(active ? s : getString(R.string.bp_cal_off));
        calibrate.setEnabled(active);
        hc.setEnabled(BpHealthConnect.available(this) && BpConsent.accepted(this));
        withdraw.setVisibility(BpConsent.accepted(this) ? View.VISIBLE : View.GONE);
        new Thread(() -> {
            List<Reading> all = BpStore.all(this);
            runOnUiThread(() -> {
                list.removeAllViews();
                if (all.isEmpty()) { Ui.note(this, list, getString(active ? R.string.bp_none_yet : R.string.bp_none)); return; }
                for (Reading r : all) {
                    String when = EcgProtocol.isoTime(r.startTime, r.timeOffset).substring(0, 16).replace('T', ' ');
                    Ui.text(this, list, r.pulse > 0 ? getString(R.string.bp_row, when, r.systolic, r.diastolic, r.pulse)
                        : getString(R.string.bp_row_no_pulse, when, r.systolic, r.diastolic));
                }
            });
        }, "bp-list").start();
    }
}
