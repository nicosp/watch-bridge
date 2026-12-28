import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.CameraRemote;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Camera remote protocol (docs/services/CAMERA.md) against a fake phone. */
public class CameraTests extends Checks {

    static final class Fake implements CameraRemote.Phone {
        final List<String> sent = new ArrayList<>(), calls = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        boolean locked; Runnable pending; boolean cancelled; int test;
        public int test() { return test; }
        public void log(String m) { log.add(m); }
        public void send(byte[] m) { sent.add(new String(m, StandardCharsets.UTF_8)); }
        public boolean screenLocked() { return locked; }
        public int wifiFrequencyMhz() { return 5180; }
        public void openCamera(boolean front) { calls.add("open:" + front); }
        public void closeCamera() { calls.add("close"); }
        public void takePicture() { calls.add("shoot"); }
        public void setLens(boolean front) { calls.add("lens:" + front); }
        public void setFlash(int mode) { calls.add("flash:" + mode); }
        public void setZoom(double r) { calls.add("zoom:" + r); }
        public void focus(double x, double y) { calls.add("focus:" + x + "," + y); }
        public Runnable after(long ms, Runnable r) { calls.add("after:" + ms); pending = r; return () -> cancelled = true; }
        public void unhandled(String why, byte[] m) { calls.add("unhandled:" + why); }
        String last() { return sent.get(sent.size() - 1); }
        boolean sentAny(String s) { for (String x : sent) if (x.contains(s)) return true; return false; }
    }
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test public void run() {
        Fake f = new Fake(); CameraRemote r = new CameraRemote(f);

        // launch -> frequency, screen state, open the camera
        r.onMessage(u("{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"aa:bb:cc:dd:ee:ff\"}"));
        ok("launch: on-wfd-frequency as an int", f.sent.get(0).equals("{\"msgId\":\"on-wfd-frequency\",\"value\":5180}"));
        ok("launch: screen-unlocked without a value", f.sent.get(1).equals("{\"msgId\":\"screen-unlocked\"}"));
        ok("launch: opens the back camera", f.calls.equals(List.of("open:false")));
        ok("launch: MAC stored", "aa:bb:cc:dd:ee:ff".equals(r.watchMac()));
        r.onMessage(u("{\"msgId\":\"request-camera-start\",\"value\":{\"MAC\":\"11:22:33:44:55:66\",\"closeReopenPopup\":0}}"));
        ok("start while opening: no second open", f.calls.size() == 1 && "11:22:33:44:55:66".equals(r.watchMac()));
        r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        ok("shutter before the camera is open: ignored", f.calls.size() == 1);
        int before = f.sent.size();
        r.onMessage(u("{\"msgId\":\"request-switch-to-photo\"}"));
        ok("switch to photo before the camera is open: no states yet", f.calls.size() == 1 && f.sent.size() == before);

        // camera ready -> started + states
        f.sent.clear();
        r.cameraOpened(false, 1.0, 8.0, true);
        ok("ready: on-camera-started first", f.sent.get(0).equals("{\"msgId\":\"on-camera-started\"}"));
        ok("ready: lens back", f.sentAny("{\"msgId\":\"on-set-lens-state\",\"value\":\"back\"}"));
        String range = null; for (String x : f.sent) if (x.contains("on-set-zoom-range")) range = x;
        ok("ready: zoom range as a JSON string (min, max, step)", range != null && range.contains("\"value\":\"{") && range.contains("\\\"zoomMin\\\":1")
            && range.contains("\\\"zoomMax\\\":8") && range.contains("\\\"zoomStep\\\":0.7"));
        ok("ready: af supported 1", f.sentAny("{\"msgId\":\"camera-af-supported\",\"value\":1}"));
        ok("ready: current states", f.sentAny("on-set-current-states"));
        ok("ready: on-wfd-frequency again (Samsung: after onCameraStarted)", f.last().contains("on-wfd-frequency"));
        ok("open", r.isOpen());

        // switch to photo (a Galaxy Watch3 asks after request-wfd-on, issue 27)
        f.calls.clear(); f.sent.clear();
        r.onMessage(u("{\"msgId\":\"request-switch-to-photo\"}"));
        ok("switch to photo -> current states in photo mode", f.calls.isEmpty() && f.sentAny("on-set-current-states") && f.sentAny("\\\"modeName\\\":\\\"photo\\\"")
            && !f.sentAny("on-camera-started"));

        // shutter
        f.calls.clear(); f.sent.clear();
        r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        ok("shutter -> takePicture", f.calls.equals(List.of("shoot")));
        r.captureStarted(); r.pictureTaken();
        ok("capture events in order", f.sent.equals(List.of("{\"msgId\":\"on-start-capture\"}", "{\"msgId\":\"on-picture-taken\"}", "{\"msgId\":\"on-update-thumbnail\"}")));
        r.thumbnailFailed(5);
        ok("thumbnail failure -> file-transfer-failed int", f.last().equals("{\"msgId\":\"file-transfer-failed\",\"value\":5}"));

        // timer
        f.calls.clear(); f.sent.clear();
        r.onMessage(u("{\"msgId\":\"set-timer-state\",\"value\":\"3s\"}"));
        ok("timer set -> echoed verbatim", f.last().equals("{\"msgId\":\"on-set-timer-state\",\"value\":\"3s\"}"));
        r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        ok("timer shutter -> on_timer_start + 3 s wait", f.last().equals("{\"msgId\":\"on_timer_start\"}") && f.calls.equals(List.of("after:3000")));
        r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        ok("second shutter during countdown: ignored", f.calls.size() == 1);
        f.pending.run();
        ok("countdown ends -> takePicture", f.calls.get(f.calls.size() - 1).equals("shoot"));
        r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        r.onMessage(u("{\"msgId\":\"request-cancel-timer\"}"));
        ok("cancel timer -> cancelled + on-cancel-timer", f.cancelled && f.last().equals("{\"msgId\":\"on-cancel-timer\"}"));
        r.onMessage(u("{\"msgId\":\"set-timer-state\",\"value\":\"off\"}"));
        f.calls.clear(); r.onMessage(u("{\"msgId\":\"request-take-picture\"}"));
        ok("timer off -> immediate shot", f.calls.equals(List.of("shoot")));

        // flash, zoom, lens, focus
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"set-flash-state\",\"value\":\"auto\"}"));
        ok("flash auto -> mode 2 + echo", f.calls.equals(List.of("flash:2")) && f.last().equals("{\"msgId\":\"on-set-flash-state\",\"value\":\"auto\"}"));
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"set-zoom-level\",\"value\":\"2.5\"}"));
        ok("zoom 2.5 -> set + echoed as a number", f.calls.equals(List.of("zoom:2.5")) && f.last().equals("{\"msgId\":\"on-set-zoom-level\",\"value\":2.5}"));
        r.onMessage(u("{\"msgId\":\"set-zoom-level\",\"value\":\"99\"}"));
        ok("zoom clamped to the max", f.calls.get(f.calls.size() - 1).equals("zoom:8.0"));
        r.onMessage(u("{\"msgId\":\"decrease-zoom-value\"}"));
        ok("zoom step down = range / 10", f.calls.get(f.calls.size() - 1).equals("zoom:7.3"));
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"set-lens-state\"}"));
        ok("lens: toggle to front", f.calls.equals(List.of("lens:true")));
        f.sent.clear();
        r.cameraOpened(true, 1.0, 1.0, false);
        ok("lens switched: states again, no second on-camera-started", !f.sentAny("on-camera-started") && f.sentAny("\"value\":\"front\"") && f.sentAny("{\"msgId\":\"camera-af-supported\",\"value\":0}"));
        ok("lens switched: flash re-applied", f.calls.get(f.calls.size() - 1).equals("flash:2"));
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"set-touch-focus\",\"value\":{\"touchX\":240,\"touchY\":320}}"));
        ok("touch focus in pixels -> normalised", f.calls.equals(List.of("focus:0.5,0.5")));
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"set-touch-focus\",\"value\":\"{\\\"touchX\\\":0,\\\"touchY\\\":0.3}\"}"));
        ok("touch focus needs both > 0 (Samsung)", f.calls.isEmpty());

        // unsupported and informational
        f.calls.clear();
        r.onMessage(u("{\"msgId\":\"request-start-recording\"}"));
        ok("recording -> unhandled (logged)", f.calls.size() == 1 && f.calls.get(0).contains("request-start-recording"));
        f.calls.clear(); int n = f.sent.size();
        r.onMessage(u("{\"msgId\":\"request-wfd-on\"}"));
        ok("wfd-on: no-op", f.calls.isEmpty() && f.sent.size() == n);
        r.onMessage(u("{\"msgId\":\"notify-app-version\",\"value\":{\"appVersion\":1}}"));
        ok("app version: known, not answered (as Samsung)", f.calls.isEmpty() && f.sent.size() == n);
        r.onMessage(u("not json"));
        ok("bad JSON -> unhandled", f.calls.get(0).startsWith("unhandled:camera message isn't JSON"));

        // second launch while open: states again, no reopen
        f.calls.clear(); f.sent.clear(); f.locked = true;
        r.onMessage(u("{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"aa:bb:cc:dd:ee:ff\"}"));
        ok("relaunch while open: screen-locked + on-camera-started, no open", f.calls.isEmpty() && f.sentAny("screen-locked") && f.sentAny("on-camera-started"));

        // terminate
        f.calls.clear(); f.sent.clear();
        r.onMessage(u("{\"msgId\":\"request-camera-terminate\"}"));
        ok("terminate -> close", f.calls.equals(List.of("close")));
        r.cameraClosed();
        ok("closed -> on-camera-terminated once", f.sent.equals(List.of("{\"msgId\":\"on-camera-terminated\"}")) && !r.isOpen());
        r.cameraClosed();
        ok("closed twice: nothing more", f.sent.size() == 1);

        // failure and link loss
        f.calls.clear(); f.sent.clear(); f.locked = false;
        r.onMessage(u("{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"x\"}"));
        r.cameraFailed("no-permission");
        ok("failure -> on-error + on-camera-terminated", f.sentAny("{\"msgId\":\"on-error\",\"value\":\"no-permission\"}") && f.last().equals("{\"msgId\":\"on-camera-terminated\"}"));
        r.onMessage(u("{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"x\"}"));
        r.cameraOpened(false, 1, 4, true);
        f.calls.clear(); n = f.sent.size();
        r.linkLost();
        ok("link lost -> close, nothing sent", f.calls.equals(List.of("close")) && f.sent.size() == n && !r.isOpen());

        testAnswers();

        // value parsing
        CameraRemoteAccess.check();

    }

    /** Developer options: the camera remote test (issue 27). */
    private static void testAnswers() {
        String launch = "{\"msgId\":\"notify-camera-controller-app-launched\",\"value\":\"aa:bb:cc:dd:ee:ff\"}",
            wfd = "{\"msgId\":\"request-wfd-on\"}", version = "{\"msgId\":\"notify-app-version\",\"value\":{\"appVersion\":1}}",
            ready = "{\"msgId\":\"on-presentation-initialized\"}";
        Fake f = new Fake(); CameraRemote r = new CameraRemote(f);
        f.test = CameraRemote.TEST_PREVIEW_READY;
        r.onMessage(u(version));
        ok("preview test only: app version not sent back", f.sent.isEmpty());
        r.onMessage(u(launch)); r.onMessage(u(wfd));
        ok("preview asked before the camera is open: not yet ready", !f.sentAny("on-presentation-initialized"));
        r.cameraOpened(false, 1, 8, true);
        int n = f.sent.size();
        ok("camera open -> preview size, then ready, after the states", f.last().equals(ready) && f.sent.get(n - 2).contains("on-set-preview-state")
            && f.sent.get(n - 2).contains("\\\"previewWidth\\\":480") && f.sent.get(n - 3).contains("on-wfd-frequency"));
        r.onMessage(u(wfd));
        ok("preview asked while open -> ready at once", f.sent.size() == n + 2 && f.last().equals(ready));
        ok("the test logs both directions, never the watch's MAC", f.log.contains("camera test: from the watch: request-wfd-on")
            && f.log.contains("camera test: to the watch: on-presentation-initialized") && !f.log.toString().contains("aa:bb"));
        r.cameraClosed(); r.onMessage(u(launch)); r.onMessage(u(wfd)); r.linkLost();
        f.sent.clear(); r.onMessage(u(launch)); r.cameraOpened(false, 1, 8, true);
        ok("a request from an earlier session is forgotten", !f.sentAny("on-presentation-initialized"));

        f = new Fake(); r = new CameraRemote(f); f.test = CameraRemote.TEST_APP_VERSION;
        r.onMessage(u(version));
        ok("version test: sent back", f.sent.size() == 1 && f.last().contains("notify-app-version") && f.last().contains("appVersion"));
        r.onMessage(u(launch)); r.cameraOpened(false, 1, 8, true); r.onMessage(u(wfd));
        ok("version test only: no preview answer", !f.sentAny("on-presentation-initialized"));

        f = new Fake(); r = new CameraRemote(f);
        r.onMessage(u(launch)); r.cameraOpened(false, 1, 8, true); r.onMessage(u(wfd)); r.onMessage(u(version));
        ok("test off: neither, and no test log", !f.sentAny("on-presentation-initialized") && !f.sentAny("notify-app-version") && !f.log.toString().contains("camera test"));
    }

    /** The package-private parsers, through reflection (the test is in the default package). */
    static final class CameraRemoteAccess {
        static void check() {
            try {
                Method flash = CameraRemote.class.getDeclaredMethod("flashMode", String.class),
                    secs = CameraRemote.class.getDeclaredMethod("seconds", String.class);
                flash.setAccessible(true); secs.setAccessible(true);
                ok("flash: on / 1 / flash_on", (int) flash.invoke(null, "on") == 1 && (int) flash.invoke(null, "1") == 1 && (int) flash.invoke(null, "FLASH_ON") == 1);
                ok("flash: auto / 2", (int) flash.invoke(null, "auto") == 2 && (int) flash.invoke(null, "2") == 2);
                ok("flash: off / unknown -> off", (int) flash.invoke(null, "off") == 0 && (int) flash.invoke(null, "whatever") == 0 && (int) flash.invoke(null, (Object) null) == 0);
                ok("timer: 3 / 10s / timer_5 / off", (int) secs.invoke(null, "3") == 3 && (int) secs.invoke(null, "10s") == 10 && (int) secs.invoke(null, "timer_5") == 5 && (int) secs.invoke(null, "off") == 0);
                ok("timer: implausible -> off", (int) secs.invoke(null, "3000") == 0);
            } catch (Exception e) { ok("parsers reachable: " + e, false); }
        }
    }
}
