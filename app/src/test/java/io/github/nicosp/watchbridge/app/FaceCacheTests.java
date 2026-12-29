package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.*;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import io.github.nicosp.watchbridge.services.WatchFaces;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The saved watch faces, shown while no watch is connected. */
public class FaceCacheTests {
    @Rule public final TemporaryFolder dir = new TemporaryFolder();
    private FakeContext c;
    @Before public void context() { c = new FakeContext(dir.getRoot()); }
    private static void written() throws Exception { CountDownLatch l = new CountDownLatch(1); FaceCache.afterPendingWrites(l::countDown); assertTrue(l.await(10, TimeUnit.SECONDS)); }
    private static WatchFaces faces() {
        WatchFaces f = new WatchFaces();
        f.setList("<Clock><item><AppName>One</AppName><PackageName>com.one</PackageName><ClassName>com.one</ClassName><ImageFileName>one.png</ImageFileName></item></Clock>");
        f.setCurrent("com.one"); f.addIcons(List.of("one.png"), List.of("AQID"));
        return f;
    }

    @Test public void savedAndLoaded() throws Exception {
        assertFalse(FaceCache.load(c).known()); assertNull(FaceCache.watch(c));
        FaceCache.saveLater(c, "AA:01", new WatchFaces()); written();
        assertNull("nothing known: nothing saved", FaceCache.watch(c));
        FaceCache.saveLater(c, "AA:01", faces()); written();
        WatchFaces f = FaceCache.load(c);
        assertEquals("AA:01", FaceCache.watch(c)); assertEquals(1, f.list().size()); assertEquals("One", f.list().get(0).name); assertEquals("com.one", f.current());
        assertArrayEquals(new byte[]{ 1, 2, 3 }, f.icon(f.list().get(0)));
    }

    @Test public void aListWithoutIconsKeepsTheSavedOnes() throws Exception {
        FaceCache.saveLater(c, "AA:01", faces()); written();
        WatchFaces bare = new WatchFaces(); bare.setList(faces().listXml());
        FaceCache.saveLater(c, "aa:01", bare); written();
        assertEquals(1, FaceCache.load(c).icons().size());
        FaceCache.saveLater(c, "AA:02", bare); written();
        assertEquals("another watch: its own list", "AA:02", FaceCache.watch(c)); assertTrue(FaceCache.load(c).icons().isEmpty());
    }

    @Test public void onlyItsOwnWatchForgetsIt() throws Exception {
        FaceCache.saveLater(c, "AA:01", faces()); written();
        FaceCache.forget(c, "AA:02"); written(); assertTrue(FaceCache.load(c).known());
        FaceCache.forget(c, "aa:01"); written(); assertFalse(FaceCache.load(c).known());
    }
}
