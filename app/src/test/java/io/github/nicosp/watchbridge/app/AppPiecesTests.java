package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import io.github.nicosp.watchbridge.services.OpenMeteo;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Small pieces of the app: feature defaults, weather cities, photos and SMS matching. */
public class AppPiecesTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    @Before public void context() { c = new FakeContext(dir.getRoot()); }

    @Test public void privacyFeaturesAreOffUntilTurnedOn() {
        assertFalse("the phone's location", Features.enabled(c, "/system/lbs-server")); assertFalse(Features.enabled(c, "/system/reminder"));
        assertFalse(Features.messageHistory(c)); assertFalse(Features.dndSync(c)); assertFalse(Features.smartRelay(c)); assertFalse(Features.extraChecks(c)); assertFalse(Features.forwardQuiet(c));
        assertTrue(Features.enabled(c, "/system/NotificationService"));
        Features.set(c, "/system/NotificationService", false); assertFalse(Features.enabled(c, "/system/NotificationService"));
        Features.set(c, "/system/lbs-server", true); assertTrue(Features.enabled(c, "/system/lbs-server"));
    }

    @Test public void weatherCitiesKeepTheirOrder() {
        assertTrue(WeatherCities.list(c).isEmpty());
        List<OpenMeteo.Place> l = new ArrayList<>(List.of(new OpenMeteo.Place("Nicosia", null, "Cyprus", 35.17, 33.36), new OpenMeteo.Place("London", "England", "United Kingdom", 51.51, -0.13)));
        WeatherCities.save(c, l);
        List<OpenMeteo.Place> r = WeatherCities.list(c);
        assertEquals(2, r.size()); assertEquals("Nicosia", r.get(0).name); assertEquals("", r.get(0).region); assertEquals(-0.13, r.get(1).lon, 0);
        assertTrue(WeatherCities.contains(r, new OpenMeteo.Place("Λευκωσία", null, null, 35.17, 33.36)));
        assertFalse(WeatherCities.contains(r, new OpenMeteo.Place("Nicosia", null, null, 37.75, 14.4)));
        c.prefs("weather").map.put("cities", "damaged"); assertTrue(WeatherCities.list(c).isEmpty());
    }

    @Test public void photosAreResizedAsSamsung() {
        assertEquals("small: as it is", 0, MediaPush.targetLong(700, 500)); assertEquals(0, MediaPush.targetLong(730, 730));
        assertEquals(720, MediaPush.targetLong(4000, 3000)); assertEquals(720, MediaPush.targetLong(3000, 4000)); assertEquals(720, MediaPush.targetLong(731, 400));
        assertEquals("panorama: the short side becomes 360", 1440, MediaPush.targetLong(8000, 2000));
        assertEquals("panorama already low", 0, MediaPush.targetLong(3000, 370));
    }

    @Test public void sameNamesInABatchAreNumbered() {
        Set<String> names = new HashSet<>(); File d = dir.getRoot();
        assertEquals("a.jpg", MediaPush.unique(d, "a.jpg", names).getName());
        assertEquals("a_1.jpg", MediaPush.unique(d, "a.jpg", names).getName());
        assertEquals("a_2.jpg", MediaPush.unique(d, "a.jpg", names).getName());
        assertEquals("noext", MediaPush.unique(d, "noext", names).getName()); assertEquals("noext_1", MediaPush.unique(d, "noext", names).getName());
    }

    @Test public void smsConversationIsFoundByNameOrNumber() {
        assertTrue(SmsReadMarker.matches(List.of(" anna "), "+306941234567", "Anna"));
        assertTrue("country code and spaces differ", SmsReadMarker.matches(List.of("694 1234567"), "+30 694 123 4567", null));
        assertFalse(SmsReadMarker.matches(List.of("694 1234568", "Bob"), "+306941234567", "Anna"));
        assertFalse("too short to be sure", SmsReadMarker.matches(List.of("1234"), "1234", null)); assertFalse(SmsReadMarker.matches(List.of(""), null, ""));
    }
}
