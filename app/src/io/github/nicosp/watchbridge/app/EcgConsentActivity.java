package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.DatePicker;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;

/**
 * Before ECG can be turned on: the terms, the date of birth (the watch's ECG app is for adults 22
 * and older, and the watch is told the date) and which wrist the watch is worn on. Accepting turns
 * ECG on; nothing is sent to the watch before that.
 */
public final class EcgConsentActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);

        Ui.header(this, root, getString(R.string.ecg_terms_heading));
        Ui.text(this, root, getString(R.string.ecg_terms));

        Ui.header(this, root, getString(R.string.ecg_dob_heading));
        Ui.note(this, root, getString(R.string.ecg_dob_note));
        DatePicker dob = new DatePicker(this);
        dob.setCalendarViewShown(false); dob.setSpinnersShown(true);
        dob.setMaxDate(System.currentTimeMillis());
        int[] d = EcgConsent.dob(this);
        if (d != null) dob.updateDate(d[0], d[1], d[2]); else dob.updateDate(1980, 0, 1);
        root.addView(dob);

        Ui.header(this, root, getString(R.string.ecg_wrist_heading));
        RadioGroup wrist = new RadioGroup(this);
        RadioButton left = new RadioButton(this); left.setText(R.string.ecg_wrist_left); left.setId(android.view.View.generateViewId());
        RadioButton right = new RadioButton(this); right.setText(R.string.ecg_wrist_right); right.setId(android.view.View.generateViewId());
        wrist.addView(left); wrist.addView(right);
        wrist.check(EcgConsent.leftWrist(this) ? left.getId() : right.getId());
        root.addView(wrist);

        CheckBox agree = new CheckBox(this); agree.setText(R.string.ecg_agree); agree.setTextSize(15);
        agree.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        root.addView(agree);
        TextView error = Ui.note(this, root, "");
        error.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Button accept = Ui.button(this, root, getString(R.string.ecg_accept), v -> {
            java.util.Calendar now = java.util.Calendar.getInstance();
            if (!EcgProtocol.oldEnough(dob.getYear(), dob.getMonth(), dob.getDayOfMonth(),
                    now.get(java.util.Calendar.YEAR), now.get(java.util.Calendar.MONTH), now.get(java.util.Calendar.DAY_OF_MONTH))) {
                error.setText(R.string.ecg_too_young); return;
            }
            EcgConsent.accept(this, dob.getYear(), dob.getMonth(), dob.getDayOfMonth(), wrist.getCheckedRadioButtonId() == left.getId());
            setResult(RESULT_OK); finish();
        });
        accept.setEnabled(false);
        agree.setOnCheckedChangeListener((x, on) -> accept.setEnabled(on));
        Ui.button(this, root, getString(R.string.ecg_decline), v -> { setResult(RESULT_CANCELED); finish(); });
        setContentView(scroll);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
}
