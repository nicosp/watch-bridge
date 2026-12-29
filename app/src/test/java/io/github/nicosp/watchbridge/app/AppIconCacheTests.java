package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import io.github.nicosp.watchbridge.services.WatchApps;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The saved app names, shown until the watch sends its list. */
public class AppIconCacheTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    @Before public void context() { c = new FakeContext(dir.getRoot()); }
    private static void written() throws Exception { CountDownLatch l = new CountDownLatch(1); AppIconCache.afterPendingWrites(l::countDown); assertTrue(l.await(10, TimeUnit.SECONDS)); }
    private static WatchApps apps(String name) {
        WatchApps a = new WatchApps();
        a.setNames("<App><item><AppName>" + name + "</AppName><PackageName>com.one</PackageName><ClassName>com.one</ClassName></item></App>", null);
        return a;
    }

    @Test public void savedLoadedAndForgotten() throws Exception {
        AppIconCache.saveListLater(c, "AA:01", new WatchApps()); written();
        assertNull("nothing known: nothing saved", AppIconCache.loadList(c, "AA:01"));
        AppIconCache.saveListLater(c, "AA:01", apps("One")); written();
        WatchApps a = new WatchApps(); a.restoreNames(AppIconCache.loadList(c, "aa:01"));
        assertEquals("One", a.info("com.one").name);
        AppIconCache.saveListLater(c, "AA:01", apps("Uno")); written();
        assertTrue("a new list replaces it", AppIconCache.loadList(c, "AA:01")[0].contains("Uno"));
        assertNull("another watch's list isn't used", AppIconCache.loadList(c, "AA:02"));
        AppIconCache.forget(c, "AA:02"); written(); assertNotNull(AppIconCache.loadList(c, "AA:01"));
        AppIconCache.forget(c, "aa:01"); written(); assertNull(AppIconCache.loadList(c, "AA:01"));
    }
}
