package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * The phone's (source) side of a Wi-Fi Display session's RTSP handshake, M1 to M7 of the Miracast
 * specification: for the camera remote's live preview. The watch connects to port 7236 and is the
 * RTSP client for SETUP and PLAY; the phone asks for its formats and picks one. The Watch3's camera
 * app skips that (its "connection optimization"): after M1 it goes straight to SETUP.
 */
public final class WfdSource {
    public static final int PORT = 7236;
    private static final int MAX_LINE = 4096, MAX_BODY = 65536, KEEP_ALIVE = 16;
    private static final String CR = "\r\n", SESSION = "57426272";

    /** The handshake is done: the watch wants RTP (MPEG-TS) on this UDP port. */
    public interface Listener {
        void play(int rtpPort);
        /** The watch lost its picture and wants a key frame. */
        default void keyFrame() {}
    }

    private final InputStream in;
    private final OutputStream out;
    private final String localIp;
    private final int serverPort;
    private final Consumer<String> log;
    private final Listener listener;
    private int cseq, rtpPort;
    /** The request we wait on: 1 OPTIONS, 3 formats, 4 our choice, 5 "send SETUP"; 0 none. */
    private int waiting;
    private boolean m1Done, m2Done, asked;

    public WfdSource(InputStream in, OutputStream out, String localIp, int serverPort, Consumer<String> log, Listener listener) {
        this.in = in; this.out = out; this.localIp = localIp; this.serverPort = serverPort; this.log = log; this.listener = listener;
    }

    /** Runs the session until the watch tears it down or the socket closes. */
    public void run() throws IOException {
        request(1, "OPTIONS * RTSP/1.0", "Require: org.wfa.wfd1.0" + CR, "");
        while (true) {
            String first = line();
            if (first == null) { log.accept("the watch closed the video connection"); return; }
            if (first.isEmpty()) continue;
            Map<String, String> h = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (String l; (l = line()) != null && !l.isEmpty(); ) {
                if (h.size() >= 64) throw new IOException("too many headers");
                int c = l.indexOf(':'); if (c > 0) h.put(l.substring(0, c).trim(), l.substring(c + 1).trim());
            }
            String body = body(h.get("Content-Length"));
            log.accept("from the watch: " + first + (h.isEmpty() ? "" : " " + h) + (body.isEmpty() ? "" : " | " + body.trim().replaceAll("\\s*\\r?\\n", " ; ")));
            if (first.startsWith("RTSP/")) { if (!answered(first, body)) return; }
            else if (!asked(first, h, body)) return;
        }
    }

