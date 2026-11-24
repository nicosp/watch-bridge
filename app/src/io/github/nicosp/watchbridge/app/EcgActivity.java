package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.util.List;

/**
 * ECG: the on/off switch (behind the consent screen), Health Connect (Android 16+), and the
 * recordings received from the watch, newest first.
 */
public final class EcgActivity extends Activity {
    private static final int REQ_CONSENT = 1, REQ_HC = 2;
    private LinearLayout root, list;
    private Switch on, hc;
    private android.widget.Button withdraw, hcRetry;
    private android.widget.TextView hcStatus;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        LinearLayout card = Ui.card(this, root, Ui.WARN);
        Ui.text(this, card, getString(R.string.ecg_disclaimer));
        on = Ui.switchRow(this, root, getString(R.string.ecg_switch), EcgConsent.active(this), want -> {
            if (want && !EcgConsent.accepted(this)) { on.setChecked(false); startActivityForResult(new Intent(this, EcgConsentActivity.class), REQ_CONSENT); return; }
            if (want && !EcgConsent.oldEnough(this)) { on.setChecked(false); Ui.toast(this, getString(R.string.ecg_too_young)); return; }
            EcgConsent.setOn(this, want); render();
        });
        Ui.note(this, root, getString(R.string.ecg_switch_note));
        hc = Ui.switchRow(this, root, getString(R.string.ecg_hc_switch), EcgConsent.healthConnect(this) && EcgHealthConnect.permitted(this), want -> {
            if (want && !EcgHealthConnect.permitted(this)) { hc.setChecked(false); requestPermissions(new String[]{ EcgHealthConnect.PERMISSION }, REQ_HC); return; }
            EcgConsent.setHealthConnect(this, want);
        });
        Ui.note(this, root, getString(EcgHealthConnect.available(this) ? R.string.ecg_hc_note : R.string.ecg_hc_unavailable));
        hcStatus = Ui.note(this, root, "");
        hcStatus.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hcRetry = Ui.button(this, root, getString(R.string.ecg_hc_retry), v -> {
            v.setEnabled(false); EcgHealthConnect.retryPending(this, false, () -> runOnUiThread(this::render));
        });

        Ui.header(this, root, getString(R.string.ecg_recordings));
        list = Ui.column(this); root.addView(list);

        Ui.header(this, root, getString(R.string.ecg_manage));
        Ui.button(this, root, getString(R.string.ecg_delete_all), v -> new AlertDialog.Builder(this)
            .setMessage(R.string.ecg_delete_all_confirm)
            .setPositiveButton(R.string.ecg_delete, (x, y) -> { EcgStore.deleteAll(this); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        withdraw = Ui.button(this, root, getString(R.string.ecg_withdraw), v -> new AlertDialog.Builder(this)
            .setMessage(R.string.ecg_withdraw_confirm)
            .setPositiveButton(R.string.ecg_withdraw, (x, y) -> { EcgConsent.withdraw(this); on.setChecked(false); hc.setChecked(false); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        EcgBridge.listUi = () -> runOnUiThread(this::render);
        on.setChecked(EcgConsent.active(this));
        hc.setChecked(EcgConsent.healthConnect(this) && EcgHealthConnect.permitted(this));
        EcgHealthConnect.retryPending(this, false, () -> runOnUiThread(this::render));
        render();
    }
    @Override protected void onPause() { super.onPause(); EcgBridge.listUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_CONSENT && res == RESULT_OK) on.setChecked(EcgConsent.active(this));
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req != REQ_HC) return;
        boolean ok = EcgHealthConnect.permitted(this);
        EcgConsent.setHealthConnect(this, ok);
        hc.setChecked(ok);
        if (ok) {                                                           // what is already here goes too
            List<Recording> all = EcgStore.all(this);
            if (!all.isEmpty()) EcgHealthConnect.write(this, all, err -> runOnUiThread(() -> {
                Ui.toast(this, err == null ? getString(R.string.ecg_hc_written, all.size()) : getString(R.string.ecg_hc_failed, err));
                render();
            }));
        }
    }

    private void render() {
        boolean accepted = EcgConsent.accepted(this);
        hc.setEnabled(EcgHealthConnect.available(this) && accepted);        // after consent only
        withdraw.setVisibility(accepted ? android.view.View.VISIBLE : android.view.View.GONE);
        boolean lost = EcgConsent.healthConnect(this) && EcgHealthConnect.available(this) && !EcgHealthConnect.permitted(this);
        int pending = EcgConsent.healthConnect(this) ? EcgConsent.hcPending(this).size() : 0;
        hcStatus.setText(lost ? getString(R.string.ecg_hc_permission_lost) : pending > 0 ? getString(R.string.ecg_hc_pending, pending) : "");
        hcStatus.setVisibility(lost || pending > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        hcRetry.setVisibility(!lost && pending > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        hcRetry.setEnabled(true);
        list.removeAllViews();
        new Thread(() -> {
            List<Recording> all = EcgStore.all(this);
            runOnUiThread(() -> {
                list.removeAllViews();
                if (all.isEmpty()) { Ui.note(this, list, getString(EcgConsent.active(this) ? R.string.ecg_none_yet : R.string.ecg_none)); return; }
                for (Recording r : all) {
                    String when = EcgProtocol.isoTime(r.startTime, r.timeOffset).substring(0, 16).replace('T', ' ');
                    Ui.button(this, list, getString(R.string.ecg_row, when, EcgProtocol.classificationName(r.classification), r.avgHeartRate),
                        v -> startActivity(new Intent(this, EcgRecordingActivity.class).putExtra(EcgRecordingActivity.EXTRA_ID, EcgStore.id(r))));
                }
            });
        }, "ecg-list").start();
    }
}
