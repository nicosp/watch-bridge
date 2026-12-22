package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** When the watch's button moves the call's sound to the watch, and what isn't that button. */
public class TakeCallTests {
    private static final int OFF = 10, CONNECTING = 11, ON = 12;        // BluetoothHeadset.STATE_AUDIO_*
    private final TakeCall t = new TakeCall();

    /** As told on 2026-12-22: off to off, twice within 70 ms. */
    @Test public void theButton() {
        assertTrue(t.asked(OFF, OFF, true, true, false, 1950)); assertFalse("told twice", t.asked(OFF, OFF, true, true, false, 2017));
        assertTrue("pressed again later", t.asked(OFF, OFF, true, true, false, 9000));
    }
    @Test public void soundThatStartsOrEndsNormally() {
        assertFalse(t.asked(OFF, CONNECTING, true, true, false, 0)); assertFalse(t.asked(CONNECTING, ON, true, true, false, 10));
        assertFalse("the user took it back to the phone", t.asked(ON, OFF, true, true, false, 20)); assertFalse("our own try failed: no loop", t.asked(CONNECTING, OFF, true, true, false, 30));
        assertFalse("not told", t.asked(-1, -1, true, true, false, 40));
        assertTrue("none of these used it up", t.asked(OFF, OFF, true, true, false, 50));
    }
    @Test public void notNow() {
        assertFalse("another headset", t.asked(OFF, OFF, false, true, false, 0)); assertFalse("no call, or one that only rings", t.asked(OFF, OFF, true, false, false, 0));
        assertFalse("already there", t.asked(OFF, OFF, true, true, true, 0));
    }
}
