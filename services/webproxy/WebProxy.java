package io.github.nicosp.watchbridge.services;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * /system/webproxy: internet for the watch through the phone, as Samsung's sawebproxy (spec:
 * docs/services/WEBPROXY.md). The watch is an HTTP proxy client: CONNECT host:port (TLS passes
 * through untouched) or absolute-form plain HTTP (request line rewritten to origin-form).
 *
 * Frame (both ways, big-endian): [main=1][sub][type][tid][u32 len][payload]
 *   type 1 request data (W->P), 2 data (P->W), 4 close with payload 0x01 (both ways).
 * The phone always sends sub 1 on channel 502.
 *
 * Unlike Samsung (fully open), we refuse phone-local/LAN destinations, limit ports, cap the number
 * of connections and add timeouts.
 */
public final class WebProxy {
    public static final int MAIN = 1, SUB_NORMAL = 1, SUB_MOBILE = 2, T_REQUEST = 1, T_DATA = 2, T_NOK = 3, T_NOTIFY = 4;
    public static final int CHUNK = 30720;                       // MAX_CLIENT_RX_DATA_SIZE_BT
    public static final String ESTABLISHED = "HTTP/1.1 200 Connection established\r\n\r\n";
    public static final String SPECIAL_HOST = "com.samsung.accessory.sawebproxy";   // PRE_HIPRI_REQUEST: open nothing
    static final Set<String> METHODS = new HashSet<>(Arrays.asList("GET", "POST", "CONNECT", "OPTIONS", "HEAD", "PUT", "DELETE", "TRACE"));

    /**
     * Servers that answer plain HTTP only with a redirect to HTTPS, which the watch's client doesn't follow:
     * its request goes to them over HTTPS instead, and it gets the answer as if it had asked there. Add a
     * host here (lower case) only when that was seen, with who asks and when.
     */
    public static final Set<String> HTTPS_ONLY = Set.of(
        "tos.samsung-svoice.com");                               // the keyboard's voice input: Samsung's terms, before its first use (2026-12-22)

    /** Sends one frame to the watch (may block: that is our back-pressure). */
    public interface Out { void send(byte[] frame) throws Exception; }
    public interface Log { void log(String s); }
    /** Destination check (address after DNS + port). */
    public interface Policy { boolean allowed(InetAddress a, int port); }
    /** TLS on a connected socket, the server's certificate checked against host. */
    public interface Tls { Socket on(Socket s, String host, int port) throws IOException; }

    public int maxConnections = 32, connectTimeoutMs = 15000, idleTimeoutMs = 120000;
    /** Bytes from the watch waiting for one upstream socket; more = that connection is closed. */
    public long maxQueuedBytes = 2L * 1024 * 1024;
    /** For the tests. */
    public Set<String> httpsOnly = HTTPS_ONLY; public int httpsPort = 443; public Tls tls = WebProxy::checkedTls;
    private volatile boolean shutDown;
    private final Out out; private final Policy policy; private final Log log;
    private final Map<Integer, Conn> conns = new ConcurrentHashMap<>();

    public WebProxy(Out out, Policy policy, Log log) { this.out = out; this.policy = policy; this.log = log != null ? log : s -> {}; }

    // ------------------------------------------------------------------ framing
    public static byte[] frame(int type, int tid, byte[] p, int off, int len) {
        byte[] b = new byte[8 + len];
        b[0] = MAIN; b[1] = SUB_NORMAL; b[2] = (byte) type; b[3] = (byte) tid;
        b[4] = (byte) (len >>> 24); b[5] = (byte) (len >>> 16); b[6] = (byte) (len >>> 8); b[7] = (byte) len;
        System.arraycopy(p, off, b, 8, len);
        return b;
    }
    public static byte[] fin(int tid) { return frame(T_NOTIFY, tid, new byte[]{ 1 }, 0, 1); }

