package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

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
    private Ui.Setting on, hc;
    private Button hcRetry;
    private View withdraw;
    private TextView hcStatus;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        LinearLayout card = Ui.card(this, root, Ui.WARN);
        Ui.text(this, card, getString(R.string.ecg_disclaimer));
        LinearLayout settings = Ui.section(this, root, null);
        on = Ui.setting(this, settings, getString(R.string.ecg_switch), getString(R.string.ecg_switch_note), EcgConsent.active(this), false, want -> {
            if (want && !EcgConsent.accepted(this)) { on.sw.setChecked(false); startActivityForResult(new Intent(this, EcgConsentActivity.class), REQ_CONSENT); return; }
            if (want && !EcgConsent.oldEnough(this)) { on.sw.setChecked(false); Ui.toast(this, getString(R.string.ecg_too_young)); return; }
            EcgConsent.setOn(this, want); render();
        });
        hc = Ui.setting(this, settings, getString(R.string.ecg_hc_switch),
            getString(EcgHealthConnect.available(this) ? R.string.ecg_hc_note : R.string.ecg_hc_unavailable),
            EcgConsent.healthConnect(this) && EcgHealthConnect.permitted(this), false, want -> {
                if (want && !EcgHealthConnect.permitted(this)) { hc.sw.setChecked(false); requestPermissions(new String[]{ EcgHealthConnect.PERMISSION }, REQ_HC); return; }
                EcgConsent.setHealthConnect(this, want);
            });
        hcStatus = Ui.note(this, root, "");
        hcStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hcRetry = Ui.button(this, root, getString(R.string.ecg_hc_retry), v -> {
            v.setEnabled(false); EcgHealthConnect.retryPending(this, false, () -> runOnUiThread(this::render));
        });

        list = Ui.section(this, root, getString(R.string.ecg_recordings));

        LinearLayout data = Ui.section(this, root, getString(R.string.ecg_manage));
        Ui.actionRow(this, data, 0, getString(R.string.ecg_delete_all), null, v -> new AlertDialog.Builder(this)
            .setMessage(R.string.ecg_delete_all_confirm)
            .setPositiveButton(R.string.ecg_delete, (x, y) -> { EcgStore.deleteAll(this); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        withdraw = Ui.actionRow(this, data, 0, getString(R.string.ecg_withdraw), null, v -> new AlertDialog.Builder(this)
            .setMessage(R.string.ecg_withdraw_confirm)
            .setPositiveButton(R.string.ecg_withdraw, (x, y) -> { EcgConsent.withdraw(this); on.sw.setChecked(false); hc.sw.setChecked(false); render(); })
            .setNegativeButton(android.R.string.cancel, null).show());
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        EcgBridge.listUi = () -> runOnUiThread(this::render);
        on.sw.setChecked(EcgConsent.active(this));
        hc.sw.setChecked(EcgConsent.healthConnect(this) && EcgHealthConnect.permitted(this));
        EcgHealthConnect.retryPending(this, false, () -> runOnUiThread(this::render));
        render();
    }
    @Override protected void onPause() { super.onPause(); EcgBridge.listUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_CONSENT && res == RESULT_OK) on.sw.setChecked(EcgConsent.active(this));
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req != REQ_HC) return;
        boolean ok = EcgHealthConnect.permitted(this);
        EcgConsent.setHealthConnect(this, ok);
        hc.sw.setChecked(ok);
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
        withdraw.setVisibility(accepted ? View.VISIBLE : View.GONE);
        boolean lost = EcgConsent.healthConnect(this) && EcgHealthConnect.available(this) && !EcgHealthConnect.permitted(this);
        int pending = EcgConsent.healthConnect(this) ? EcgConsent.hcPending(this).size() : 0;
        hcStatus.setText(lost ? getString(R.string.ecg_hc_permission_lost) : pending > 0 ? getString(R.string.ecg_hc_pending, pending) : "");
        hcStatus.setVisibility(lost || pending > 0 ? View.VISIBLE : View.GONE);
        hcRetry.setVisibility(!lost && pending > 0 ? View.VISIBLE : View.GONE);
        hcRetry.setEnabled(true);
        list.removeAllViews();
        new Thread(() -> {
            List<Recording> all = EcgStore.all(this);
            runOnUiThread(() -> {
                list.removeAllViews();
                if (all.isEmpty()) { Ui.infoRow(this, list, getString(EcgConsent.active(this) ? R.string.ecg_none_yet : R.string.ecg_none), null); return; }
                for (Recording r : all) {
                    String when = EcgProtocol.isoTime(r.startTime, r.timeOffset).substring(0, 16).replace('T', ' ');
                    Ui.navRow(this, list, 0, when, getString(R.string.ecg_row_detail, EcgProtocol.classificationName(r.classification), r.avgHeartRate),
                        v -> startActivity(new Intent(this, EcgRecordingActivity.class).putExtra(EcgRecordingActivity.EXTRA_ID, EcgStore.id(r))));
                }
            });
        }, "ecg-list").start();
    }
}
