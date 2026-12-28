package io.github.nicosp.watchbridge.services;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Camera remote (/wearable/cameracontrol, ch 127, phone = provider): the watch's Camera Controller
 * app drives the phone's camera. Spec: docs/services/CAMERA.md.
 *
 * Samsung's plugin relays the watch to Samsung Camera, which doesn't exist on other phones; here
 * the phone's camera is our own screen (the app's CameraActivity, behind {@link Phone}). This class
 * is the protocol and its state: which messages start and stop the camera, the timer countdown,
 * zoom steps, and the replies the watch expects. The live preview itself is the app's (CameraVideo).
 * Not supported (logged): video recording and burst shots.
 *
 * Messages are one JSON object each, {"msgId":..., "value":...}, sent with plain send(); a null or
 * empty value is left out (Samsung's mInnerHandle).
 */
public final class CameraRemote {
    public static final String PROFILE = "/wearable/cameracontrol";
    public static final int CHANNEL_ID = 127;

    /** The phone side. Commands may be called on any thread and must return quickly. */
    public interface Phone {
        /** One message to the watch on ch 127. */
        void send(byte[] message);
        boolean screenLocked();
        /** The phone's Wi-Fi frequency in MHz, or 0 (on-wfd-frequency). */
        default int wifiFrequencyMhz() { return 0; }
        /** Show the camera screen; it reports back with cameraOpened() or cameraFailed(). */
        void openCamera(boolean front);
        void closeCamera();
        void takePicture();
        void setLens(boolean front);
        /** FLASH_OFF / FLASH_ON / FLASH_AUTO. */
        void setFlash(int mode);
        void setZoom(double ratio);
        /** x, y in 0..1 of the preview frame. */
        default void focus(double x, double y) {}
        /** Run r after ms; returns a canceller. */
        Runnable after(long ms, Runnable r);
        /** Try to give the watch its live preview; noPreview() reports that there is none, previewLost() that it ended. False: there won't be. */
        default boolean startPreview(String watchMac) { return false; }
        void unhandled(String reason, byte[] message);
        default void log(String m) {}
    }

    public static final int FLASH_OFF = 0, FLASH_ON = 1, FLASH_AUTO = 2;

    private final Phone phone;
    // camera state, as the watch last saw it
    private boolean open, opening, front, previewing;
    private static final int PREVIEW_RETRIES = 3;
    private static final long PREVIEW_RETRY_MS = 2000;                     // for the watch to notice, and the old group to go
    private int previewRetries;
    private Runnable retryCancel;
    private double zoom = 1, zoomMin = 1, zoomMax = 1;
    private boolean afSupported = true;
    /** The watch's own strings, echoed back verbatim. Flash: on, off, auto_on, auto_off; timer: 0, 2, 5, 10. */
    private String flashValue = "off", timerValue = "0";
    private int timerSeconds;
    private Runnable timerCancel;
    private String watchMac;

    public CameraRemote(Phone phone) { this.phone = phone; }

    // ---- messages to the watch ----
    static byte[] msg(String id) { return msg(id, null); }
    /** value: Integer / Double / Boolean / String (a null or empty String leaves "value" out). */
    static byte[] msg(String id, Object value) {
        try {
            JSONObject o = new JSONObject().put("msgId", id);
            if (value != null && !(value instanceof String && ((String) value).isEmpty())) o.put("value", value);
            return o.toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private void send(String id) { send(id, null); }
    private void send(String id, Object v) {
        phone.log("camera: to the watch: " + id);
        phone.send(msg(id, v));
    }

    // ---- from the watch ----
    public synchronized void onMessage(byte[] payload) {
        String id, value;
        try {
            JSONObject o = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            id = o.getString("msgId"); value = o.optString("value");      // optString: a nested object becomes its JSON text
        } catch (Exception e) { phone.unhandled("camera message isn't JSON with a msgId: " + e.getMessage(), payload); return; }
        phone.log("camera: from the watch: " + id);                         // no value: it can be the watch's MAC
        switch (id) {
            case "notify-camera-controller-app-launched":                   // value: the watch's Wi-Fi MAC
                watchMac = value; start(); break;
            case "request-camera-start":                                    // {"MAC":..., "closeReopenPopup":int}
                String mac = field(value, "MAC"); if (mac != null) watchMac = mac;
                start(); break;
            case "notify-mac-address": watchMac = value; break;
            case "request-camera-terminate":
            case "request-wfd-disconnect":                                  // Samsung: ends mirroring and closes the camera
            case "notify-camera-controller-app-terminated":
                stop(); break;
            case "request-take-picture": takePicture(); break;
            case "request-cancel-timer": cancelTimer(true); break;
            case "set-timer-state":
                timerValue = value; timerSeconds = seconds(value);
                send("on-set-timer-state", value); break;
            case "set-flash-state":
                flashValue = value;
                if (open) phone.setFlash(flashMode(value));
                send("on-set-flash-state", value); break;
            case "set-lens-state":                                          // Samsung passes no value: a toggle
                if (open) { cancelTimer(true); phone.setLens(!front); } break;
            case "set-zoom-level":
                try { zoomTo(Double.parseDouble(value) / 100); } catch (NumberFormatException e) { phone.unhandled("zoom level " + value, payload); }
                break;
            case "increase-zoom-value": zoomTo(zoom + zoomStep()); break;
            case "decrease-zoom-value": zoomTo(zoom - zoomStep()); break;
            case "set-touch-focus": {
                Double x = number(value, "touchX"), y = number(value, "touchY");
                if (open && x != null && y != null && x > 0 && y > 0) phone.focus(norm(x, 480), norm(y, 640));
                break;
            }
            case "request-current-states":
            case "request-switch-to-photo":                                 // photo is our only mode: confirm it (isSupported)
                if (open) states(); break;
            case "request-wfd-on":
            case "notify-app-version":                                      // {"appVersion":1}; no answer exists
            case "notify-success-mirroring":
            case "notify-popup-shown":
            case "notify-provider-launched":
            case "notify-provider-terminated":
            case "notify-camera-controller-widget-launched":
            case "notify-camera-controller-widget-terminated":
                phone.log("camera: " + id + (value.isEmpty() ? "" : " " + value)); break;
            default:                                                        // recording, burst, angle, storage, ...
                phone.unhandled("camera request not supported: " + id, payload);
        }
    }

    /** The watch opened Camera Controller: show the camera (or report it again if it's already open). */
    private void start() {
        send("on-wfd-frequency", phone.wifiFrequencyMhz());
        send(phone.screenLocked() ? "screen-locked" : "screen-unlocked");
        if (open) { started(); return; }
        if (!opening) { opening = true; phone.openCamera(front); }
    }
    private void stop() {
        cancelTimer(false);
        if (open || opening) phone.closeCamera();                          // cameraClosed() reports it
    }

    private void takePicture() {
        if (!open) return;
        if (timerCancel != null) return;                                   // a countdown is already running
        if (timerSeconds <= 0) { phone.takePicture(); return; }
        send("on_timer_start");                                            // (underscores: Samsung's spelling)
        timerCancel = phone.after(timerSeconds * 1000L, () -> {
            synchronized (CameraRemote.this) { timerCancel = null; if (open) phone.takePicture(); }
        });
    }
    private void cancelTimer(boolean tell) {
        if (timerCancel == null) return;
        timerCancel.run(); timerCancel = null;
        if (tell) send("on-cancel-timer");
    }

    private double zoomStep() { return Math.max(0.1, (zoomMax - zoomMin) / 10); }
    private void zoomTo(double z) {
        if (!open) return;
        z = Math.max(zoomMin, Math.min(zoomMax, z));
        zoom = Math.round(z * 100) / 100.0;
        phone.setZoom(zoom);
        send("on-set-zoom-level", percent(zoom));
    }
    /** The watch counts zoom in percent, 100 = 1x. */
    private static int percent(double ratio) { return (int) Math.round(ratio * 100); }

    /** Everything the watch's UI shows, after the camera opens or changes lens. */
    private void started() {
        cancelRetry();
        send("on-camera-started");
        previewing = phone.startPreview(watchMac);
        if (!previewing) endSpinner();
        states();
    }
    /** The preview that startPreview() promised isn't coming: give the watch its shutter without it. */
    public synchronized void noPreview() {
        if (!previewing) return;
        previewing = false;
        if (open) { endSpinner(); states(); }
    }
    /** The preview was playing and is gone (out of range, an error). On on-camera-started the watch connects again if its video has ended. */
    public synchronized void previewLost() {
        if (!previewing || !open || retryCancel != null) return;
        if (++previewRetries > PREVIEW_RETRIES) { noPreview(); return; }
        phone.log("camera: live preview lost, trying again (" + previewRetries + ")");
        retryCancel = phone.after(PREVIEW_RETRY_MS, () -> {
            synchronized (CameraRemote.this) {
                retryCancel = null;
                if (!open || !previewing) return;
                started(); send("on-wfd-frequency", phone.wifiFrequencyMhz());
            }
        });
    }
    private void cancelRetry() { if (retryCancel != null) { retryCancel.run(); retryCancel = null; } }
    private void endSpinner() {
        // The watch shows a spinner until a live preview plays, and there will be none. Its "camera
        // closed" popup removes the spinner, and on-camera-started removes the popup (docs/services/
        // CAMERA.md 4.5). The first on-camera-started is needed too: while the watch waits for the
        // camera to start it shows no popup.
        send("on-camera-terminated");
        send("on-camera-started");
    }
    private void states() {
        send("on-set-lens-state", front ? "front" : "back");
        send("on-set-flash-state", flashValue);
        send("on-set-timer-state", timerValue);
        try {                                                              // the keys the watch app reads
            // Without isSupported the watch says the mode isn't supported. previewWidth/Height as the
            // sensor has them (landscape): the watch turns them, and scales its touch points to 480x640.
            send("on-set-current-states", zoomJson().put("lensState", front ? "front" : "back")
                .put("timerState", timerValue).put("flashState", flashValue).put("modeName", "Photo").put("isSupported", 1)
                .put("previewWidth", 640).put("previewHeight", 480)
                .put("zoomLevel", percent(zoom)).toString());              // a JSON string, as Samsung relays it
            send("on-set-zoom-range", zoomJson().toString());
        } catch (Exception e) { throw new IllegalStateException(e); }
        send("on-set-zoom-level", percent(zoom));                          // last: the watch goes back to 1x on the two above
        send("camera-af-supported", afSupported ? 1 : 0);
    }
    private JSONObject zoomJson() throws org.json.JSONException {
        return new JSONObject().put("zoomMin", percent(zoomMin)).put("zoomMax", percent(zoomMax)).put("zoomStep", percent(zoomStep()));
    }

    // ---- from the camera screen ----
    /** The camera is open (also after a lens switch). */
    public synchronized void cameraOpened(boolean front, double zoomMin, double zoomMax, boolean afSupported) {
        boolean first = !open;
        this.front = front; this.zoomMin = zoomMin; this.zoomMax = Math.max(zoomMin, zoomMax); this.afSupported = afSupported;
        zoom = Math.max(this.zoomMin, Math.min(this.zoomMax, 1));
        open = true; opening = false;
        phone.setFlash(flashMode(flashValue));
        if (first) { previewRetries = 0; started(); send("on-wfd-frequency", phone.wifiFrequencyMhz()); }
        else states();
    }
    /** The camera couldn't open (no permission, in use, ...). */
    public synchronized void cameraFailed(String reason) {
        opening = false;
        phone.log("camera failed: " + reason);
        if (open) cameraClosed(); else send("on-camera-terminated");
    }
    /** The camera screen closed (by the watch, the user, or the link). */
    public synchronized void cameraClosed() {
        cancelTimer(false); cancelRetry(); previewing = false;
        boolean was = open || opening;
        open = false; opening = false;
        if (was) send("on-camera-terminated");
    }
    public synchronized void captureStarted() { send("on-start-capture"); }
    /** Something went wrong but the camera stays open (e.g. one capture failed). */
    public synchronized void error(String reason) {
        phone.log("camera error: " + reason);
        send("on-error", "capture_not_available");                         // the watch ignores names it doesn't know
    }
    /** The photo is saved; the thumbnail goes over SAFT right after this message (thumbnailFailed on error). */
    public synchronized void pictureTaken() { send("on-picture-taken"); send("on-update-thumbnail"); }
    public synchronized void thumbnailFailed(int saftError) { send("file-transfer-failed", saftError); }
    /** The SAP link is gone: close the camera without telling the watch. */
    public synchronized void linkLost() {
        cancelTimer(false); cancelRetry(); previewing = false;
        if (open || opening) phone.closeCamera();
        open = false; opening = false;
    }

    public synchronized boolean isOpen() { return open; }
    /** The watch is using the camera, or waiting for it to open. */
    public synchronized boolean wantsCamera() { return open || opening; }
    public synchronized String watchMac() { return watchMac; }

    // ---- value parsing (lenient: other watch app versions may use other strings) ----
    /** "off"/"0" -> off, "on"/"1" -> on, "auto"/"2" -> auto; anything else: off. */
    static int flashMode(String v) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        if (s.equals("2") || s.contains("auto")) return FLASH_AUTO;
        if (s.equals("1") || s.equals("on") || s.contains("flash_on") || s.endsWith("-on") || s.endsWith("_on")) return FLASH_ON;
        return FLASH_OFF;
    }
    /** The first number in the value, in seconds ("3", "3s", "timer_10"); 0 for off / none. */
    static int seconds(String v) {
        if (v == null) return 0;
        Matcher m = Pattern.compile("(\\d+)").matcher(v);
        if (!m.find()) return 0;
        int n = Integer.parseInt(m.group(1));
        return n > 60 ? 0 : n;                                             // not a plausible timer: treat as off
    }
    /** A coordinate: already 0..1, or pixels of the 480x640 preview frame (what a Watch3's app sends). */
    static double norm(double v, int size) { return v <= 1 ? v : Math.min(1, v / size); }
    private static String field(String json, String k) {
        try { return new JSONObject(json).optString(k, null); } catch (Exception e) { return null; }
    }
    private static Double number(String json, String k) {
        try { JSONObject o = new JSONObject(json); return o.has(k) ? o.getDouble(k) : null; } catch (Exception e) { return null; }
    }
}
