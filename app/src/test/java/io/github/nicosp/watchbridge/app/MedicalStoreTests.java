package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import android.util.Log;

import io.github.nicosp.watchbridge.services.BpProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol;

import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;

/** The stored ECG recordings and blood pressure readings. */
public class MedicalStoreTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    @Before public void context() { c = new FakeContext(dir.getRoot()); Log.LINES.clear(); }

    private static EcgProtocol.Recording ecg(String id, long start) throws Exception { return EcgProtocol.recording(new JSONObject().put("datauuid", id).put("start_time", start).put("avg_hr", 61).put("comment", "SECRET")); }
    private static BpProtocol.Reading bp(String id, long start) throws Exception { return BpProtocol.reading(new JSONObject().put("datauuid", id).put("start_time", start).put("systolic", 121)); }
    private void write(String folder, String name, String text) throws Exception { Files.write(new File(new File(dir.getRoot(), folder), name).toPath(), text.getBytes()); }

    @Test public void ecgNewestFirstAndEachOnce() throws Exception {
        assertTrue(EcgStore.all(c).isEmpty());
        assertTrue(EcgStore.save(c, ecg("a", 1))); assertTrue(EcgStore.save(c, ecg("b", 3))); assertTrue(EcgStore.save(c, ecg("c", 2)));
        assertFalse("the watch sent it again", EcgStore.save(c, ecg("a", 9)));
        assertEquals(3, EcgStore.count(c)); assertEquals("b", EcgStore.all(c).get(0).uuid); assertEquals("a", EcgStore.all(c).get(2).uuid);
        assertEquals("as first received", 1, EcgStore.load(c, "a").startTime);
        assertTrue(EcgStore.delete(c, "a")); assertNull(EcgStore.load(c, "a")); assertEquals(2, EcgStore.count(c));
        EcgStore.deleteAll(c); assertEquals(0, EcgStore.count(c));
    }

    @Test public void idsNeverLeaveTheFolder() throws Exception {
        assertEquals("t5", EcgStore.id(ecg("", 5))); assertEquals("a_b", EcgStore.id(ecg("a/b", 5))); assertEquals("t7", BpStore.id("", 7));
        for (String bad : new String[]{ "", ".hidden", "../x", "a/b" })
            try { EcgStore.delete(c, bad); fail("'" + bad + "' accepted"); } catch (IllegalArgumentException expected) {}
        try { BpStore.save(c, bp("../../x", 1)); fail("accepted"); } catch (IllegalArgumentException expected) {}
        assertEquals(0, BpStore.count(c));
    }

    @Test public void damagedFilesAreSkippedAndLoggedWithoutTheirContent() throws Exception {
        EcgStore.save(c, ecg("good", 1)); BpStore.save(c, bp("good", 1)); Log.LINES.clear();
        write("ecg", "private-id.json", "SECRET 121/80"); write("bp", "private-id.json", "SECRET 121/80");
        assertEquals(1, EcgStore.all(c).size()); assertEquals(1, BpStore.all(c).size());
        assertEquals(2, Log.LINES.size());
        for (String l : Log.LINES) assertFalse(l, l.contains("SECRET") || l.contains("121") || l.contains("private-id"));
    }

    @Test public void bpReadingsAndCalibrationsAreSeparate() throws Exception {
        assertTrue(BpStore.save(c, bp("a", 1))); assertTrue(BpStore.save(c, bp("b", 2))); assertFalse(BpStore.save(c, bp("b", 2)));
        assertTrue(BpStore.saveCalibration(c, new JSONObject().put("datauuid", "k")));
        assertEquals(2, BpStore.count(c)); assertEquals("b", BpStore.all(c).get(0).uuid); assertEquals(121, BpStore.all(c).get(0).systolic);
        BpStore.deleteAll(c); assertEquals(0, BpStore.count(c)); assertEquals(0, new File(dir.getRoot(), "bp-calibration").list().length);
    }
}
