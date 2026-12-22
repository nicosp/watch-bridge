package io.github.nicosp.watchbridge.app;

import io.github.nicosp.watchbridge.R;

/** The terms of blood pressure (beta). */
public final class BpConsentActivity extends ConsentActivity {
    public BpConsentActivity() { super(Consent.BP, R.string.bp_terms_heading, R.string.bp_terms, R.string.bp_dob_note, R.string.bp_too_young, R.string.bp_accept); }
    @Override int[] knownDob() { int[] d = super.knownDob(); return d != null ? d : Consent.ECG.dob(this); }   // the one given for ECG, if any
}