    /** Parsed first line of a request (SAWebProxyRequestLine). */
    public static final class RequestLine {
        public String method, host, path, version; public int port; public boolean connect; public int lineEnd;
    }
    /** null if not a valid proxy request line. */
    public static RequestLine parseRequestLine(byte[] p) {
        int cr = -1; for (int i = 0; i < p.length && i < 8192; i++) if (p[i] == '\r' || p[i] == '\n') { cr = i; break; }
        if (cr <= 0) return null;
        String[] parts = new String(p, 0, cr, StandardCharsets.ISO_8859_1).split(" ", 3);
        if (parts.length != 3 || !METHODS.contains(parts[0]) || !parts[2].startsWith("HTTP/")) return null;
        RequestLine r = new RequestLine(); r.method = parts[0]; r.version = parts[2]; r.lineEnd = cr;
        try {
            if (r.method.equals("CONNECT")) {
                int colon = parts[1].lastIndexOf(':'); if (colon <= 0) return null;     // host:port, [v6]:port
                r.connect = true; r.host = parts[1].substring(0, colon); r.port = Integer.parseInt(parts[1].substring(colon + 1));
                if (r.host.startsWith("[") && r.host.endsWith("]")) r.host = r.host.substring(1, r.host.length() - 1);
                else if (r.host.contains(":")) return null;                         // bare IPv6 without brackets is ambiguous
            } else {
                URL u = new URL(parts[1]);
                if (!"http".equalsIgnoreCase(u.getProtocol())) return null;
                r.host = u.getHost(); r.port = u.getPort() == -1 ? u.getDefaultPort() : u.getPort();
                r.path = u.getFile().isEmpty() ? "/" : u.getFile();
            }
        } catch (Exception e) { return null; }
        return r.host == null || r.host.isEmpty() || r.port <= 0 || r.port > 65535 ? null : r;
    }
    /** Absolute-form -> origin-form request line; headers and body forwarded verbatim (from the CR). */
    public static byte[] rewrite(byte[] p, RequestLine r) {
        byte[] line = (r.method + " " + r.path + " " + r.version).getBytes(StandardCharsets.ISO_8859_1);
        byte[] b = new byte[line.length + p.length - r.lineEnd];
        System.arraycopy(line, 0, b, 0, line.length); System.arraycopy(p, r.lineEnd, b, line.length, p.length - r.lineEnd);
        return b;
    }

