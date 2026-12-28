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
 * zoom steps, and the replies the watch expects. Not supported (logged): the live preview on the
 * watch (a Samsung-only Wi-Fi Display session), video recording and burst shots.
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
        void unhandled(String reason, byte[] message);
        /** TEST_* bits: answers Samsung's plugin or camera app may give and we normally don't (issue 27). */
        default int test() { return 0; }
        default void log(String m) {}
    }

    public static final int FLASH_OFF = 0, FLASH_ON = 1, FLASH_AUTO = 2;

    /** Test: after request-wfd-on, say the preview is there (on-set-preview-state, on-presentation-initialized). */
    public static final int TEST_PREVIEW_READY = 1;
    /** Test: send notify-app-version back. */
    public static final int TEST_APP_VERSION = 2;

    private final Phone phone;
    // camera state, as the watch last saw it
    private boolean open, opening, front;
    private double zoom = 1, zoomMin = 1, zoomMax = 1;
    private boolean afSupported = true;
    /** The watch's own strings for flash and timer, echoed back verbatim (their vocabulary is UNKNOWN). */
    private String flashValue, timerValue;
    private int timerSeconds;
    private Runnable timerCancel;
    private String watchMac;
    /** TEST_PREVIEW_READY: the watch asked for the preview before the camera was open. */
    private boolean previewAsked;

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
        if (phone.test() != 0) phone.log("camera test: to the watch: " + id + (v == null ? "" : " " + v));
        phone.send(msg(id, v));
    }

    // ---- from the watch ----
    public synchronized void onMessage(byte[] payload) {
        String id, value;
        try {
            JSONObject o = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            id = o.getString("msgId"); value = o.optString("value");      // optString: a nested object becomes its JSON text
        } catch (Exception e) { phone.unhandled("camera message isn't JSON with a msgId: " + e.getMessage(), payload); return; }
        if (phone.test() != 0) phone.log("camera test: from the watch: " + id);   // no value: it can be the watch's MAC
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
                try { zoomTo(Double.parseDouble(value)); } catch (NumberFormatException e) { phone.unhandled("zoom level " + value, payload); }
                break;
            case "increase-zoom-value": zoomTo(zoom + zoomStep()); break;
            case "decrease-zoom-value": zoomTo(zoom - zoomStep()); break;
            case "set-touch-focus": {
                Double x = number(value, "touchX"), y = number(value, "touchY");
                if (open && x != null && y != null && x > 0 && y > 0) phone.focus(norm(x, 480), norm(y, 640));
                break;
            }
            case "request-current-states":
            case "request-switch-to-photo":                                 // photo is our only mode: confirm it (modeName)
                if (open) states(); break;
            case "request-wfd-on":                                          // no Wi-Fi Display here: no preview on the watch
                phone.log("camera: " + id);
                if ((phone.test() & TEST_PREVIEW_READY) == 0) break;
                if (open) previewReady(); else previewAsked = true;
                break;
            case "notify-app-version":                                      // {"appVersion":1}; Samsung's plugin doesn't know it and doesn't answer
                phone.log("camera: " + id + " " + value);
                if ((phone.test() & TEST_APP_VERSION) != 0) send(id, value);
                break;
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
        send("on-set-zoom-level", zoom);
    }

    /** Everything the watch's UI shows, after the camera opens or changes lens. */
    private void started() {
        send("on-camera-started");
        states();
    }
    private void states() {
        send("on-set-lens-state", front ? "front" : "back");
        send("on-set-zoom-range", rangeJson());
        send("on-set-zoom-level", zoom);
        if (flashValue != null) send("on-set-flash-state", flashValue);
        if (timerValue != null) send("on-set-timer-state", timerValue);
        try {                                                              // key names from Samsung's plugin; values partly INFERRED
            JSONObject s = new JSONObject().put("lensState", front ? "front" : "back").put("zoomLevel", zoom)
                .put("zoomMin", zoomMin).put("zoomMax", zoomMax).put("zoomStep", zoomStep()).put("modeName", "photo");
            if (flashValue != null) s.put("flashState", flashValue);
            if (timerValue != null) s.put("timerState", timerValue);
            send("on-set-current-states", s.toString());                   // a JSON string, as Samsung relays it
        } catch (Exception e) { throw new IllegalStateException(e); }
        send("camera-af-supported", afSupported ? 1 : 0);
    }
    /** Test only: what Samsung Camera reports once it draws on the watch's Wi-Fi display, 480x640. There is no such display here. */
    private void previewReady() {
        previewAsked = false;
        send("on-set-preview-state", "{\"previewWidth\":480,\"previewHeight\":640}");
        send("on-presentation-initialized");
    }
    private String rangeJson() {
        try { return new JSONObject().put("zoomMin", zoomMin).put("zoomMax", zoomMax).put("zoomStep", zoomStep()).toString(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    // ---- from the camera screen ----
    /** The camera is open (also after a lens switch). */
    public synchronized void cameraOpened(boolean front, double zoomMin, double zoomMax, boolean afSupported) {
        boolean first = !open;
        this.front = front; this.zoomMin = zoomMin; this.zoomMax = Math.max(zoomMin, zoomMax); this.afSupported = afSupported;
        zoom = Math.max(this.zoomMin, Math.min(this.zoomMax, 1));
        open = true; opening = false;
        if (flashValue != null) phone.setFlash(flashMode(flashValue));
        if (first) { started(); send("on-wfd-frequency", phone.wifiFrequencyMhz()); if (previewAsked) previewReady(); }
        else states();
    }
    /** The camera couldn't open (no permission, in use, ...). */
    public synchronized void cameraFailed(String reason) {
        opening = false; previewAsked = false;
        phone.log("camera failed: " + reason);
        send("on-error", reason);
        if (open) cameraClosed(); else send("on-camera-terminated");
    }
    /** The camera screen closed (by the watch, the user, or the link). */
    public synchronized void cameraClosed() {
        cancelTimer(false);
        boolean was = open || opening;
        open = false; opening = false; previewAsked = false;
        if (was) send("on-camera-terminated");
    }
    public synchronized void captureStarted() { send("on-start-capture"); }
    /** Something went wrong but the camera stays open (e.g. one capture failed). */
    public synchronized void error(String reason) { send("on-error", reason); }
    /** The photo is saved; the thumbnail goes over SAFT right after this message (thumbnailFailed on error). */
    public synchronized void pictureTaken() { send("on-picture-taken"); send("on-update-thumbnail"); }
    public synchronized void thumbnailFailed(int saftError) { send("file-transfer-failed", saftError); }
    /** The SAP link is gone: close the camera without telling the watch. */
    public synchronized void linkLost() {
        cancelTimer(false);
        if (open || opening) phone.closeCamera();
        open = false; opening = false; previewAsked = false;
    }

    public synchronized boolean isOpen() { return open; }
    public synchronized String watchMac() { return watchMac; }

    // ---- value parsing (the watch's vocabularies are UNKNOWN: be lenient) ----
    /** "off"/"0" -> off, "on"/"1" -> on, "auto"/"2" -> auto; anything else: off. */
    static int flashMode(String v) {
        String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        if (s.equals("1") || s.equals("on") || s.contains("flash_on") || s.endsWith("-on") || s.endsWith("_on")) return FLASH_ON;
        if (s.equals("2") || s.contains("auto")) return FLASH_AUTO;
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
    /** A coordinate: already 0..1, or pixels of the watch's 480x640 preview frame (UNKNOWN which). */
    static double norm(double v, int size) { return v <= 1 ? v : Math.min(1, v / size); }
    private static String field(String json, String k) {
        try { return new JSONObject(json).optString(k, null); } catch (Exception e) { return null; }
    }
    private static Double number(String json, String k) {
        try { JSONObject o = new JSONObject(json); return o.has(k) ? o.getDouble(k) : null; } catch (Exception e) { return null; }
    }
}
