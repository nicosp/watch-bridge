package io.github.nicosp.watchbridge.app;

import android.widget.LinearLayout;

import io.github.nicosp.watchbridge.R;

/** The terms of ECG, and which wrist the watch is worn on (the watch is told that and the date of birth). */
public final class EcgConsentActivity extends ConsentActivity {
    private int[] wrist;
    public EcgConsentActivity() { super(Consent.ECG, R.string.ecg_terms_heading, R.string.ecg_terms, R.string.ecg_dob_note, R.string.ecg_too_young, R.string.ecg_accept); }
    @Override void askMore(LinearLayout root) {
        Ui.header(this, root, getString(R.string.ecg_wrist_heading));
        wrist = Ui.choiceRows(this, Ui.section(this, root, null),
            new String[]{ getString(R.string.ecg_wrist_left), getString(R.string.ecg_wrist_right) }, EcgConsent.leftWrist(this) ? 0 : 1);
    }
    @Override void keepMore() { EcgConsent.setLeftWrist(this, wrist[0] == 0); }
}
