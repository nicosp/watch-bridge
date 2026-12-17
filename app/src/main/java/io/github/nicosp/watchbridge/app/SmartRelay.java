// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.services.ContextCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * Smart relay (docs/services/context/CONTEXT.md): while the watch shows a phone notification it asks
 * to hear, for about 30 s, whether the phone is picked up; then it asks the phone to open that
 * app. Samsung's phone detects the pick-up with its own motion algorithm. Watch Bridge counts the
 * phone's screen turning on, or the phone being unlocked, in that window: a change the user
 * makes, never a screen that was already on.
 */
final class SmartRelay {
    private static final String TAG = "SmartRelay";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Context app;
    private static BroadcastReceiver receiver;
    private static final Runnable EXPIRE = () -> { Log.i(TAG, "window closed, not picked up"); stop(); };
    private SmartRelay() {}

    /** Watch for seconds; a new request restarts the window, as Samsung's handleTimer does. */
    static synchronized boolean start(Context ctx, int seconds) {
        app = ctx.getApplicationContext();
        MAIN.removeCallbacks(EXPIRE);
        if (receiver == null) {
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { pickedUp(i.getAction()); }
            };
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            app.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        }
        MAIN.postDelayed(EXPIRE, seconds * 1000L);
        Log.i(TAG, "watching for " + seconds + " s");
        return true;
    }

    static synchronized void stop() {
        MAIN.removeCallbacks(EXPIRE);
        if (receiver != null) {
            try { app.unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            receiver = null;
        }
    }

    private static void pickedUp(String why) {
        synchronized (SmartRelay.class) { if (receiver == null) return; }
        stop();
        ServiceChannel ch = WatchService.channelFor(WatchRouter.P_CONTEXT);
        if (ch == null) { Log.w(TAG, "picked up, but the watch's channel is closed"); return; }
        try {
            ch.send(ContextCodec.motionEvent());
            Log.i(TAG, "picked up (" + (Intent.ACTION_SCREEN_ON.equals(why) ? "screen on" : "unlocked") + "): told the watch");
        } catch (Exception e) {
            Log.w(TAG, "motion event: " + e);
        }
    }
}
