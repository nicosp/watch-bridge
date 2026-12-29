package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Test;

import io.github.nicosp.watchbridge.services.HostManagerSession.PhoneApp;

import java.util.List;
import java.util.Set;

/** Which phone apps the watch is told about. */
public class CompanionAppsTests {
    @Test public void onlyAppsThatAskForTheCompanionPermission() {
        assertTrue(CompanionApps.isCompanion(new String[]{ "android.permission.INTERNET", "com.samsung.WATCH_APP_TYPE.Companion" }));
        assertFalse(CompanionApps.isCompanion(new String[]{ "android.permission.INTERNET" }));
        assertFalse(CompanionApps.isCompanion(null));
    }
    @Test public void goneSinceTheLastTime() {
        List<PhoneApp> now = List.of(new PhoneApp("A", "com.a", "1", null, false));
        assertEquals(Set.of("com.b"), CompanionApps.gone(Set.of("com.a", "com.b"), now));
        assertTrue(CompanionApps.gone(Set.of(), now).isEmpty());
    }
}
