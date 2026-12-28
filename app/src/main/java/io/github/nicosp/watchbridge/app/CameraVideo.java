package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.Surface;

import io.github.nicosp.watchbridge.services.RtpTsPacker;
import io.github.nicosp.watchbridge.services.WfdSource;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;

/**
 * The live preview on the watch: a Wi-Fi Direct group with it, the Wi-Fi Display handshake
 * (WfdSource) and the phone's camera screen as H.264 (RtpTsPacker). The watch connects to the port
 * the phone announces, which only Android can set: the user must turn on the phone's "Wireless
 * display". Main thread, except the socket (serve) and the encoder (video).
 */
final class CameraVideo {
    private static final String TAG = "CameraVideo";
    private static final long TIMEOUT_MS = 28_000;                             // the watch gives up at 30 s
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static CameraVideo running;

    private final Runnable failed, lost;
    private volatile boolean played;
    private volatile InetSocketAddress to;                                    // where the watch wants the video
    private WifiP2pGroup group;
    private ServerSocket server;
    private volatile Socket socket;
    private volatile boolean closed;
    // The watch shows the picture 360 wide and 480 high (its screen is 360x360), 15 times a second, at up to 700 kbit/s.
    private static final int WIDTH = 480, HEIGHT = 360, FPS = 15, BITRATE = 700_000, RTP_PORT = 15550;
    /** What the watch's player adds to every frame (RtpTsPacker.early): 1.2 to 1.4 s on a Watch3; more than that drops frames. */
    static final int EARLY_MS = 1000;
    private long earlyUs;
    private static final long KEEP_ALIVE_MS = 25_000;
    // the video: all on its own thread, except the frame grabbing (main)
    private HandlerThread videoThread;
    private volatile Handler video;
    private volatile MediaCodec encoder;
    private Surface input;
    private DatagramSocket rtp;
    private volatile boolean drawing;
    private int sent;
    private long firstFrameUs, grabStart, grabs;
    private final Bitmap frame = Bitmap.createBitmap(HEIGHT, WIDTH, Bitmap.Config.ARGB_8888);     // upright
    private final Runnable timeout = () -> fail("the watch didn't connect within " + TIMEOUT_MS / 1000 + " s");

