package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Who hears what the watch did, and waiting for its answers to photos. */
public class WatchEventsTests {
    private static final class Ear implements WatchListener {
        final List<String> heard = new ArrayList<>();
        @Override public void facesChanged() { heard.add("faces"); }
        @Override public void appRemoved(String pkg, boolean ok) { heard.add(pkg + " " + ok); }
    }
    private final Ear a = new Ear(), b = new Ear();
    @After public void clear() { WatchEvents.remove(a); WatchEvents.remove(b); }

    @Test public void everyoneHears() {
        WatchEvents.send(WatchListener::facesChanged);                   // nobody: fine
        WatchEvents.add(a, Runnable::run); WatchEvents.add(b, Runnable::run);
        WatchEvents.send(WatchListener::facesChanged); WatchEvents.send(l -> l.appRemoved("com.x", true));
        WatchEvents.send(WatchListener::bpChanged);                      // not overridden: nothing
        assertEquals(List.of("faces", "com.x true"), a.heard); assertEquals(a.heard, b.heard);
    }

    /** A screen opened again: the old one goes after the new one came. */
    @Test public void leavingDoesNotSilenceTheOther() {
        WatchEvents.add(a, Runnable::run); WatchEvents.add(b, Runnable::run); WatchEvents.remove(a); WatchEvents.remove(a);
        WatchEvents.send(WatchListener::facesChanged);
        assertTrue(a.heard.isEmpty()); assertEquals(List.of("faces"), b.heard);
    }

    @Test public void addedTwiceHearsOnce() {
        WatchEvents.add(a, Runnable::run); WatchEvents.add(a, Runnable::run);
        WatchEvents.send(WatchListener::facesChanged); assertEquals(1, a.heard.size());
    }

    @Test public void nothingArrivesAfterLeaving() {
        List<Runnable> mainThread = new ArrayList<>();
        WatchEvents.add(a, mainThread::add); WatchEvents.send(WatchListener::facesChanged);
        assertTrue("run where asked", a.heard.isEmpty()); assertEquals(1, mainThread.size());
        WatchEvents.remove(a); mainThread.forEach(Runnable::run);
        assertTrue("it was on its way when the screen went", a.heard.isEmpty());
        WatchEvents.add(a, mainThread::add); mainThread.forEach(Runnable::run); assertTrue("an old one doesn't come back", a.heard.isEmpty());
    }

    @Test public void listenersMayLeaveWhileHearing() {
        WatchListener once = new WatchListener() { @Override public void facesChanged() { a.heard.add("once"); WatchEvents.remove(this); } };
        WatchEvents.add(once, Runnable::run); WatchEvents.add(b, Runnable::run);
        WatchEvents.send(WatchListener::facesChanged); WatchEvents.send(WatchListener::facesChanged);
        assertEquals(List.of("once"), a.heard); assertEquals(2, b.heard.size());
    }

    private static void answer(boolean add, boolean ok) { WatchEvents.send(l -> l.galleryAnswered(add, ok)); }
    @Test public void photoAnswers() throws Exception {
        try (PhotoAnswer p = new PhotoAnswer()) {
            answer(true, true);                                          // nothing asked yet
            p.expect(); assertEquals(PhotoAnswer.Result.NONE, p.await(10));
            p.expect(); answer(true, true); assertEquals(PhotoAnswer.Result.TAKEN, p.await(1000));
            answer(true, true); p.expect(); assertEquals("an earlier answer doesn't count", PhotoAnswer.Result.NONE, p.await(10));
            p.expect(); answer(true, false); answer(true, true); assertEquals("the first answer counts", PhotoAnswer.Result.REFUSED, p.await(1000));
            p.expect(); answer(false, true); assertEquals("a photo removed is no answer to one sent", PhotoAnswer.Result.NONE, p.await(10));
        }
    }

    /** The gallery left and opened again while a photo is on its way. */
    @Test public void photoAnswerOutlivesTheScreen() throws Exception {
        WatchEvents.add(a, Runnable::run);
        CountDownLatch asked = new CountDownLatch(1); PhotoAnswer.Result[] r = new PhotoAnswer.Result[1];
        Thread t = new Thread(() -> { try (PhotoAnswer p = new PhotoAnswer()) { p.expect(); asked.countDown(); r[0] = p.await(5000); } catch (InterruptedException ignored) {} });
        t.start(); assertTrue(asked.await(5, TimeUnit.SECONDS));
        WatchEvents.add(b, Runnable::run); WatchEvents.remove(a);
        answer(true, true); t.join(5000); assertEquals(PhotoAnswer.Result.TAKEN, r[0]);
    }
}
