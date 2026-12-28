package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.graphics.ImageFormat;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.CameraRemote;
import io.github.nicosp.watchbridge.services.Saft;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * The phone's camera while the watch's Camera Controller uses it (CameraBridge / CameraRemote).
 * Plain Camera2, no library. Shows its own preview on the phone (CameraVideo sends it to the watch),
 * takes the pictures the watch asks for, saves them to DCIM/Camera, and sends the watch a
 * thumbnail over SAFT, as Samsung's plugin does. Works over the lock screen, like a secure camera:
 * it shows only the camera, never the gallery.
 */
public final class CameraActivity extends Activity {
    static final String EXTRA_FRONT = "front";
    /** Opened by the user from our notification, after the watch's request timed out. */
    static final String EXTRA_TAPPED = "tapped";
    private static final String TAG = "CameraActivity";
    private static final int REQ_CAMERA = 1;
    /** Opened with the phone's screen off, Android stops and restarts this screen while the display turns on. */
    private static final long WAKING_MS = 3000, WAKE_GRACE_MS = 1500;

    private TextureView view;
    private TextView status;
    private HandlerThread thread;
    private Handler bg;
    private CameraManager manager;

    // camera state (background thread)
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader jpeg;
    private CameraCharacteristics chars;
    private CaptureRequest.Builder preview;
    private boolean front, closing, closedByWatch;
    private int opening;                                                  // the latest open(); an older one's callbacks are ignored
    // main thread
    private long createdAt;
    private boolean stopped, stoppedWaking, reopened, reopenOnStart;
    private final Runnable leave = () -> { if (stopped && !isFinishing()) finish(); };
    private int flash = CameraRemote.FLASH_OFF;
    private double zoom = 1;
    private Size previewSize;

    @Override protected void onCreate(Bundle b) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(b);
        if (!CameraBridge.REMOTE.wantsCamera() && !getIntent().getBooleanExtra(EXTRA_TAPPED, false)) {   // Android brought the screen back after a restart: the watch isn't using it
            Log.i(TAG, "restored without the watch: closed");
            closing = true; finish(); return;
        }
        createdAt = SystemClock.uptimeMillis();
        setShowWhenLocked(true); setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        front = getIntent().getBooleanExtra(EXTRA_FRONT, false);
        manager = getSystemService(CameraManager.class);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new TextureView(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL); bar.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Ui.dp(this, 16); bar.setPadding(pad, pad, pad, pad);
        status = new TextView(this); status.setTextColor(Color.WHITE); status.setGravity(Gravity.CENTER);
        status.setText(R.string.camera_status);
        bar.addView(status);
        LinearLayout buttons = new LinearLayout(this); buttons.setGravity(Gravity.CENTER);
        Button shoot = Ui.primaryButton(this, buttons, getString(R.string.camera_take_picture), v -> takePicture());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        half.setMarginEnd(Ui.dp(this, 8)); shoot.setLayoutParams(half);
        Button close = new Button(this); close.setText(R.string.camera_close); close.setAllCaps(false); close.setOnClickListener(v -> finish());
        buttons.addView(close, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(buttons);
        root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);

