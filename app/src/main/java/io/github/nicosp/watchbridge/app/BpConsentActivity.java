package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.DatePicker;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Calendar;

/**
 * Before blood pressure (beta) can be turned on: the terms and the date of birth (the watch's app is
 * for adults 22 and older). Accepting turns it on; nothing is sent to the watch before that.
 */
public final class BpConsentActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);

        Ui.header(this, root, getString(R.string.bp_terms_heading));
        Ui.text(this, root, getString(R.string.bp_terms));

        Ui.header(this, root, getString(R.string.ecg_dob_heading));
        Ui.note(this, root, getString(R.string.bp_dob_note));
        DatePicker dob = new DatePicker(this);
        dob.setCalendarViewShown(false); dob.setSpinnersShown(true);
        dob.setMaxDate(System.currentTimeMillis());
        int[] d = BpConsent.dob(this);
        if (d == null) d = EcgConsent.dob(this);                          // the one given for ECG, if any
        if (d != null) dob.updateDate(d[0], d[1], d[2]); else dob.updateDate(1980, 0, 1);
        root.addView(dob);

        CheckBox agree = new CheckBox(this); agree.setText(R.string.ecg_agree); agree.setTextSize(15);
        agree.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        root.addView(agree);
        TextView error = Ui.note(this, root, "");
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Button accept = Ui.button(this, root, getString(R.string.bp_accept), v -> {
            Calendar now = Calendar.getInstance();
            if (!EcgProtocol.oldEnough(dob.getYear(), dob.getMonth(), dob.getDayOfMonth(),
                    now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))) {
                error.setText(R.string.bp_too_young); return;
            }
            BpConsent.accept(this, dob.getYear(), dob.getMonth(), dob.getDayOfMonth());
            setResult(RESULT_OK); finish();
        });
        accept.setEnabled(false);
        agree.setOnCheckedChangeListener((x, on) -> accept.setEnabled(on));
        Ui.button(this, root, getString(R.string.ecg_decline), v -> { setResult(RESULT_CANCELED); finish(); });
        setContentView(scroll);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
}
