package io.github.nicosp.watchbridge.app;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Waits for the watch's answer to each photo sent, whatever happens to the screen meanwhile. Close it when done. */
final class PhotoAnswer implements WatchListener, AutoCloseable {
    enum Result { TAKEN, REFUSED, NONE }
    private volatile CountDownLatch waiting; private volatile boolean ok;
    PhotoAnswer() { WatchEvents.add(this, Runnable::run); }
    /** Call before sending a photo: earlier answers no longer count. */
    void expect() { ok = false; waiting = new CountDownLatch(1); }
    Result await(long ms) throws InterruptedException {
        return !waiting.await(ms, TimeUnit.MILLISECONDS) ? Result.NONE : ok ? Result.TAKEN : Result.REFUSED;
    }
    @Override public void galleryAnswered(boolean add, boolean good) {
        CountDownLatch l = waiting;
        if (!add || l == null || l.getCount() == 0) return;              // a photo removed, or nothing asked
        ok = good; l.countDown();
    }
    @Override public void close() { WatchEvents.remove(this); }
}
