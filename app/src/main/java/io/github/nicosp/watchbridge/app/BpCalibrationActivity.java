package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.BpProtocol;

import org.json.JSONObject;

import java.util.Locale;

/**
 * Blood-pressure calibration with a cuff (docs/services/bp/BP.md §3, beta, untested): 3 rounds. In each,
 * the watch measures while the user measures with an upper-arm cuff, then the user types the cuff's
 * two numbers. Watch Bridge only relays what the user typed; it never fills in or adjusts values.
 * Rounds 2 and 3 must finish within 30 minutes of round 1.
 */
public final class BpCalibrationActivity extends Activity {
    private enum Step { INTRO, WAITING, CUFF, MEASURING, ENTER, ERROR, DONE }
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private TextView title;
    private Step step = Step.INTRO;
    private int round = 1;
    private String awaited, dataUuid, errorText = "";
    private long round1Done;
    private boolean recalibration, started;
    private final Runnable timeout = () -> {
        if (awaited == null) return;
        String a = awaited; awaited = null;
        BpBridge.phone(this).cancel(null);                               // as Samsung's app on a timeout
        error(getString(BpProtocol.START.equals(a) ? R.string.bp_cal_err_measure_timeout : R.string.bp_cal_err_timeout));
    };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        LinearLayout beta = Ui.card(this, root, Ui.WARN);
        Ui.text(this, beta, getString(R.string.bp_beta));
        title = Ui.header(this, root, "");
        body = Ui.column(this); root.addView(body);
        setContentView(scroll);
        recalibration = BpConsent.calibrationTime(this) > 0;
        show();
    }
    @Override protected void onResume() { super.onResume(); BpBridge.calibrationUi = (a, r, d) -> runOnUiThread(() -> answer(a, r, d)); }
    @Override protected void onPause() { super.onPause(); BpBridge.calibrationUi = null; }
    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(timeout);
        if (started && step != Step.DONE && BpBridge.connected()) BpBridge.phone(this).cancel(null);   // the user left mid-way
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    // ---------------------------------------------------------------- flow
    private void beginRound() {
        if (round > 1 && System.currentTimeMillis() - round1Done > BpProtocol.ROUND_WINDOW_MS) {
            round = 1; error(getString(R.string.bp_cal_err_window)); return;
        }
        started = true;
        if (round == 1) request(BpProtocol.READY); else request(BpProtocol.PREPARE);
    }
    private void request(String action) {
        if (!BpBridge.connected()) { error(getString(R.string.bp_cal_not_connected)); return; }
        BpProtocol.Phone ph = BpBridge.phone(this);
        awaited = action;
        switch (action) {
            case BpProtocol.READY: ph.ready(); break;
            case BpProtocol.PREPARE: ph.prepare(); break;
            case BpProtocol.START: ph.start(); break;
            default: break;
        }
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, BpProtocol.START.equals(action) ? BpProtocol.START_TIMEOUT_MS + 10_000 : BpProtocol.REPLY_TIMEOUT_MS);
        step = BpProtocol.START.equals(action) ? Step.MEASURING : Step.WAITING; show();
    }
    private void sendUpdate(int systolic, int diastolic) {
        if (!BpBridge.connected()) { error(getString(R.string.bp_cal_not_connected)); return; }
        awaited = BpProtocol.UPDATE;
        BpBridge.phone(this).update(systolic, diastolic, round, dataUuid);
        ui.removeCallbacks(timeout); ui.postDelayed(timeout, BpProtocol.REPLY_TIMEOUT_MS);
        step = Step.WAITING; show();
    }
    private void sendFinish() {
        if (!BpBridge.connected()) { error(getString(R.string.bp_cal_not_connected)); return; }
        awaited = recalibration ? BpProtocol.RE : BpProtocol.INITIAL;
        BpBridge.phone(this).finish(recalibration);
        ui.removeCallbacks(timeout); ui.postDelayed(timeout, BpProtocol.REPLY_TIMEOUT_MS);
        step = Step.WAITING; show();
    }

    /** The watch answered (UI thread). */
    private void answer(String action, String result, JSONObject data) {
        if (awaited == null || !awaited.equals(action)) return;          // not what this screen waits for
        ui.removeCallbacks(timeout); awaited = null;
        boolean ok = "success".equalsIgnoreCase(result);
        if (!ok) { error(watchError(result)); return; }
        switch (action) {
            case BpProtocol.PREPARE: request(BpProtocol.READY); break;
            case BpProtocol.READY: step = Step.CUFF; show(); break;
            case BpProtocol.START: dataUuid = data.optString("datauuid", ""); step = Step.ENTER; show(); break;
            case BpProtocol.UPDATE:
                if (round == 1) round1Done = System.currentTimeMillis();
                dataUuid = null;
                if (round < BpProtocol.ROUNDS) { round++; step = Step.INTRO; show(); } else sendFinish();
                break;
            case BpProtocol.INITIAL: case BpProtocol.RE: {
                long t = data.optLong("calibration_time", 0);
                BpConsent.calibrated(this, t > 0 ? t : System.currentTimeMillis());
                step = Step.DONE; show(); break;
            }
            default: break;
        }
    }
    private String watchError(String code) {
        switch (code == null ? "" : code.toLowerCase(Locale.ROOT)) {
            case "sqi": case "low_sqi": return getString(R.string.bp_cal_err_signal);
            case "nobeat": return getString(R.string.bp_cal_err_nobeat);
            case "detect_move": return getString(R.string.bp_cal_err_move);
            case "wearoff": return getString(R.string.bp_cal_err_wearoff);
            case "low_battery": return getString(R.string.bp_cal_err_battery);
            case "not_enough_space": return getString(R.string.bp_cal_err_space);
            case "no_permission": return getString(R.string.bp_cal_err_permission);
            case "lock_screen": return getString(R.string.bp_cal_err_locked);
            case "cancel_calibration": return getString(R.string.bp_cal_err_cancelled);
            default: return getString(R.string.bp_cal_err_other, code == null || code.isEmpty() ? "?" : code);
        }
    }
    private void error(String message) { step = Step.ERROR; errorText = message; show(); }

    // ---------------------------------------------------------------- screens
    private void show() {
        body.removeAllViews();
        title.setText(step == Step.DONE ? getString(R.string.bp_cal_done_title) : getString(R.string.bp_cal_round, round, BpProtocol.ROUNDS));
        switch (step) {
            case INTRO:
                if (round == 1) Ui.text(this, body, getString(R.string.bp_cal_intro));
                else Ui.text(this, body, getString(R.string.bp_cal_next_round));
                Button go = Ui.primaryButton(this, body, getString(R.string.bp_cal_start_round, round), v -> beginRound());
                Ui.setButtonEnabled(go, BpBridge.connected());
                if (!BpBridge.connected()) Ui.note(this, body, getString(R.string.bp_cal_not_connected));
                break;
            case WAITING:
                Ui.text(this, body, getString(R.string.bp_cal_waiting));
                Ui.spinner(this, body);
                break;
            case CUFF:
                Ui.text(this, body, getString(R.string.bp_cal_cuff));
                Ui.primaryButton(this, body, getString(R.string.bp_cal_measure), v -> request(BpProtocol.START));
                break;
            case MEASURING:
                Ui.text(this, body, getString(R.string.bp_cal_measuring));
                Ui.spinner(this, body);
                break;
            case ENTER: {
                Ui.text(this, body, getString(R.string.bp_cal_enter));
                EditText sys = number(getString(R.string.bp_cal_systolic)), dia = number(getString(R.string.bp_cal_diastolic));
                TextView err = Ui.note(this, body, "");
                err.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                Ui.primaryButton(this, body, getString(R.string.bp_cal_save, round), v -> {
                    int s = parse(sys), d = parse(dia);
                    if (!BpProtocol.validCuff(s, d)) { err.setText(getString(R.string.bp_cal_range, BpProtocol.SYS_MIN, BpProtocol.SYS_MAX, BpProtocol.DIA_MIN, BpProtocol.DIA_MAX)); return; }
                    sendUpdate(s, d);
                });
                break;
            }
            case ERROR:
                Ui.text(this, body, errorText);
                Ui.primaryButton(this, body, getString(R.string.bp_cal_retry, round), v -> beginRound());
                break;
            case DONE:
                Ui.text(this, body, getString(R.string.bp_cal_done));
                Ui.primaryButton(this, body, getString(android.R.string.ok), v -> finish());
                break;
        }
    }
    private EditText number(String hint) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER); e.setHint(hint); e.setContentDescription(hint);
        body.addView(e);
        return e;
    }
    private static int parse(EditText e) { try { return Integer.parseInt(e.getText().toString().trim()); } catch (Exception x) { return -1; } }
}
