package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Calendar;
import java.util.List;
import java.util.Set;

/** The ECG and blood pressure switches: off until the terms are accepted by someone old enough. */
public class ConsentTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    private static final int YEAR = Calendar.getInstance().get(Calendar.YEAR);
    @Before public void context() { c = new FakeContext(dir.getRoot()); }

    @Test public void offUntilAccepted() {
        assertFalse(Consent.ECG.active(c)); assertFalse(Consent.BP.active(c));
        assertFalse(Consent.ECG.accepted(c)); assertFalse(Consent.BP.accepted(c));
        assertNull(Consent.ECG.dob(c)); assertFalse(Consent.BP.oldEnough(c));
        Consent.ECG.setOn(c, true); Consent.BP.setOn(c, true);
        assertFalse("can't be switched on before the terms", Consent.ECG.active(c)); assertFalse(Consent.BP.active(c));
        assertTrue("nothing stored either", c.prefs("ecg").map.isEmpty() && c.prefs("bp").map.isEmpty());
        assertFalse("no context: off", Consent.ECG.active(null)); assertFalse(Consent.BP.accepted(null));
    }

    @Test public void acceptingOneLeavesTheOtherOff() {
        EcgConsent.setLeftWrist(c, false); Consent.ECG.accept(c, 1980, 4, 17);
        assertTrue(Consent.ECG.active(c)); assertArrayEquals(new int[]{ 1980, 4, 17 }, Consent.ECG.dob(c)); assertFalse(EcgConsent.leftWrist(c));
        assertEquals(Set.of("terms", "accepted_at", "dob_y", "dob_m", "dob_d", "left", "on"), c.prefs("ecg").map.keySet());
        assertFalse("BP has its own terms", Consent.BP.active(c)); assertTrue(c.prefs("bp").map.isEmpty());
        Consent.BP.accept(c, 1980, 4, 17);
        assertTrue(Consent.BP.active(c));
        assertEquals(Set.of("terms", "accepted_at", "dob_y", "dob_m", "dob_d", "on"), c.prefs("bp").map.keySet());
    }

    @Test public void tooYoungStaysOff() {
        EcgConsent.setLeftWrist(c, true); Consent.ECG.accept(c, YEAR - 21, 0, 1); Consent.BP.accept(c, YEAR - 21, 0, 1);
        assertTrue(Consent.ECG.accepted(c)); assertFalse(Consent.ECG.oldEnough(c)); assertFalse(Consent.ECG.active(c)); assertFalse(Consent.BP.active(c));
        EcgConsent.setLeftWrist(c, true); Consent.ECG.accept(c, YEAR - 23, 0, 1); Consent.BP.accept(c, YEAR - 23, 0, 1);
        assertTrue(Consent.ECG.active(c)); assertTrue(Consent.BP.active(c));
    }

    @Test public void newTermsAskAgain() {
        EcgConsent.setLeftWrist(c, true); Consent.ECG.accept(c, 1980, 0, 1); c.prefs("ecg").map.put("terms", 0);
        assertFalse(Consent.ECG.accepted(c)); assertFalse(Consent.ECG.active(c));
    }

    @Test public void switchKeepsTheTerms() {
        Consent.BP.accept(c, 1980, 0, 1); Consent.BP.setOn(c, false);
        assertFalse(Consent.BP.active(c)); assertTrue(Consent.BP.accepted(c));
        Consent.BP.setOn(c, true); assertTrue(Consent.BP.active(c));
    }

    @Test public void withdrawForgetsTermsAndBirthDate() {
        EcgConsent.setLeftWrist(c, false); Consent.ECG.accept(c, 1980, 0, 1); Consent.ECG.setHealthConnect(c, true); EcgConsent.hcPending(c, List.of("a", "b"), List.of());
        Consent.BP.accept(c, 1980, 0, 1); Consent.BP.setHealthConnect(c, true); BpConsent.calibrated(c, 5000);
        Consent.ECG.withdraw(c);
        assertEquals("ECG: only switches and the wrist are left", Set.of("on", "hc", "left"), c.prefs("ecg").map.keySet());
        assertFalse(Consent.ECG.active(c)); assertFalse(Consent.ECG.healthConnect(c)); assertNull(Consent.ECG.dob(c)); assertTrue(EcgConsent.hcPending(c).isEmpty());
        assertTrue("BP is separate", Consent.BP.active(c));
        Consent.BP.withdraw(c);
        assertFalse(Consent.BP.active(c)); assertFalse(Consent.BP.healthConnect(c)); assertNull(Consent.BP.dob(c));
        assertEquals("the watch's calibration isn't consent", 5000, BpConsent.calibrationTime(c));
    }

    @Test public void healthConnectOffDropsWhatWasPending() {
        Consent.ECG.setHealthConnect(c, true);
        EcgConsent.hcPending(c, List.of("a", "b"), List.of()); EcgConsent.hcPending(c, List.of("c"), List.of("a"));
        assertEquals(Set.of("b", "c"), EcgConsent.hcPending(c));
        Consent.ECG.setHealthConnect(c, true); assertEquals(2, EcgConsent.hcPending(c).size());
        Consent.ECG.setHealthConnect(c, false); assertTrue(EcgConsent.hcPending(c).isEmpty());
    }

    @Test public void calibrationRunsOutAtMidnight() {
        assertEquals(-1, BpConsent.validUntil(c));
        BpConsent.calibrated(c, System.currentTimeMillis());
        Calendar k = Calendar.getInstance(); k.setTimeInMillis(BpConsent.validUntil(c));
        assertEquals(0, k.get(Calendar.HOUR_OF_DAY)); assertEquals(0, k.get(Calendar.MILLISECOND));
        assertFalse(BpConsent.needsRecalibration(c));
    }

    @Test public void reportNeverHasTheBirthDate() {
        EcgConsent.setLeftWrist(c, true); Consent.ECG.accept(c, 1983, 10, 29); Consent.BP.accept(c, 1983, 10, 29);
        String s = EcgConsent.summary(c) + BpConsent.summary(c);
        assertFalse(s, s.contains("1983") || s.contains("29"));
        assertEquals("ECG: on, terms accepted, age check ok, Health Connect off, recordings 0\n"
            + "Blood pressure (beta): on, terms accepted, age check ok, calibrated false, needs recalibration false, Health Connect off, readings 0\n", s);
    }
}
