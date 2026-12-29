// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.WifiNetwork;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Points the back camera at a Wi-Fi QR code and returns its text (EXTRA_TEXT) to WifiActivity. Frames
 * are read in memory (QrReader), never stored; the text holds a password, so it isn't logged.
 */
public final class QrScanActivity extends Activity {
    static final String EXTRA_TEXT = "text";
    private static final String TAG = "QrScan";
    private static final int REQ_CAMERA = 1;

    private TextureView view;
    private TextView status;
    private boolean resumed;
    private HandlerThread thread;
    private Handler bg;
    // background thread
    private CameraDevice device;
    private ImageReader frames;
    private Size size;
    private boolean closed, found;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        view = new TextureView(this); root.addView(view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        status = new TextView(this); status.setTextColor(Color.WHITE); status.setBackgroundColor(0x99000000); status.setTextSize(16); status.setGravity(Gravity.CENTER);
        int p = Ui.dp(this, 16); status.setPadding(p, p, p, p); status.setText(R.string.wifi_scan_hint);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { start(); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
        if (!allowed()) requestPermissions(new String[]{ Manifest.permission.CAMERA }, REQ_CAMERA);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }
    @Override protected void onResume() { super.onResume(); resumed = true; start(); }
    @Override protected void onPause() { super.onPause(); resumed = false; stop(); }
    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (req != REQ_CAMERA || r.length == 0) return;                   // empty: the question was interrupted
        if (r[0] == PackageManager.PERMISSION_GRANTED) start(); else status.setText(R.string.wifi_scan_no_permission);
    }
    private boolean allowed() { return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }

    /** Once the screen is on, its surface is there and the camera is allowed, whichever comes last. */
    private void start() {
        if (thread != null || !resumed || !view.isAvailable() || !allowed()) return;
        thread = new HandlerThread("qr-camera"); thread.start(); bg = new Handler(thread.getLooper());
        bg.post(() -> { closed = false; open(); });
    }
    private void stop() {
        if (thread == null) return;
        bg.post(() -> {
            closed = true;
            if (device != null) { device.close(); device = null; }
            if (frames != null) { frames.close(); frames = null; }
        });
        thread.quitSafely(); thread = null;
    }
    private void fail(String why) { Log.w(TAG, "camera: " + why); runOnUiThread(() -> status.setText(R.string.wifi_scan_no_camera)); }

    @SuppressWarnings("MissingPermission")
    private void open() {
        try {
            CameraManager m = getSystemService(CameraManager.class);
            String id = null;
            for (String c : m.getCameraIdList()) {
                Integer f = m.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (id == null || f != null && f == CameraCharacteristics.LENS_FACING_BACK) id = c;
                if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) break;
            }
            if (id == null) { fail("none"); return; }
            CameraCharacteristics ch = m.getCameraCharacteristics(id);
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            size = pick(map.getOutputSizes(ImageFormat.YUV_420_888));
            frames = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            frames.setOnImageAvailableListener(this::onFrame, bg);
            runOnUiThread(this::fit);
            m.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { if (closed) { d.close(); return; } device = d; session(ch); }
                @Override public void onDisconnected(CameraDevice d) { d.close(); device = null; if (!closed) fail("disconnected"); }
                @Override public void onError(CameraDevice d, int e) { d.close(); device = null; if (!closed) fail("error " + e); }
            }, bg);
        } catch (Exception e) { fail(e.toString()); }
    }
    /** The 4:3 size nearest to 1280x960: enough for a QR code, and quick to read. */
    private static Size pick(Size[] all) {
        Size best = all[0]; long bestOff = Long.MAX_VALUE;
        for (Size s : all) {
            long off = Math.abs((long) s.getWidth() * s.getHeight() - 1280L * 960) + (s.getWidth() * 3 == s.getHeight() * 4 ? 0 : 1_000_000);
            if (off < bestOff) { best = s; bestOff = off; }
        }
        return best;
    }
    /** Upright (the screen is locked to portrait), at the camera's shape. */
    private void fit() {
        int w = view.getWidth(); if (w == 0) return;
        view.setLayoutParams(new FrameLayout.LayoutParams(w, w * size.getWidth() / size.getHeight(), Gravity.CENTER));
    }
    private void session(CameraCharacteristics ch) {
        try {
            SurfaceTexture st = view.getSurfaceTexture(); if (st == null) { fail("no surface"); return; }
            st.setDefaultBufferSize(size.getWidth(), size.getHeight());
            Surface screen = new Surface(st);
            CaptureRequest.Builder r = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            r.addTarget(screen); r.addTarget(frames.getSurface());
            int[] af = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (af != null && Arrays.stream(af).anyMatch(x -> x == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
                r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            device.createCaptureSession(Arrays.asList(screen, frames.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    if (closed) return;
                    try { s.setRepeatingRequest(r.build(), null, bg); } catch (Exception e) { fail(e.toString()); }
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) { fail("session"); }
            }, bg);
        } catch (Exception e) { fail(e.toString()); }
    }

    private void onFrame(ImageReader r) {
        String text;
        try (Image i = r.acquireLatestImage()) {
            if (i == null || found || closed) return;
            Image.Plane p = i.getPlanes()[0]; ByteBuffer b = p.getBuffer();
            byte[] y = new byte[p.getRowStride() * i.getHeight()];         // the buffer's last line may be cut short
            b.get(y, 0, Math.min(y.length, b.remaining()));
            text = QrReader.frame(y, p.getRowStride(), i.getWidth(), i.getHeight());
        } catch (IllegalStateException e) { return; }                     // closed meanwhile
        if (text == null) return;
        if (WifiNetwork.fromQr(text) == null) { runOnUiThread(() -> status.setText(R.string.wifi_scan_other)); return; }
        found = true;
        runOnUiThread(() -> { setResult(RESULT_OK, new Intent().putExtra(EXTRA_TEXT, text)); finish(); });
    }
}
