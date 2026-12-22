import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.WebProxy;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class WebProxyTests extends Checks {
    static byte[] req(int tid, String s) { byte[] p = s.getBytes(StandardCharsets.ISO_8859_1); byte[] f = WebProxy.frame(1, tid, p, 0, p.length); f[2] = 1; return f; }
    static byte[] close(int tid) { byte[] f = WebProxy.fin(tid); return f; }

    /** A server that only redirects plain HTTP: asked over HTTPS instead (HTTPS_ONLY), and only such a server. */
    @Test public void httpsOnlyServers() throws Exception {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); int port = ss.getLocalPort();
        BlockingQueue<String> seen = new LinkedBlockingQueue<>();
        Thread srv = new Thread(() -> { while (true) try (Socket s = ss.accept()) {
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1)); seen.add(r.readLine());
            String l; while ((l = r.readLine()) != null && !l.isEmpty()) { }
            s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nterms".getBytes());
        } catch (Exception e) { return; } }); srv.setDaemon(true); srv.start();
        BlockingQueue<byte[]> outQ = new LinkedBlockingQueue<>(); List<String> tls = Collections.synchronizedList(new ArrayList<>()), asked = Collections.synchronizedList(new ArrayList<>());
        WebProxy wp = new WebProxy(outQ::add, (a, p) -> { asked.add(String.valueOf(p)); return p == port; }, s -> {});
        wp.httpsOnly = Set.of("127.0.0.1"); wp.httpsPort = port; wp.tls = (s, host, p) -> { tls.add(host + ":" + p); return s; };

        wp.onMessage(req(5, "GET http://127.0.0.1/terms?v=1 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
        byte[] m = outQ.poll(3, TimeUnit.SECONDS);
        ok("the answer, as if asked there", m != null && m[2] == 2 && m[3] == 5 && new String(m, 8, m.length - 8).endsWith("terms"));
        ok("the same request", "GET /terms?v=1 HTTP/1.1".equals(seen.poll(3, TimeUnit.SECONDS)));
        ok("over TLS, checked for that host", tls.equals(List.of("127.0.0.1:" + port))); ok("the address was checked for the HTTPS port: " + asked, asked.equals(List.of(String.valueOf(port))));

        wp.onMessage(req(6, "GET http://localhost/x HTTP/1.1\r\nHost: localhost\r\n\r\n")); wp.onMessage(req(7, "GET http://127.0.0.1:" + port + "/x HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
        wp.onMessage(req(8, "CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n")); Thread.sleep(500);
        ok("not another host, another port or a CONNECT", tls.size() == 1);

        wp.tls = (s, host, p) -> { throw new IOException("certificate"); }; outQ.clear(); seen.clear();
        wp.onMessage(req(9, "GET http://127.0.0.1/terms HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
        byte[] f = null; for (int i = 0; i < 10 && (f = outQ.poll(3, TimeUnit.SECONDS)) != null && f[3] != 9; i++) { }
        ok("a bad certificate: closed, nothing sent", f != null && f[2] == 4 && f[3] == 9);
        for (String h : WebProxy.HTTPS_ONLY) ok(h + " is lower case", h.equals(h.toLowerCase(Locale.ROOT)));
        wp.closeAll(); ss.close();
    }

    @Test public void run() throws Exception {
        // a local "internet" server: answers HTTP and echoes raw bytes after a CONNECT
        // 127.0.0.1, not getLoopbackAddress(): on Android that is ::1, and the proxy connects to 127.0.0.1.
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); int port = ss.getLocalPort();
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        Thread srv = new Thread(() -> { while (true) try {
            Socket s = ss.accept(); new Thread(() -> { try {
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
                String first = r.readLine(); seen.add(first);
                if (first.startsWith("GET")) { String l; StringBuilder h = new StringBuilder(); while ((l = r.readLine()) != null && !l.isEmpty()) h.append(l).append('\n'); seen.add(h.toString());
                    String body = "hello watch"; s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body).getBytes()); s.close(); }
                else { OutputStream o = s.getOutputStream(); o.write(("ECHO:" + first + "\n").getBytes()); o.flush(); String l; while ((l = r.readLine()) != null) { o.write(("ECHO:" + l + "\n").getBytes()); o.flush(); } }
            } catch (Exception ignored) {} }).start();
        } catch (Exception e) { return; } }); srv.setDaemon(true); srv.start();

        BlockingQueue<byte[]> outQ = new LinkedBlockingQueue<>();
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        WebProxy.Policy testPolicy = (ad, p) -> p == port;             // tests may reach loopback; ports still enforced
        WebProxy wp = new WebProxy(outQ::add, testPolicy, logs::add);

        // ---- framing / parsing
        byte[] f = WebProxy.frame(2, 200, "ab".getBytes(), 0, 2);
        ok("frame header big-endian, sub 1, tid as u8", f[0] == 1 && f[1] == 1 && f[2] == 2 && (f[3] & 0xFF) == 200 && f[4] == 0 && f[7] == 2 && f[8] == 'a');
        ok("fin = type 4 payload 0x01", Arrays.equals(WebProxy.fin(7), new byte[]{ 1, 1, 4, 7, 0, 0, 0, 1, 1 }));
        WebProxy.RequestLine rl = WebProxy.parseRequestLine("CONNECT api.example.com:443 HTTP/1.1\r\nHost: x\r\n\r\n".getBytes());
        ok("CONNECT parsed", rl != null && rl.connect && rl.host.equals("api.example.com") && rl.port == 443);
        rl = WebProxy.parseRequestLine("GET http://example.com/a/b?c=1 HTTP/1.1\r\nHost: example.com\r\n\r\n".getBytes());
        ok("absolute GET parsed, default port 80", rl != null && !rl.connect && rl.port == 80 && rl.path.equals("/a/b?c=1"));
        ok("rewrite to origin-form, headers verbatim", new String(WebProxy.rewrite("GET http://example.com/a/b?c=1 HTTP/1.1\r\nHost: example.com\r\n\r\n".getBytes(), rl)).equals("GET /a/b?c=1 HTTP/1.1\r\nHost: example.com\r\n\r\n"));
        ok("origin-form request rejected (watch always sends absolute)", WebProxy.parseRequestLine("GET /x HTTP/1.1\r\n".getBytes()) == null);
        ok("unknown method rejected", WebProxy.parseRequestLine("BREW http://x/ HTTP/1.1\r\n".getBytes()) == null);
        ok("CONNECT without port rejected", WebProxy.parseRequestLine("CONNECT x HTTP/1.1\r\n".getBytes()) == null);

        // ---- security policy
        WebProxy.Policy pub = WebProxy.publicOnly();
        String[] bad = { "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1", "::1", "fe80::1", "fd00::1", "::ffff:192.168.1.1" };
        boolean allBad = true; for (String s : bad) allBad &= !pub.allowed(InetAddress.getByName(s), 443);
        ok("local/private/LAN/CGNAT/link-local/multicast/IPv6-local blocked", allBad);
        ok("public address on 443 allowed", pub.allowed(InetAddress.getByName("93.184.216.34"), 443) && pub.allowed(InetAddress.getByName("2606:2800:220:1::1"), 80));
        ok("public address on other port blocked by default", !pub.allowed(InetAddress.getByName("93.184.216.34"), 22));

        // ---- plain HTTP through the proxy
        wp.onMessage(req(5, "GET http://127.0.0.1:" + port + "/page?x=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nProxy-Connection: keep-alive\r\n\r\n"));
        StringBuilder body = new StringBuilder(); boolean gotFin = false;
        for (int i = 0; i < 20 && !gotFin; i++) { byte[] m = outQ.poll(2, TimeUnit.SECONDS); if (m == null) break;
            if (m[2] == 4) gotFin = (m[3] == 5); else body.append(new String(m, 8, m.length - 8, StandardCharsets.ISO_8859_1)); }
        ok("server saw origin-form request line", seen.contains("GET /page?x=1 HTTP/1.1"));
        ok("response relayed as type-2 data, then FIN on upstream close", body.toString().endsWith("hello watch") && body.toString().startsWith("HTTP/1.1 200 OK") && gotFin);
        ok("headers forwarded verbatim", seen.stream().anyMatch(s -> s.contains("Proxy-Connection: keep-alive")));

        // ---- CONNECT tunnel
        wp.onMessage(req(9, "CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"));
        byte[] est = outQ.poll(3, TimeUnit.SECONDS);
        ok("CONNECT -> synthetic 200 established", est != null && est[2] == 2 && est[3] == 9 && new String(est, 8, est.length - 8).equals(WebProxy.ESTABLISHED));
        wp.onMessage(req(9, "tls-bytes-1\n"));
        StringBuilder echo = new StringBuilder();
        for (int i = 0; i < 10 && !echo.toString().contains("ECHO:tls-bytes-1"); i++) { byte[] m = outQ.poll(2, TimeUnit.SECONDS); if (m == null) break; echo.append(new String(m, 8, m.length - 8)); }
        ok("tunnel: first upstream bytes are the watch's data (CONNECT itself dropped)", echo.toString().startsWith("ECHO:tls-bytes-1"));
        ok("one tunnel active", wp.active() == 1);
        wp.onMessage(close(9));
        Thread.sleep(300);
        byte[] after = outQ.poll(500, TimeUnit.MILLISECONDS);
        ok("watch close: socket closed, NO fin back", wp.active() == 0 && (after == null || after[2] != 4));

        // ---- errors
        outQ.clear();
        wp.onMessage(req(11, "CONNECT 127.0.0.1:" + (port == 65535 ? 1 : port + 1) + " HTTP/1.1\r\n\r\n"));
        byte[] m = outQ.poll(3, TimeUnit.SECONDS);
        ok("blocked destination -> FIN", m != null && Arrays.equals(m, WebProxy.fin(11)) && logs.stream().anyMatch(s -> s.contains("blocked")));
        wp.onMessage(req(12, "TRACE http://127.0.0.1:" + port + "/ HTTP/1.1\r\n\r\n"));
        ok("TRACE refused -> FIN", Arrays.equals(outQ.poll(2, TimeUnit.SECONDS), WebProxy.fin(12)));
        wp.onMessage(req(13, "garbage\r\n"));
        ok("bad request -> FIN", Arrays.equals(outQ.poll(2, TimeUnit.SECONDS), WebProxy.fin(13)));
        wp.onMessage(new byte[]{ 1, 1, 1 });
        ok("short frame ignored", outQ.poll(300, TimeUnit.MILLISECONDS) == null);
        byte[] odd = req(14, "x"); odd[2] = 3; wp.onMessage(odd);
        ok("unknown type -> FIN", Arrays.equals(outQ.poll(2, TimeUnit.SECONDS), WebProxy.fin(14)));
        wp.onMessage(req(15, "CONNECT com.samsung.accessory.sawebproxy:443 HTTP/1.1\r\n\r\n"));
        ok("special host: nothing opened, nothing sent", outQ.poll(500, TimeUnit.MILLISECONDS) == null && wp.active() == 1);
        wp.onMessage(close(15)); ok("special host closed by watch", wp.active() == 0);
        wp.maxConnections = 1;
        wp.onMessage(req(20, "CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n")); outQ.poll(2, TimeUnit.SECONDS);
        wp.onMessage(req(21, "CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n"));
        ok("connection cap -> FIN", Arrays.equals(outQ.poll(2, TimeUnit.SECONDS), WebProxy.fin(21)));
        wp.closeAll(); ok("closeAll", wp.active() == 0);

        // ---- review regressions
        WebProxy.RequestLine v6 = WebProxy.parseRequestLine("CONNECT [2001:db8::1]:443 HTTP/1.1\r\n\r\n".getBytes());
        ok("CONNECT [v6]:443 parsed", v6 != null && v6.host.equals("2001:db8::1") && v6.port == 443);
        ok("bare IPv6 CONNECT rejected", WebProxy.parseRequestLine("CONNECT 2001:db8::1:443 HTTP/1.1\r\n".getBytes()) == null);
        BlockingQueue<byte[]> q2 = new LinkedBlockingQueue<>(); WebProxy wp2 = new WebProxy(q2::add, testPolicy, logs::add); wp2.maxQueuedBytes = 1000;
        wp2.onMessage(req(30, "CONNECT com.samsung.accessory.sawebproxy:443 HTTP/1.1\r\n\r\n"));   // never connects
        byte[] blob = new byte[600]; wp2.onMessage(req(30, new String(blob, StandardCharsets.ISO_8859_1))); wp2.onMessage(req(30, new String(blob, StandardCharsets.ISO_8859_1)));
        ok("unbounded buffering stopped: queue cap closes the connection with FIN", Arrays.equals(q2.poll(2, TimeUnit.SECONDS), WebProxy.fin(30)) && wp2.active() == 0);
        wp2.onMessage(req(31, "CONNECT 127.0.0.1:" + port + " HTTP/1.1\r\n\r\n")); q2.poll(2, TimeUnit.SECONDS);
        byte[] odd2 = req(31, "x"); odd2[2] = 3; wp2.onMessage(odd2);
        ok("unknown type on a live tid: FIN and the connection is closed", Arrays.equals(q2.poll(2, TimeUnit.SECONDS), WebProxy.fin(31)) && wp2.active() == 0);

    }

    /** Message sizes: the Watch3's web-proxyd sends a known-length request (header + body) as one M1,
     *  so it can be larger than its 32768-byte socket reads; our M3s stay within Samsung's BT size. */
    @Test public void sizes() throws Exception {
        final int reqBody = 40000, respBody = 100000;
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); int port = ss.getLocalPort();
        int[] gotBody = { -1 }; String[] gotLine = { null };
        Thread srv = new Thread(() -> { try (Socket s = ss.accept()) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            StringBuilder h = new StringBuilder(); int len = 0;
            while (!h.toString().endsWith("\r\n\r\n")) h.append((char) in.readUnsignedByte());
            for (String l : h.toString().split("\r\n")) if (l.toLowerCase(Locale.ROOT).startsWith("content-length:")) len = Integer.parseInt(l.substring(15).trim());
            gotLine[0] = h.substring(0, h.indexOf("\r\n"));
            byte[] b = new byte[len]; in.readFully(b); boolean same = true; for (int i = 0; i < len; i++) same &= b[i] == (byte) ('a' + i % 26);
            gotBody[0] = same ? len : -2;
            OutputStream o = s.getOutputStream(); o.write(("HTTP/1.1 200 OK\r\nContent-Length: " + respBody + "\r\nConnection: close\r\n\r\n").getBytes());
            o.write(new byte[respBody]); o.flush();
        } catch (Exception ignored) {} }); srv.setDaemon(true); srv.start();

        BlockingQueue<byte[]> outQ = new LinkedBlockingQueue<>();
        WebProxy wp = new WebProxy(outQ::add, (ad, p) -> p == port, s -> {});
        StringBuilder r = new StringBuilder("POST http://127.0.0.1:" + port + "/up HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + reqBody + "\r\n\r\n");
        for (int i = 0; i < reqBody; i++) r.append((char) ('a' + i % 26));
        byte[] m1 = req(40, r.toString());
        ok("test M1 is larger than the watch's 32768-byte reads", m1.length > 32768);
        wp.onMessage(m1);

        int data = 0, maxPayload = 0, frames = 0; boolean fin = false;
        for (int i = 0; i < 200 && !fin; i++) { byte[] m = outQ.poll(3, TimeUnit.SECONDS); if (m == null) break;
            if (m[2] == 4) { fin = true; break; }
            frames++; maxPayload = Math.max(maxPayload, m.length - 8); data += m.length - 8; }
        ok("a single 40 KB M1 reaches the server whole (request line rewritten, body intact)", gotBody[0] == reqBody && "POST /up HTTP/1.1".equals(gotLine[0]));
        ok("100 KB response relayed in full, then FIN", fin && data > respBody);
        ok("every M3 payload <= 30720 (Samsung's BT size), so several frames", maxPayload <= WebProxy.CHUNK && frames >= 4);
        ok("an M3 frame fits the Watch3's SSDU (65525, from its capability) in one SAP piece", WebProxy.CHUNK + 8 <= 65525);
        ss.close();
    }
}
