package io.github.nicosp.watchbridge.app;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.CameraRemote;

import java.util.function.Consumer;

/**
 * The watch's Camera Controller on this phone: CameraRemote speaks the protocol, CameraActivity is
 * the camera. Samsung brings Samsung Camera to the front; we bring up our own camera screen (a
 * camera can only be used from a visible screen), over the lock screen if needed.
 */
final class CameraBridge {
    private static final String TAG = "CameraBridge";
    private CameraBridge() {}

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context app;
    private static volatile WatchActions actions;
    /** The open camera screen, or null. */
    private static volatile CameraActivity screen;
    private static Runnable launchTimeout;

    static final CameraRemote REMOTE = new CameraRemote(new CameraRemote.Phone() {
        @Override public void send(byte[] m) {
            ServiceChannel ch = WatchService.channelFor(CameraRemote.PROFILE);
            if (ch != null) ch.send(m); else Log.w(TAG, "no watch connection for " + new String(m));
        }
        @Override public boolean screenLocked() {
            Context c = app; if (c == null) return false;
            KeyguardManager k = c.getSystemService(KeyguardManager.class);
            return k != null && k.isKeyguardLocked();
        }
        @Override public void openCamera(boolean front) { MAIN.post(() -> launch(front)); }
        @Override public void closeCamera() {
            MAIN.post(() -> {
                cancelLaunchTimeout();
                CameraActivity s = screen;
                if (s != null) s.closeFromWatch(); else REMOTE.cameraClosed();   // not shown yet: nothing to close
            });
        }
        @Override public void takePicture() { onScreen(CameraActivity::takePicture); }
        @Override public void setLens(boolean front) { onScreen(s -> s.switchLens(front)); }
        @Override public void setFlash(int mode) { onScreen(s -> s.setFlash(mode)); }
        @Override public void setZoom(double ratio) { onScreen(s -> s.setZoom(ratio)); }
        @Override public void focus(double x, double y) { onScreen(s -> s.focus(x, y)); }
        @Override public Runnable after(long ms, Runnable r) { MAIN.postDelayed(r, ms); return () -> MAIN.removeCallbacks(r); }
        @Override public boolean startPreview(String mac) {
            Context c = app;
            String why = CameraVideo.unavailableReason(c);
            if (why != null) { Log.i(TAG, "no live preview: " + why); return false; }
            MAIN.post(() -> CameraVideo.start(c, mac, REMOTE::noPreview, REMOTE::previewLost));
            return true;
        }
        @Override public void unhandled(String reason, byte[] m) {
            WatchActions a = actions;
            if (a != null) a.unhandled(CameraRemote.PROFILE, reason, m); else Log.w(TAG, reason);
        }
        @Override public void log(String m) { Log.i(TAG, m); }
    });

    /** A message from the watch (router thread). */
    static void onMessage(Context ctx, WatchActions a, byte[] message) {
        app = ctx.getApplicationContext(); actions = a;
        REMOTE.onMessage(message);
    }
    static void linkLost() { REMOTE.linkLost(); }

    /** The preview as the phone shows it, into b; false if there is none now. Main thread. */
    static boolean frame(Bitmap b) { CameraActivity s = screen; return s != null && s.frame(b); }

    private static void onScreen(Consumer<CameraActivity> f) {
        MAIN.post(() -> { CameraActivity s = screen; if (s != null) f.accept(s); });
    }

    /**
     * Shows the camera screen. Android lets a companion app (our watch association) start a screen
     * from the background; if it is blocked anyway, the user gets a notification to open it.
     */
    private static void launch(boolean front) {
        Context c = app; if (c == null) return;
        if (screen != null) return;                                   // already up; it reports cameraOpened
        Intent i = new Intent(c, CameraActivity.class).putExtra(CameraActivity.EXTRA_FRONT, front)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try { c.startActivity(i); } catch (Exception e) { Log.w(TAG, "start camera screen: " + e); }
        cancelLaunchTimeout();
        launchTimeout = () -> {
            launchTimeout = null;
            if (screen != null) return;
            Log.w(TAG, "the camera screen didn't open (background start blocked?)");
            PendingIntent tap = PendingIntent.getActivity(c, 0, new Intent(i).putExtra(CameraActivity.EXTRA_TAPPED, true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notify.post(c, c.getString(R.string.camera_wanted), c.getString(R.string.camera_wanted_text), tap);
            REMOTE.cameraFailed("phone-screen-not-opened");
        };
        MAIN.postDelayed(launchTimeout, 8000);
    }
    private static void cancelLaunchTimeout() { if (launchTimeout != null) { MAIN.removeCallbacks(launchTimeout); launchTimeout = null; } }

    // ---- from CameraActivity (main thread) ----
    static void attached(CameraActivity s) { screen = s; cancelLaunchTimeout(); }
    static void detached(CameraActivity s) { if (screen == s) { screen = null; CameraVideo.stop(); } }
}