    /** Default policy: public unicast addresses only; ports 80/443 (plus extras). */
    public static Policy publicOnly(int... extraPorts) {
        Set<Integer> ports = new HashSet<>(Arrays.asList(80, 443));
        for (int x : extraPorts) ports.add(x);
        return (a, port) -> ports.contains(port) && isPublic(a);
    }
    public static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int x = b[0] & 0xFF, y = b[1] & 0xFF;
            if (x == 0 || x == 10 || x == 127 || x >= 224) return false;            // this-net, private, loopback, multicast/reserved
            if (x == 100 && y >= 64 && y < 128) return false;                        // CGNAT 100.64/10
            if (x == 169 && y == 254) return false; if (x == 172 && y >= 16 && y < 32) return false; if (x == 192 && y == 168) return false;
            if (x == 192 && y == 0 && (b[2] & 0xFF) == 0) return false;              // 192.0.0/24
            if (x == 198 && (y == 18 || y == 19)) return false;                      // benchmarking
            return true;
        }
        if (a instanceof Inet6Address) {
            int x = b[0] & 0xFF;
            if ((x & 0xFE) == 0xFC) return false;                                    // ULA fc00::/7
            if (x == 0xFE && (b[1] & 0xC0) == 0x80) return false;                    // link-local
            boolean mapped = true; for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {        // ::ffff:a.b.c.d
                try { return isPublic(InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16))); } catch (Exception e) { return false; }
            }
            if (x == 0x20 && (b[1] & 0xFF) == 0x01 && (b[2] & 0xFF) == 0x0D && (b[3] & 0xFF) == 0xB8) return false;   // documentation
            if (x == 0x00) return false;                                             // ::, ::1, other reserved
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ engine
    private final class Conn {
        final int tid; final RequestLine rl; volatile Socket sock; volatile boolean closed, connected;
        final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();   // to upstream, in order
        final AtomicLong queued = new AtomicLong();
        Conn(int tid, RequestLine rl) { this.tid = tid; this.rl = rl; }
    }

    /** One message from the watch (any channel). */
    public void onMessage(byte[] m) {
        if (m == null || m.length < 8) return;                    // Samsung: "insufficient header", no reply
        int main = m[0] & 0xFF, sub = m[1] & 0xFF, type = m[2] & 0xFF, tid = m[3] & 0xFF;
        byte[] p = Arrays.copyOfRange(m, 8, m.length);   // the length field is not trusted (as Samsung)
        if (main == MAIN && type == T_NOTIFY && sub == SUB_NORMAL) {
            if (p.length == 0 || (p.length == 1 && p[0] == 1)) { Conn c = conns.remove(tid); if (c != null) close(c, false); }
            else log.log("webproxy: unknown notification for " + tid);
            return;
        }
        if (main != MAIN || type != T_REQUEST || (sub != SUB_NORMAL && sub != SUB_MOBILE)) {
            Conn bad = conns.get(tid); if (bad != null) finish(bad); else send(fin(tid));   // also close it if it existed
            return;
        }
        Conn c = conns.get(tid);
        if (c != null) { write(c, p); return; }
        RequestLine rl = parseRequestLine(p);
        if (rl == null || rl.method.equals("TRACE")) { log.log("webproxy " + tid + ": bad request"); send(fin(tid)); return; }
        if (conns.size() >= maxConnections) { log.log("webproxy: too many connections"); send(fin(tid)); return; }
        c = new Conn(tid, rl); conns.put(tid, c);
        log.log("webproxy " + tid + ": " + (rl.connect ? "CONNECT " : rl.method + " ") + rl.host + ":" + rl.port);   // host only, never the path
        if (SPECIAL_HOST.equalsIgnoreCase(rl.host)) return;     // Samsung opens nothing; wait for the watch's close
        if (!rl.connect) enqueue(c, rewrite(p, rl));                         // CONNECT's own request is dropped
        final Conn cc = c;
        Thread t = new Thread(() -> run(cc), "webproxy-" + tid); t.setDaemon(true); t.start();
    }

    private static Socket checkedTls(Socket s, String host, int port) throws IOException {
        SSLSocket t = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, host, port, true);
        SSLParameters p = t.getSSLParameters(); p.setEndpointIdentificationAlgorithm("HTTPS"); t.setSSLParameters(p);   // or any valid certificate would do
        t.startHandshake();
        return t;
    }
    private void run(Conn c) {
        try {
            boolean secure = !c.rl.connect && c.rl.port == 80 && httpsOnly.contains(lower(c.rl.host));
            int port = secure ? httpsPort : c.rl.port;
            if (secure) log.log("webproxy " + c.tid + ": over HTTPS (HTTPS_ONLY)");
            InetAddress target = null;
            for (InetAddress a : InetAddress.getAllByName(c.rl.host)) if (policy.allowed(a, port)) { target = a; break; }
            if (target == null) { log.log("webproxy " + c.tid + ": blocked " + c.rl.host + ":" + c.rl.port); finish(c); return; }
            if (c.closed || shutDown) return;
            Socket s = new Socket(); c.sock = s;
            s.connect(new InetSocketAddress(target, port), connectTimeoutMs);
            if (secure) { s.setSoTimeout(connectTimeoutMs); s = tls.on(s, c.rl.host, port); c.sock = s; }
            s.setSoTimeout(idleTimeoutMs); s.setTcpNoDelay(true);
            if (c.closed || shutDown) { s.close(); return; }
            if (c.rl.connect) send(frame(T_DATA, c.tid, ESTABLISHED.getBytes(StandardCharsets.ISO_8859_1), 0, ESTABLISHED.length()));
            OutputStream os = s.getOutputStream(); c.connected = true;
            Thread w = new Thread(() -> {                                         // one writer per connection: a stuck upstream stalls only itself
                try {
                    while (!c.closed) {
                        byte[] b = c.q.take(); if (b.length == 0 || c.closed) break;
                        os.write(b); os.flush(); c.queued.addAndGet(-b.length);
                    }
                } catch (Exception e) { if (!c.closed) log.log("webproxy " + c.tid + " write: " + e.getMessage()); finish(c); }
            }, "webproxy-w" + c.tid);
            w.setDaemon(true); w.start();
            InputStream in = s.getInputStream(); byte[] buf = new byte[CHUNK]; int n;
            while (!c.closed && (n = in.read(buf)) > 0) out.send(frame(T_DATA, c.tid, buf, 0, n));
        } catch (Exception e) {
            if (!c.closed) log.log("webproxy " + c.tid + " " + c.rl.host + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        finish(c);
    }
    /** Upstream ended or failed: FIN to the watch (unless the watch closed first). */
    private void finish(Conn c) { if (conns.remove(c.tid, c)) close(c, true); }

    private void write(Conn c, byte[] p) {
        byte[] data = p;
        if (!c.rl.connect) { RequestLine rl = parseRequestLine(p); if (rl != null && !rl.connect) data = rewrite(p, rl); }   // keep-alive follow-up request
        enqueue(c, data);
    }
    private void enqueue(Conn c, byte[] data) {
        if (data.length == 0) return;
        if (c.queued.addAndGet(data.length) > maxQueuedBytes) { log.log("webproxy " + c.tid + ": upstream not reading, closing"); finish(c); return; }
        c.q.add(data);
    }
    private void close(Conn c, boolean sendFin) {
        c.closed = true; c.q.add(new byte[0]);                                   // wake the writer
        try { if (c.sock != null) c.sock.close(); } catch (Exception ignored) {}
        if (sendFin) send(fin(c.tid));
    }
    private void send(byte[] f) { try { out.send(f); } catch (Exception e) { log.log("webproxy send: " + e.getMessage()); } }

    /** SAP link lost: close everything (no FINs: there is no one to send them to). */
    public void closeAll() { shutDown = true; for (Conn c : new ArrayList<>(conns.values())) { conns.remove(c.tid); close(c, false); } }
    public int active() { return conns.size(); }
    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
