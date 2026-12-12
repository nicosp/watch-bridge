package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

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
    private Ui.Setting on, hc;
    private LinearLayout calibrate;
    private View withdraw;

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
        LinearLayout settings = Ui.section(this, root, null);
        on = Ui.setting(this, settings, getString(R.string.bp_switch), getString(R.string.bp_switch_note), BpConsent.active(this), false, want -> {
            if (want && !BpConsent.accepted(this)) { on.sw.setChecked(false); startActivityForResult(new Intent(this, BpConsentActivity.class), REQ_CONSENT); return; }
            if (want && !BpConsent.oldEnough(this)) { on.sw.setChecked(false); Ui.toast(this, getString(R.string.bp_too_young)); return; }
            BpConsent.setOn(this, want); render();
        });
        hc = Ui.setting(this, settings, getString(R.string.bp_hc_switch),
            getString(BpHealthConnect.available(this) ? R.string.bp_hc_note : R.string.bp_hc_unavailable),
            BpConsent.healthConnect(this) && BpHealthConnect.permitted(this), false, want -> {
                if (want && !BpHealthConnect.permitted(this)) { hc.sw.setChecked(false); requestPermissions(new String[]{ BpHealthConnect.PERMISSION }, REQ_HC); return; }
                BpConsent.setHealthConnect(this, want);
            });
        LinearLayout cal = Ui.section(this, root, getString(R.string.bp_calibration));
        calibrate = Ui.navRow(this, cal, 0, getString(R.string.bp_calibrate), "", v -> startActivity(new Intent(this, BpCalibrationActivity.class)));
        list = Ui.section(this, root, getString(R.string.bp_readings));
        LinearLayout data = Ui.section(this, root, getString(R.string.ecg_manage));
        Ui.actionRow(this, data, 0, getString(R.string.bp_delete_all), null, v -> new AlertDialog.Builder(this)
            .setMessage(R.string.bp_delete_all_confirm)
            .setPositiveButton(R.string.ecg_delete, (x, y) -> { BpStore.deleteAll(this); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        withdraw = Ui.actionRow(this, data, 0, getString(R.string.ecg_withdraw), null, v -> new AlertDialog.Builder(this)
            .setMessage(R.string.bp_withdraw_confirm)
            .setPositiveButton(R.string.ecg_withdraw, (x, y) -> { BpConsent.withdraw(this); on.sw.setChecked(false); hc.sw.setChecked(false); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        BpBridge.listUi = () -> runOnUiThread(this::render);
        on.sw.setChecked(BpConsent.active(this));
        hc.sw.setChecked(BpConsent.healthConnect(this) && BpHealthConnect.permitted(this));
        render();
    }
    @Override protected void onPause() { super.onPause(); BpBridge.listUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_CONSENT && res == RESULT_OK) { on.sw.setChecked(BpConsent.active(this)); render(); }
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req != REQ_HC) return;
        boolean ok = BpHealthConnect.permitted(this);
        BpConsent.setHealthConnect(this, ok);
        hc.sw.setChecked(ok);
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
        Ui.setDetail(calibrate, active ? s : getString(R.string.bp_cal_off));
        Ui.setRowEnabled(calibrate, active);
        hc.setEnabled(BpHealthConnect.available(this) && BpConsent.accepted(this));
        withdraw.setVisibility(BpConsent.accepted(this) ? View.VISIBLE : View.GONE);
        new Thread(() -> {
            List<Reading> all = BpStore.all(this);
            runOnUiThread(() -> {
                list.removeAllViews();
                if (all.isEmpty()) { Ui.infoRow(this, list, getString(active ? R.string.bp_none_yet : R.string.bp_none), null); return; }
                for (Reading r : all) {
                    String when = EcgProtocol.isoTime(r.startTime, r.timeOffset).substring(0, 16).replace('T', ' ');
                    Ui.infoRow(this, list, when, r.pulse > 0 ? getString(R.string.bp_row_detail, r.systolic, r.diastolic, r.pulse)
                        : getString(R.string.bp_row_detail_no_pulse, r.systolic, r.diastolic));
                }
            });
        }, "bp-list").start();
    }
}