        thread = new HandlerThread("camera"); thread.start(); bg = new Handler(thread.getLooper());
        CameraBridge.attached(this);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{ Manifest.permission.CAMERA }, REQ_CAMERA);
        else whenViewReady();
    }

    @Override public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (req != REQ_CAMERA) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) whenViewReady();
        else { CameraBridge.REMOTE.cameraFailed("no-camera-permission"); closing = true; finish(); }
    }

    private void whenViewReady() {
        Log.i(TAG, "permission ok; preview surface " + (view.isAvailable() ? "ready" : "pending"));
        if (view.isAvailable()) { bg.post(this::open); return; }
        view.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { bg.post(CameraActivity.this::open); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
    }

    // ---- opening (background thread) ----
    private String cameraId(boolean wantFront) throws CameraAccessException {
        String any = null;
        for (String id : manager.getCameraIdList()) {
            Integer f = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (any == null) any = id;
            if (f != null && (f == CameraCharacteristics.LENS_FACING_FRONT) == wantFront) return id;
        }
        return any;
    }
    @SuppressWarnings("MissingPermission")
    private void open() {
        Log.i(TAG, "opening the " + (front ? "front" : "back") + " camera" + (closing ? " (closing: skipped)" : ""));
        if (closing) return;
        closeCamera();                                                     // opened before, if the preview surface was made again
        final int me = ++opening;
        try {
            String id = cameraId(front);
            if (id == null) { fail("no-camera"); return; }
            chars = manager.getCameraCharacteristics(id);
            Integer f = chars.get(CameraCharacteristics.LENS_FACING);
            front = f != null && f == CameraCharacteristics.LENS_FACING_FRONT;
            StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size photo = largest43(map.getOutputSizes(ImageFormat.JPEG), Integer.MAX_VALUE);
            previewSize = largest43(map.getOutputSizes(SurfaceTexture.class), 1920);
            jpeg = ImageReader.newInstance(photo.getWidth(), photo.getHeight(), ImageFormat.JPEG, 2);
            jpeg.setOnImageAvailableListener(this::onJpeg, bg);
            runOnUiThread(this::fitPreview);
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { if (me != opening) { d.close(); return; } device = d; startSession(); }
                @Override public void onDisconnected(CameraDevice d) { d.close(); if (me != opening) return; device = null; fail("camera-disconnected"); }
                @Override public void onError(CameraDevice d, int e) { d.close(); if (me != opening) return; device = null; fail("camera-error-" + e); }
            }, bg);
        } catch (Exception e) { Log.w(TAG, "open: " + e); fail("camera-unavailable"); }
    }
    /** The largest 4:3 size whose long side is at most max (or the largest of any shape). */
    private static Size largest43(Size[] sizes, int max) {
        Size best = null, any = null;
        for (Size s : sizes) {
            int l = Math.max(s.getWidth(), s.getHeight()), sh = Math.min(s.getWidth(), s.getHeight());
            if (l > max) continue;
            if (any == null || l * sh > any.getWidth() * any.getHeight()) any = s;
            if (l * 3 == sh * 4 && (best == null || l * sh > best.getWidth() * best.getHeight())) best = s;
        }
        return best != null ? best : any != null ? any : sizes[0];
    }
    /** Portrait preview at the camera's aspect ratio, full width. */
    private void fitPreview() {
        if (previewSize == null) return;
        int w = view.getWidth() > 0 ? view.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int h = w * Math.max(previewSize.getWidth(), previewSize.getHeight()) / Math.min(previewSize.getWidth(), previewSize.getHeight());
        view.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }

    private void startSession() {
        try {
            SurfaceTexture st = view.getSurfaceTexture();
            if (st == null) { fail("no-preview-surface"); return; }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface surface = new Surface(st);
            preview = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            preview.addTarget(surface);
            if (hasAf(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) preview.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            device.createCaptureSession(Arrays.asList(surface, jpeg.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    applyFlash(preview); applyZoom(preview);
                    repeat();
                    double[] r = zoomRange();
                    zoom = Math.max(r[0], Math.min(r[1], 1));
                    CameraBridge.REMOTE.cameraOpened(front, r[0], r[1], hasAf(CaptureRequest.CONTROL_AF_MODE_AUTO));
                    runOnUiThread(() -> status.setText(front ? R.string.camera_status_front : R.string.camera_status_back));
                }
                @Override public void onConfigureFailed(CameraCaptureSession s) { fail("session-failed"); }
            }, bg);
        } catch (Exception e) { Log.w(TAG, "session: " + e); fail("session-failed"); }
    }
    private void repeat() {
        try { if (session != null) session.setRepeatingRequest(preview.build(), null, bg); }
        catch (Exception e) { Log.w(TAG, "preview: " + e); }
    }
    private void fail(String reason) {
        Log.w(TAG, "camera: " + reason);
        runOnUiThread(() -> {
            if (closing) return;
            if (stoppedWaking && !reopened) {                               // interrupted by the display turning on: once more
                reopened = true;
                if (stopped) reopenOnStart = true; else whenViewReady();
                return;
            }
            CameraBridge.REMOTE.cameraFailed(reason);
            closing = true; finish();
        });
    }

    // ---- features ----
    private boolean hasAf(int mode) {
        int[] m = chars == null ? null : chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        if (m != null) for (int x : m) if (x == mode) return true;
        return false;
    }
    private boolean hasFlash() { Boolean f = chars == null ? null : chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE); return Boolean.TRUE.equals(f); }
    private double[] zoomRange() {
        Range<Float> r = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);   // cameras without it: crop-based zoom
        if (r != null) return new double[]{ Math.max(1, r.getLower()), r.getUpper() };
        Float max = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        return new double[]{ 1, max != null ? max : 1 };
    }
    private void applyZoom(CaptureRequest.Builder r) {
        if (chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
            r.set(CaptureRequest.CONTROL_ZOOM_RATIO, (float) zoom); return;
        }
        Rect a = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (a == null) return;
        int w = (int) (a.width() / zoom), h = (int) (a.height() / zoom);
        r.set(CaptureRequest.SCALER_CROP_REGION, new Rect(a.centerX() - w / 2, a.centerY() - h / 2, a.centerX() + w / 2, a.centerY() + h / 2));
    }
    private void applyFlash(CaptureRequest.Builder r) {
        if (!hasFlash()) { r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON); return; }
        r.set(CaptureRequest.CONTROL_AE_MODE, flash == CameraRemote.FLASH_ON ? CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
            : flash == CameraRemote.FLASH_AUTO ? CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH : CaptureRequest.CONTROL_AE_MODE_ON);
        if (flash == CameraRemote.FLASH_OFF) r.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
    }

    /** The picture on the screen now (upright, any lens), scaled into b. Main thread. */
    boolean frame(Bitmap b) {
        if (closing || !view.isAvailable()) return false;
        b.eraseColor(Color.BLACK);                                     // also marks b as changed, so a canvas doesn't draw the old one
        view.getBitmap(b);
        return true;
    }

    // ---- commands (main thread, from CameraBridge or the buttons) ----
    void setFlash(int mode) { bg.post(() -> { flash = mode; if (preview != null) { applyFlash(preview); repeat(); } }); }
    void setZoom(double ratio) { bg.post(() -> { zoom = ratio; if (preview != null) { applyZoom(preview); repeat(); } }); }
    void switchLens(boolean toFront) {
        bg.post(() -> {
            if (toFront == front && device != null) return;
            front = toFront;
            closeCamera();
            open();                                                    // reports cameraOpened again
        });
    }
    /** Tap-to-focus at x, y (0..1 of the portrait preview). */
    void focus(double x, double y) {
        bg.post(() -> {
            if (preview == null || session == null) return;
            Rect a = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Integer o = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            if (a == null) return;
            double sx, sy;                                             // portrait view -> sensor (landscape) coordinates
            switch (o == null ? 90 : o) {
                case 90:  sx = y; sy = 1 - x; break;
                case 270: sx = 1 - y; sy = x; break;
                case 180: sx = 1 - x; sy = 1 - y; break;
                default:  sx = x; sy = y;
            }
            int cx = a.left + (int) (sx * a.width()), cy = a.top + (int) (sy * a.height()), half = Math.min(a.width(), a.height()) / 10;
            MeteringRectangle m = new MeteringRectangle(Math.max(a.left, cx - half), Math.max(a.top, cy - half), 2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX - 1);
            preview.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{ m });
            preview.set(CaptureRequest.CONTROL_AE_REGIONS, new MeteringRectangle[]{ m });
            if (hasAf(CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                preview.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
                try {
                    session.stopRepeating();
                    preview.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                    session.capture(preview.build(), null, bg);
                    preview.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
                } catch (Exception e) { Log.w(TAG, "focus: " + e); }
            }
            repeat();
        });
    }
    void takePicture() {
        bg.post(() -> {
            if (session == null || device == null) return;
            try {
                CaptureRequest.Builder c = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                c.addTarget(jpeg.getSurface());
                Integer af = preview.get(CaptureRequest.CONTROL_AF_MODE);
                if (af != null) c.set(CaptureRequest.CONTROL_AF_MODE, af);
                MeteringRectangle[] regions = preview.get(CaptureRequest.CONTROL_AF_REGIONS);
                if (regions != null) c.set(CaptureRequest.CONTROL_AF_REGIONS, regions);
                applyFlash(c); applyZoom(c);
                Integer o = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
                c.set(CaptureRequest.JPEG_ORIENTATION, o == null ? 90 : o);     // the screen is portrait
                CameraBridge.REMOTE.captureStarted();
                session.capture(c.build(), new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult t) { Log.i(TAG, "captured"); }
                }, bg);
            } catch (Exception e) { Log.w(TAG, "take picture: " + e); CameraBridge.REMOTE.error("capture-failed"); }
        });
    }

    // ---- the picture (background thread) ----
    private void onJpeg(ImageReader r) {
        byte[] bytes;
        try (Image img = r.acquireNextImage()) {
            if (img == null) return;
            ByteBuffer b = img.getPlanes()[0].getBuffer(); bytes = new byte[b.remaining()]; b.get(bytes);
        }
        String name = "IMG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date()) + ".jpg";
        Uri saved = save(name, bytes);
        Log.i(TAG, "picture saved: " + (saved != null ? saved : "failed"));
        runOnUiThread(() -> Ui.toast(this, getString(saved != null ? R.string.camera_saved : R.string.camera_not_saved)));
        File thumb = thumbnail(bytes);
        CameraBridge.REMOTE.pictureTaken();
        if (thumb == null) { CameraBridge.REMOTE.thumbnailFailed(Saft.R_CHANNEL_IO); return; }
        SaftHub.send(CameraRemote.PROFILE, thumb, thumb.getPath(), (ok, reason) -> {
            if (!ok) CameraBridge.REMOTE.thumbnailFailed(reason);
            if (!thumb.delete()) Log.w(TAG, "couldn't delete " + thumb);
        });
    }
    /** To DCIM/Camera, like the phone's camera app. */
    private Uri save(String name, byte[] jpegBytes) {
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Camera/");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri u = getContentResolver().insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (u == null) return null;
            try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(jpegBytes); }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(u, v, null, null);
            return u;
        } catch (Exception e) { Log.w(TAG, "save: " + e); return null; }
    }
    /** A small upright JPEG for the watch (Samsung: half the camera's thumbnail, upright, q100). */
    private File thumbnail(byte[] jpegBytes) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, o);
            int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= 480) s *= 2;
            o = new BitmapFactory.Options(); o.inSampleSize = s;
            Bitmap bm = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, o);
            int deg;
            switch (new ExifInterface(new ByteArrayInputStream(jpegBytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                case ExifInterface.ORIENTATION_ROTATE_90: deg = 90; break;
                case ExifInterface.ORIENTATION_ROTATE_180: deg = 180; break;
                case ExifInterface.ORIENTATION_ROTATE_270: deg = 270; break;
                default: deg = 0;                                      // already upright (the camera rotated the pixels)
            }
            float scale = 480f / Math.max(bm.getWidth(), bm.getHeight());
            Matrix m = new Matrix(); m.postScale(Math.min(1, scale), Math.min(1, scale)); m.postRotate(deg);
            Bitmap t = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
            File f = new File(getFilesDir(), "thumb_" + System.currentTimeMillis() + ".jpg");
            try (FileOutputStream out = new FileOutputStream(f)) { t.compress(Bitmap.CompressFormat.JPEG, 90, out); }
            return f;
        } catch (Exception e) { Log.w(TAG, "thumbnail: " + e); return null; }
    }

    // ---- closing ----
    /** The watch closed Camera Controller. */
    void closeFromWatch() { closedByWatch = true; finish(); }
    private void closeCamera() {
        try { if (session != null) session.close(); } catch (Exception ignored) {}
        try { if (device != null) device.close(); } catch (Exception ignored) {}
        try { if (jpeg != null) jpeg.close(); } catch (Exception ignored) {}
        session = null; device = null; jpeg = null; preview = null;
    }
    /** Leaving the screen ends the session: a camera can't be used from the background. */
    @Override protected void onStop() {
        super.onStop();
        stopped = true;
        if (isChangingConfigurations() || isFinishing()) return;
        if (SystemClock.uptimeMillis() - createdAt > WAKING_MS) { finish(); return; }
        Log.i(TAG, "stopped while opening: waiting for the display");
        stoppedWaking = true;
        view.postDelayed(leave, WAKE_GRACE_MS);
    }
    @Override protected void onStart() {
        super.onStart();
        stopped = false;
        if (view == null) return;                                          // onCreate finished at once
        view.removeCallbacks(leave);
        if (reopenOnStart) { reopenOnStart = false; whenViewReady(); }
    }
    @Override protected void onDestroy() {
        closing = true;
        CameraBridge.detached(this);
        if (bg != null) bg.post(() -> { closeCamera(); thread.quitSafely(); });
        CameraBridge.REMOTE.cameraClosed();                            // no-op if it never opened or already reported
        Log.i(TAG, "closed" + (closedByWatch ? " by the watch" : ""));
        super.onDestroy();
    }
}
