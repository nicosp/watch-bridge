package io.github.nicosp.watchbridge.app;

import android.os.Bundle;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;

/**
 * Before a medical feature (Consent) can be turned on: its terms and the date of birth (the watch's
 * apps are for adults 22 and older). Accepting turns it on; nothing is sent to the watch before that.
 */
abstract class ConsentActivity extends Screen {
    private final Consent consent;
    private final int heading, terms, dobNote, tooYoung, accept;
    /** The feature, and its texts (R.string). */
    ConsentActivity(Consent consent, int heading, int terms, int dobNote, int tooYoung, int accept) {
        this.consent = consent; this.heading = heading; this.terms = terms; this.dobNote = dobNote; this.tooYoung = tooYoung; this.accept = accept;
    }
    /** The date of birth to start from, or null. */
    int[] knownDob() { return consent.dob(this); }
    /** Anything else to ask, after the date of birth. */
    void askMore(LinearLayout root) {}
    /** Accepted: keep the answers to askMore (before the feature turns on). */
    void keepMore() {}

    @Override protected final void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = page(16);

        Ui.header(this, root, getString(heading));
        Ui.text(this, root, getString(terms));

        Ui.header(this, root, getString(R.string.ecg_dob_heading));
        Ui.note(this, root, getString(dobNote));
        int[] d = knownDob();
        if (d == null) d = new int[]{ 1980, 0, 1 };
        Ui.DateChoice dob = Ui.dateRow(this, Ui.section(this, root, null), d[0], d[1], d[2], System.currentTimeMillis());
        askMore(root);

        CheckBox agree = new CheckBox(this); agree.setText(R.string.ecg_agree); agree.setTextSize(15);
        agree.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        root.addView(agree);
        TextView error = statusNote(root);
        Button ok = Ui.primaryButton(this, root, getString(accept), v -> {
            if (!Consent.oldEnough(dob.year, dob.month, dob.day)) { error.setText(tooYoung); return; }
            keepMore();
            consent.accept(this, dob.year, dob.month, dob.day);
            setResult(RESULT_OK); finish();
        });
        Ui.setButtonEnabled(ok, false);
        agree.setOnCheckedChangeListener((x, on) -> Ui.setButtonEnabled(ok, on));
        Ui.button(this, root, getString(R.string.ecg_decline), v -> { setResult(RESULT_CANCELED); finish(); });
    }
}
