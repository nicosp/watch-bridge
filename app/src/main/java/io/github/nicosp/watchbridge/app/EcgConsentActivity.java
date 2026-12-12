package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;

import java.util.Calendar;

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
        int[] d = EcgConsent.dob(this);
        if (d == null) d = new int[]{ 1980, 0, 1 };
        Ui.DateChoice dob = Ui.dateRow(this, Ui.section(this, root, null), d[0], d[1], d[2], System.currentTimeMillis());

        Ui.header(this, root, getString(R.string.ecg_wrist_heading));
        int[] wrist = Ui.choiceRows(this, Ui.section(this, root, null),
            new String[]{ getString(R.string.ecg_wrist_left), getString(R.string.ecg_wrist_right) }, EcgConsent.leftWrist(this) ? 0 : 1);

        CheckBox agree = new CheckBox(this); agree.setText(R.string.ecg_agree); agree.setTextSize(15);
        agree.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        root.addView(agree);
        TextView error = Ui.note(this, root, "");
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Button accept = Ui.primaryButton(this, root, getString(R.string.ecg_accept), v -> {
            Calendar now = Calendar.getInstance();
            if (!EcgProtocol.oldEnough(dob.year, dob.month, dob.day,
                    now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))) {
                error.setText(R.string.ecg_too_young); return;
            }
            EcgConsent.accept(this, dob.year, dob.month, dob.day, wrist[0] == 0);
            setResult(RESULT_OK); finish();
        });
        Ui.setButtonEnabled(accept, false);
        agree.setOnCheckedChangeListener((x, on) -> Ui.setButtonEnabled(accept, on));
        Ui.button(this, root, getString(R.string.ecg_decline), v -> { setResult(RESULT_CANCELED); finish(); });
        setContentView(scroll);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
}
