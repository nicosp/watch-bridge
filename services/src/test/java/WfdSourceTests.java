import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.WfdSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The Wi-Fi Display handshake against a scripted watch. */
public class WfdSourceTests extends Checks {
    private static String msg(String first, String headers, String body) {
        return first + "\r\n" + headers + (body.isEmpty() ? "" : "Content-Length: " + body.length() + "\r\n") + "\r\n" + body;
    }
    private static String run(String fromWatch, List<Integer> play) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new WfdSource(new ByteArrayInputStream(fromWatch.getBytes(StandardCharsets.US_ASCII)), out, "192.168.49.1", 15550, s -> {}, play::add).run();
        return out.toString("US-ASCII");
    }

    @Test public void handshake() throws Exception {
        List<Integer> play = new ArrayList<>();
        String ok = "RTSP/1.0 200 OK";
        String s = run(msg(ok, "CSeq: 1\r\nPublic: org.wfa.wfd1.0\r\n", "")
            + msg("OPTIONS * RTSP/1.0", "CSeq: 7\r\nRequire: org.wfa.wfd1.0\r\n", "")
            + msg(ok, "CSeq: 2\r\n", "wfd_video_formats: 20 00 01 02 00000001 00000000 00000000 00 0000 0000 00 none none\r\nwfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play\r\n")
            + msg(ok, "CSeq: 3\r\n", "") + msg(ok, "CSeq: 4\r\n", "")
            + msg("SETUP rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0", "cseq: 8\r\nTransport: RTP/AVP/UDP;unicast;client_port=19002-19003\r\n", "")
            + msg("PLAY rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0", "CSeq: 9\r\n", "")
            + msg("TEARDOWN rtsp://192.168.49.1/wfd1.0/streamid=0 RTSP/1.0", "CSeq: 10\r\n", ""), play);
        int m1 = s.indexOf("OPTIONS *"), m3 = s.indexOf("GET_PARAMETER rtsp"), m4 = s.indexOf("wfd_presentation_URL"), m5 = s.indexOf("wfd_trigger_method: SETUP");
        ok("M1, M3, M4, M5 in order", m1 == 0 && m3 > m1 && m4 > m3 && m5 > m4);
        ok("formats asked for once", s.indexOf("GET_PARAMETER rtsp", m3 + 1) < 0);
        ok("M2 answered with its own number", s.contains("CSeq: 7\r\nPublic: org.wfa.wfd1.0"));
        ok("640x480 at the watch's level", s.contains("wfd_video_formats: 00 00 01 02 00000001 00000000"));
        ok("our address, the watch's port", s.contains("rtsp://192.168.49.1/wfd1.0/streamid=0 none") && s.contains("unicast 19000 0 mode=play"));
        ok("SETUP: the port named there wins; header names in any case", s.contains("CSeq: 8\r\nSession: ") && s.contains("client_port=19002;server_port=15550"));
        ok("PLAY reported with the port", play.equals(List.of(19002)));
        ok("teardown answered", s.contains("CSeq: 10\r\n"));
    }
    @Test public void optimized() throws Exception {
        List<Integer> play = new ArrayList<>(); int[] keys = { 0 };
        String in = msg("RTSP/1.0 200 OK", "CSeq: 1\r\n", "")
            + msg("SETUP rtsp://192.168.49.1:7236/wfd1.0/streamid=0 RTSP/1.0", "CSeq: 1\r\nTransport: RTP/AVP/UDP;unicast;client_port=19006-19007\r\n", "")
            + msg("PLAY rtsp://192.168.49.1:7236/wfd1.0/streamid=0 RTSP/1.0", "CSeq: 2\r\n", "")
            + msg("SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "CSeq: 3\r\n", "wfd_idr_request\r\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WfdSource[] w = new WfdSource[1];
        w[0] = new WfdSource(new ByteArrayInputStream(in.getBytes(StandardCharsets.US_ASCII)), out, "192.168.49.1", 15550, s -> {}, new WfdSource.Listener() {
            @Override public void play(int port) { play.add(port); try { w[0].keepAlive(); } catch (java.io.IOException e) { throw new IllegalStateException(e); } }
            @Override public void keyFrame() { keys[0]++; }
        });
        w[0].run();
        ok("as a Watch3 does it: SETUP right after M1", play.equals(List.of(19006)));
        ok("key frame request", keys[0] == 1);
        ok("keep-alive names the session", out.toString("US-ASCII").contains("CSeq: 2\r\nSession: 57426272\r\n"));
    }
    @Test public void refusals() throws Exception {
        List<Integer> play = new ArrayList<>();
        ok("a refusal ends it", !run(msg("RTSP/1.0 404 Not Found", "CSeq: 1\r\n", ""), play).contains("GET_PARAMETER") && play.isEmpty());
        ok("closed at once: no error", run("", play).startsWith("OPTIONS *"));
        for (String bad : new String[] { "-1", "x", "99999999" }) {
            boolean threw = false;
            try { run("RTSP/1.0 200 OK\r\nContent-Length: " + bad + "\r\n\r\n", play); } catch (java.io.IOException e) { threw = true; }
            ok("bad length " + bad, threw);
        }
    }
}