    private boolean answered(String first, String body) throws IOException {
        int was; synchronized (this) { was = waiting; waiting = 0; }
        String[] p = first.split(" ");
        if (was == KEEP_ALIVE) return true;
        if (p.length < 2 || !p[1].equals("200")) { log.accept("the watch refused step M" + was + ": " + first); return false; }
        if (was == 1) { m1Done = true; askFormats(); }
        else if (was == 3) request(4, "SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "",
            "wfd_video_formats: " + pickVideo(body) + CR
            + "wfd_presentation_URL: rtsp://" + localIp + "/wfd1.0/streamid=0 none" + CR
            + "wfd_client_rtp_ports: RTP/AVP/UDP;unicast " + (rtpPort = rtpPort(body)) + " 0 mode=play" + CR);
        else if (was == 4) request(5, "SET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "", "wfd_trigger_method: SETUP" + CR);
        return true;
    }
    private boolean asked(String first, Map<String, String> h, String body) throws IOException {
        String method = first.split(" ")[0];
        switch (method) {
            case "OPTIONS":
                reply(h, "Public: org.wfa.wfd1.0, SETUP, TEARDOWN, PLAY, PAUSE, GET_PARAMETER, SET_PARAMETER" + CR);
                m2Done = true; askFormats(); return true;
            case "SETUP": {
                String t = h.getOrDefault("Transport", "");
                int port = after(t, "client_port="); if (port > 0) rtpPort = port;
                reply(h, "Session: " + SESSION + ";timeout=60" + CR + "Transport: RTP/AVP/UDP;unicast;client_port=" + rtpPort + ";server_port=" + serverPort + CR);
                return true;
            }
            case "PLAY": reply(h, "Session: " + SESSION + CR + "Range: npt=now-" + CR); listener.play(rtpPort); return true;
            case "TEARDOWN": reply(h, ""); return false;
            default:                                                         // PAUSE, SET_PARAMETER, GET_PARAMETER
                reply(h, "");
                if (body.contains("wfd_idr_request")) listener.keyFrame();
                return true;
        }
    }
    /** M3, once both sides have exchanged OPTIONS (M1, M2). */
    private void askFormats() throws IOException {
        if (!m1Done || !m2Done || asked) return;
        asked = true;
        request(3, "GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "",
            "wfd_video_formats" + CR + "wfd_audio_codecs" + CR + "wfd_client_rtp_ports" + CR + "wfd_content_protection" + CR);
    }

    /** 640x480 at 60 (the format every sink has), baseline profile, at the watch's own level. */
    static String pickVideo(String body) {
        String level = "01";
        for (String l : body.split("\\r?\\n")) if (l.toLowerCase(Locale.ROOT).startsWith("wfd_video_formats:")) {
            String[] p = l.substring(l.indexOf(':') + 1).trim().split("\\s+");
            if (p.length > 3 && p[3].matches("[0-9a-fA-F]{2}")) level = p[3];
        }
        return "00 00 01 " + level + " 00000001 00000000 00000000 00 0000 0000 00 none none";
    }
    /** From "wfd_client_rtp_ports: RTP/AVP/UDP;unicast 19000 0 mode=play"; 0 if missing. */
    static int rtpPort(String body) { return after(body, "unicast "); }
    private static int after(String s, String key) {
        int i = s.indexOf(key); if (i < 0) return 0;
        int n = 0;
        for (i += key.length(); i < s.length() && Character.isDigit(s.charAt(i)); i++) { n = n * 10 + s.charAt(i) - '0'; if (n > 65535) return 0; }
        return n;
    }

    /** M16: the watch ends a session that is silent for the timeout given in SETUP. Any thread, after play(). */
    public void keepAlive() throws IOException { request(KEEP_ALIVE, "GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0", "Session: " + SESSION + CR, ""); }

    private synchronized void request(int step, String first, String headers, String body) throws IOException {
        waiting = step;
        write(first + CR + "CSeq: " + ++cseq + CR + headers, body);
    }
    private void reply(Map<String, String> h, String headers) throws IOException {
        write("RTSP/1.0 200 OK" + CR + "CSeq: " + h.getOrDefault("CSeq", "0") + CR + headers, "");
    }
    private synchronized void write(String head, String body) throws IOException {
        log.accept("to the watch: " + (head + body).trim().replaceAll("\\s*\\r?\\n", " ; "));
        String b = body.isEmpty() ? CR : "Content-Type: text/parameters" + CR + "Content-Length: " + body.length() + CR + CR + body;
        out.write((head + b).getBytes(StandardCharsets.US_ASCII)); out.flush();
    }
    /** One line without its CR LF, or null at the end of the stream. */
    private String line() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0) return null;
            if (b.size() >= MAX_LINE) throw new IOException("line too long");
            if (c != '\r') b.write(c);
        }
        return new String(b.toByteArray(), StandardCharsets.US_ASCII);
    }
    private String body(String length) throws IOException {
        if (length == null) return "";
        int n;
        try { n = Integer.parseInt(length); } catch (NumberFormatException e) { throw new IOException("bad Content-Length"); }
        if (n < 0 || n > MAX_BODY) throw new IOException("bad Content-Length");
        byte[] b = new byte[n];
        for (int at = 0, r; at < n; at += r) if ((r = in.read(b, at, n - at)) < 0) throw new EOFException();
        return new String(b, StandardCharsets.US_ASCII);
    }
}