    private CameraVideo(Runnable failed, Runnable lost) { this.failed = failed; this.lost = lost; }

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("camera", Context.MODE_PRIVATE); }
    static boolean enabled(Context c) { return p(c).getBoolean("live_preview", false); }
    static void setEnabled(Context c, boolean on) { p(c).edit().putBoolean("live_preview", on).apply(); }
    /** How much earlier to mark the frames: a setting, as another watch's player may take more or less time to start. */
    static int earlyMs(Context c) { return p(c).getInt("early_ms", EARLY_MS); }
    static void setEarlyMs(Context c, int ms) { p(c).edit().putInt("early_ms", ms).apply(); }
    /** The phone's "Wireless display" is off. False if it is on, or this Android doesn't tell apps. */
    static boolean wirelessDisplayOff(Context c) {
        try { return Settings.Global.getInt(c.getContentResolver(), "wifi_display_on", 0) != 1; }
        catch (RuntimeException e) { return false; }
    }
    /** Why there can be no preview now, or null: the watch then gets its shutter at once. */
    static String unavailableReason(Context c) {
        if (!enabled(c)) return "turned off in Settings";
        if (c.checkSelfPermission(WifiDirect.permission()) != PackageManager.PERMISSION_GRANTED) return "no permission for nearby Wi-Fi devices";
        WifiManager w = c.getSystemService(WifiManager.class);
        if (w == null || !w.isWifiEnabled()) return "the phone's Wi-Fi is off";
        return wirelessDisplayOff(c) ? "the phone's wireless display is off" : null;
    }

    /** On the main thread, not after stop(): failed runs if there will be no video, lost if it played and ended. */
    static void start(Context ctx, String watchMac, Runnable failed, Runnable lost) {
        if (running != null) { Log.i(TAG, "already running"); return; }
        CameraVideo t = running = new CameraVideo(failed, lost);
        t.earlyUs = earlyMs(ctx) * 1000L;
        t.begin(ctx, watchMac);
    }
    static void stop() { CameraVideo t = running; if (t != null) t.close(); }

    private void begin(Context ctx, String mac) {
        MAIN.postDelayed(timeout, TIMEOUT_MS);
        if (mac == null || mac.length() != 17) { fail("the watch sent no Wi-Fi Direct address"); return; }
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(WfdSource.PORT));
        } catch (Exception e) { fail("can't listen on port " + WfdSource.PORT + ": " + e); return; }
        Thread th = new Thread(this::serve, "camera-video"); th.setDaemon(true); th.start();
        group = new WifiP2pGroup(ctx, mac, new WifiP2pGroup.Listener() {
            @Override public void formed() { Log.i(TAG, "the watch is in the group; waiting for it on port " + WfdSource.PORT); }
            @Override public void failed(String why) { fail(why); }
            @Override public void lost() { fail("the group is gone"); }
        });
        group.start();
    }
    private void serve() {
        try (ServerSocket l = server) {
            while (!closed) {
                Socket s = l.accept();
                // Only the watch: the group's network, not the phone's ordinary Wi-Fi.
                if (!s.getLocalAddress().getHostAddress().startsWith("192.168.49.")) { Log.w(TAG, "a connection from outside the group: closed"); s.close(); continue; }
                Log.i(TAG, "the watch connected on port " + WfdSource.PORT);
                MAIN.removeCallbacks(timeout);
                socket = s;
                if (closed) { s.close(); return; }
                MAIN.post(() -> prepareVideo(s.getLocalAddress()));          // the encoder takes a while: ready before the watch asks
                WfdSource[] w = new WfdSource[1];
                w[0] = new WfdSource(s.getInputStream(), s.getOutputStream(), s.getLocalAddress().getHostAddress(), RTP_PORT, m -> Log.i(TAG, m), new WfdSource.Listener() {
                    @Override public void play(int port) {
                        Log.i(TAG, "handshake done: the watch wants video on UDP port " + port);
                        to = new InetSocketAddress(s.getInetAddress(), port);
                        MAIN.post(() -> startVideo(w[0]));
                    }
                    @Override public void keyFrame() { CameraVideo.this.keyFrame(); }
                });
                w[0].run();
                fail("the video session ended"); return;
            }
        } catch (Exception e) { if (!closed) fail("video connection: " + e); }
    }

    private void prepareVideo(InetAddress from) {
        if (closed || videoThread != null) return;
        videoThread = new HandlerThread("camera-video-out"); videoThread.start();
        Handler h = video = new Handler(videoThread.getLooper());
        h.post(() -> {
            try {
                rtp = new DatagramSocket(new InetSocketAddress(from, RTP_PORT));
                openEncoder(h);
            } catch (Exception e) { fail("video encoder: " + e); }
        });
    }
    private void startVideo(WfdSource session) {
        Handler h = video;
        if (closed || h == null) return;
        h.post(() -> { if (!closed && input != null) MAIN.post(grab); });       // once the encoder is open
        h.postDelayed(new Runnable() {
            @Override public void run() {
                try { session.keepAlive(); } catch (Exception e) { return; }              // serve() reports the end
                h.postDelayed(this, KEEP_ALIVE_MS);
            }
        }, KEEP_ALIVE_MS);
    }
    private void openEncoder(Handler h) throws Exception {
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        f.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        f.setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31);
        MediaCodec c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        encoder = c;
        RtpTsPacker packer = new RtpTsPacker(new SecureRandom().nextInt(), 0);
        c.setCallback(new MediaCodec.Callback() {
            private byte[] headers = new byte[0];                            // SPS and PPS: before every key frame
            @Override public void onInputBufferAvailable(MediaCodec m, int i) {}
            @Override public void onOutputFormatChanged(MediaCodec m, MediaFormat o) { Log.i(TAG, "encoder: " + o); }
            @Override public void onError(MediaCodec m, MediaCodec.CodecException e) { fail("video encoder: " + e); }
            @Override public void onOutputBufferAvailable(MediaCodec m, int i, MediaCodec.BufferInfo b) {
                if (closed) return;
                try {
                    ByteBuffer o = m.getOutputBuffer(i);
                    boolean key = (b.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0, config = (b.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    int skip = key && !config ? headers.length : 0;
                    byte[] a = new byte[skip + b.size];
                    System.arraycopy(headers, 0, a, 0, skip);
                    o.position(b.offset); o.get(a, skip, b.size);
                    m.releaseOutputBuffer(i, false);
                    if (config) { headers = a; return; }
                    if (a.length == 0) return;
                    if (sent == 0 && (!key || headers.length == 0)) { keyFrame(); return; }   // the watch can only start with a key frame
                    if (sent == 0) firstFrameUs = b.presentationTimeUs;
                    packer.early(Math.min(earlyUs, (b.presentationTimeUs - firstFrameUs) / 5));    // bit by bit: the watch can't take it at the start
                    for (byte[] p : packer.frame(a, key, b.presentationTimeUs)) rtp.send(new DatagramPacket(p, p.length, to));
                    played = true;
                    if (sent++ == 0 || sent % (FPS * 10) == 0) Log.i(TAG, "video: " + sent + " frames sent; the last " + a.length + " bytes" + (key ? ", a key frame" : ""));
                } catch (Exception e) { if (!closed) fail("sending video: " + e); }
            }
        }, h);
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        input = c.createInputSurface();
        c.start();
    }
    /** One frame from the camera screen to the encoder, FPS times a second (main thread). */
    private final Runnable grab = new Runnable() {
        @Override public void run() {
            if (closed) return;
            long now = SystemClock.uptimeMillis();                            // from the start time, so that delays don't add up
            if (grabStart == 0) grabStart = now;
            grabs = Math.max(grabs + 1, (now - grabStart) * FPS / 1000 + 1);
            MAIN.postAtTime(this, grabStart + grabs * 1000 / FPS);
            if (drawing || !CameraBridge.frame(frame)) return;                // the last one isn't done, or the lens is changing
            drawing = true;
            video.post(() -> {
                try {
                    if (closed) return;
                    Canvas c = input.lockHardwareCanvas();
                    // On its side: the watch's player turns every picture by three quarters
                    // ("enable portrait display" in its mmfw_wfd_sink.ini), to fill its upright view.
                    c.translate(0, HEIGHT); c.rotate(-90);
                    try { c.drawBitmap(frame, 0, 0, null); } finally { input.unlockCanvasAndPost(c); }
                } catch (RuntimeException e) { if (!closed) fail("video frame: " + e); }
                finally { drawing = false; }
            });
        }
    };
    private void keyFrame() {
        Handler h = video; if (h == null) return;
        h.post(() -> {
            MediaCodec c = encoder; if (closed || c == null) return;
            Bundle b = new Bundle(); b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            try { c.setParameters(b); } catch (IllegalStateException ignored) {}
        });
    }
    private void releaseVideo() {
        MAIN.removeCallbacks(grab);
        Handler h = video; if (h == null) return;
        h.removeCallbacksAndMessages(null);
        h.post(() -> {
            MediaCodec c = encoder; encoder = null;
            if (c != null) { try { c.stop(); } catch (IllegalStateException ignored) {} c.release(); }
            if (input != null) input.release();
            if (rtp != null) rtp.close();
            videoThread.quitSafely();
        });
    }

    private void fail(String why) {
        MAIN.post(() -> {
            if (closed) return;
            Log.w(TAG, "no video: " + why);
            boolean p = played;
            close(); (p ? lost : failed).run();
        });
    }
    private void close() {
        if (closed) return;
        closed = true;
        if (running == this) running = null;
        MAIN.removeCallbacks(timeout);
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        Socket s = socket;
        if (s != null) { Thread t = new Thread(() -> { try { s.close(); } catch (Exception ignored) {} }); t.start(); }
        releaseVideo();
        if (group != null) group.close();
        Log.i(TAG, "stopped");
    }
}
