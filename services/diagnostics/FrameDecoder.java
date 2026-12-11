// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;
//
// Decode a Watch Bridge frame recording (watch-data/frames-*.txt, from "Raw frame
// capture" + Export diagnostics) into readable messages, offline, with no watch.
//
// It replays the recording through Watch Bridge's own transport code: the peer
// handshake (PeerHandshake) gives the negotiated version and modes, then service
// connections, capability discovery, sequence numbers, retransmissions,
// compression and fragments are handled as SapConnection handles them. Encrypted
// messages (flag 0x04) are reported but can't be decrypted: the keys never left
// the WSM library on the phone.
//
// Each message from the watch is also passed to Watch Bridge's own WatchRouter,
// with a recording stand-in for the Android side, so the log shows what the app
// does with it (which handler, what reply) or that nothing handles it. Host-manager
// messages on the never-send list (HostManagerSession) are flagged either way.
//
//   capture/decode-frames.sh frames-20261123-101500.txt [-x] [-p PROFILE] [-v] [-n]
//
// The app uses it too (privacy mode, see redact) to put a recording into a shareable report.
//
// The recording is untrusted input: it is only parsed, never executed.

import io.github.nicosp.watchbridge.transport.*;
import io.github.nicosp.watchbridge.transport.SapMessages.*;

import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class FrameDecoder {

    // ---- recording ------------------------------------------------------------
    public static final class Frame {
        public final long ms; public final boolean out; public final byte[] b; public final int line;
        public Frame(long ms, boolean out, byte[] b, int line) { this.ms = ms; this.out = out; this.b = b; this.line = line; }
    }

    /** Lines "<ms> <in|out> <len> <hex>"; '#' lines are comments. */
    public static List<Frame> parse(List<String> lines, List<String> warnings) {
        List<Frame> fs = new ArrayList<>();
        int n = 0;
        for (String raw : lines) {
            n++;
            String l = raw.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            String[] p = l.split("\\s+");
            try {
                if (p.length < 3 || !(p[1].equals("in") || p[1].equals("out"))) throw new IllegalArgumentException("bad fields");
                byte[] b = p.length >= 4 ? hex(p[3]) : new byte[0];
                int len = Integer.parseInt(p[2]);
                if (len != b.length) throw new IllegalArgumentException("length " + len + " but " + b.length + " bytes");
                fs.add(new Frame(Long.parseLong(p[0]), p[1].equals("out"), b, n));
            } catch (RuntimeException e) {
                warnings.add("line " + n + ": skipped (" + e.getMessage() + ")");
            }
        }
        return fs;
    }

    static byte[] hex(String s) {
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("odd hex length");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("bad hex");
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }

    // ---- options and output -----------------------------------------------------
    public boolean fullHex, verbose, routerOn = true; public String profileFilter;
    /** Privacy mode for reports shared from the app: message contents reduced to their structure
     *  (Redactor.maskJson), binary payloads to their length, no names, ids or call arguments. */
    public boolean redact;
    /** -e: every message from the watch (of the shown services) is also written here, one per line, as
     *  a replay fixture (fixtureLine); review it for personal data before committing it. */
    public PrintStream export;
    final PrintStream o;
    long t0;
    public FrameDecoder(PrintStream o) { this.o = o; }

    String at(Frame f) { return String.format(Locale.ROOT, "%+9.3fs", (f.ms - t0) / 1000.0); }
    static String dir(Frame f) { return f.out ? "P->W" : "W->P"; }

    // ---- summary counters ---------------------------------------------------------
    final Map<String, int[]> perProfile = new TreeMap<>();   // [watch->phone, phone->watch, encrypted]
    int acks, naks, dupes, unknownSession, errors, unhandled, forbidden;

    // ---- decoding ---------------------------------------------------------------
    static final class Sess {
        final int sid, channel, qos, initiator, acceptor; final String profile; final boolean cap;
        final Map<Boolean, SapReliability.Receiver> rx = new HashMap<>();
        final Map<Boolean, SapFragments.Reassembler> asm = new HashMap<>();
        Sess(int sid, int channel, int qos, String profile, int initiator, int acceptor) {
            this.sid = sid; this.channel = channel; this.qos = qos; this.profile = profile;
            this.initiator = initiator; this.acceptor = acceptor;
            cap = SapProtocol.CAP_PROFILE.equals(profile);
        }
    }

    PeerHandshake.Result peer;
    final Map<Integer, Sess> sessions = new HashMap<>();

    public int decode(List<Frame> fs) {
        if (fs.isEmpty()) { o.println("No frames in the recording."); return 1; }
        t0 = fs.get(0).ms;
        int in = 0; for (Frame f : fs) if (!f.out) in++;
        o.printf(Locale.ROOT, "%d frames (%d watch->phone, %d phone->watch) over %.1f s%n",
                 fs.size(), in, fs.size() - in, (fs.get(fs.size() - 1).ms - t0) / 1000.0);

        // A. raw phase: peer description, replayed through PeerHandshake.
        boolean[] used = new boolean[fs.size()];
        try {
            peer = replayHandshake(fs, used);
        } catch (IOException e) {
            o.println("\nPeer handshake could not be replayed: " + e.getMessage());
            o.println("Remaining frames, undecoded:");
            for (int i = 0; i < fs.size(); i++) if (!used[i]) o.println("  " + at(fs.get(i)) + " " + dir(fs.get(i)) + " " + dump(fs.get(i).b, 64));
            return 1;
        }
        o.println("\nPeer handshake (" + peer.flavour + "): watch " + (redact ? "<name withheld>" : "\"" + peer.name + "\"") + " " + peer.product
                + ", SAP version " + peer.peerVersion + " -> negotiated " + peer.version
                + ", tlMode " + peer.tlMode + ", clMode " + peer.clMode + ", compression " + (peer.compression == 1 ? "on" : "off")
                + ", authentication " + (peer.needsAuth() ? "required" : "skipped"));

        // From version 771 discovery runs on reserved session 1020, opened by no request (FINDINGS §71).
        if (peer.version >= SapProtocol.CAP_RESERVED_MIN_VERSION)
            sessions.put(SapProtocol.CAP_RESERVED_SESSION, new Sess(SapProtocol.CAP_RESERVED_SESSION, SapProtocol.CAP_CHANNEL,
                    SapProtocol.QOS_RELIABILITY_DISABLE, SapProtocol.CAP_PROFILE, SapProtocol.CAP_AGENT_ID, SapProtocol.CAP_AGENT_ID));

        // Security frames: [type][authType][AuthPacket = [ver][type][len]...].
        List<Integer> rest = new ArrayList<>();
        for (int i = 0; i < fs.size(); i++) if (!used[i]) rest.add(i);
        int k = 0;
        List<String> auth = new ArrayList<>();
        if (peer.pending != null && isSecurity(peer.pending)) auth.add("W->P " + secName(peer.pending));
        while (k < rest.size() && isSecurity(fs.get(rest.get(k)).b)) {
            Frame f = fs.get(rest.get(k++));
            auth.add(dir(f) + " " + secName(f.b));
        }
        if (!auth.isEmpty()) {
            int v = peer.version < SapProtocol.AUTH_V2_MIN_VERSION ? 1 : 2;
            o.println("WSM authentication (protocol v" + v + "): " + String.join(", ", auth));
        } else if (peer.needsAuth()) o.println("WSM authentication: expected but not in the recording");

        // B. framed phase.
        o.println("\nMessages (W = watch, P = phone; times from the first frame):");
        for (; k < rest.size(); k++) framed(fs.get(rest.get(k)));

        summary();
        return 0;
    }

    /** Feeds incoming frames to PeerHandshake.read and consumes outgoing ones on write. */
    PeerHandshake.Result replayHandshake(List<Frame> fs, boolean[] used) throws IOException {
        PeerHandshake.Link link = new PeerHandshake.Link() {
            int nextIn() { for (int i = 0; i < fs.size(); i++) if (!used[i] && !fs.get(i).out) return i; return -1; }
            int nextOut() { for (int i = 0; i < fs.size(); i++) if (!used[i] && fs.get(i).out) return i; return -1; }
            @Override public byte[] read(long timeoutMs) {
                int i = nextIn(), j = nextOut();
                // An optional wait during which the phone spoke first: the watch was silent.
                if (timeoutMs > 0 && j >= 0 && (i < 0 || j < i)) return null;
                if (i < 0) return null;
                used[i] = true; return fs.get(i).b;
            }
            @Override public void write(byte[] frame) {
                int j = nextOut(); if (j >= 0) used[j] = true;
            }
        };
        PeerHandshake hs = new PeerHandshake("WatchBridge", "decoder", "WatchBridge", "decoder", "00:00:00:00:00:00", 0)
                .setTimeouts(1, 1, 1);
        boolean weOpened = fs.get(0).out;
        return hs.run(link, weOpened);
    }

    static boolean isSecurity(byte[] f) {
        if (f.length < 5) return false;
        int t = f[0] & 0xFF;
        return (t == 0x10 || t == 0x11 || t == 0x12 || t == 0x20) && (f[4] & 0xFF) == f.length - 2;
    }
    static String secName(byte[] f) {
        String n;
        switch (f[0] & 0xFF) {
            case 0x20: n = "INIT (commitment)"; break;
            case 0x10: n = "REQUEST (client challenge)"; break;
            case 0x11: n = "RESPONSE (server challenge)"; break;
            case 0x12: n = "CONFIRM (client response)"; break;
            default:   n = "type " + (f[0] & 0xFF);
        }
        return n + ((f[1] & 0xFF) == 1 ? " [role switch]" : "") + " " + (f.length - 2) + " B";
    }

    void framed(Frame f) {
        if (f.b.length < SapProtocol.HEADER_LENGTH) { o.println(at(f) + " " + dir(f) + " runt frame " + dump(f.b, 16)); errors++; return; }
        int type = SapFrame.headerFrameType(f.b), sid = SapFrame.headerSessionId(f.b);
        byte[] body = Arrays.copyOfRange(f.b, SapProtocol.HEADER_LENGTH, f.b.length);
        try {
            if (type == SapProtocol.FRAME_CONTROL) transportControl(f, sid, body);
            else if (sid == SapProtocol.DEFAULT_SESSION) connectionControl(f, body);
            else data(f, sid, body);
        } catch (RuntimeException e) {
            errors++;
            o.println(at(f) + " " + dir(f) + " session " + sid + ": could not decode (" + e + "): " + dump(body, 48));
        }
    }

    void transportControl(Frame f, int sid, byte[] body) {
        SapReliability.Control c = SapReliability.parseControl(body);
        Sess s = sessions.get(sid);
        String who = s == null ? "session " + sid : s.profile;
        if (c != null && c.type == SapProtocol.CTRL_NAK) {
            naks++;
            StringBuilder r = new StringBuilder();
            for (int[] x : c.ranges) r.append(r.length() > 0 ? ", " : "").append(x[0]).append(x.length > 1 && x[1] != x[0] ? ".." + x[1] : "");
            o.println(at(f) + " " + dir(f) + " NAK on " + who + ": missing " + r);
        } else {
            acks++;
            if (verbose) o.println(at(f) + " " + dir(f) + " ack on " + who + (c != null ? " up to " + c.ackSeq : ""));
        }
    }

    void connectionControl(Frame f, byte[] m) {
        String from = f.out ? "phone" : "watch";
        switch (m[0] & 0xFF) {
            case SapProtocol.MSG_SERVICE_CONN_CREATE_REQ: {
                ConnRequest q = ConnRequest.parse(m);
                StringBuilder ch = new StringBuilder();
                for (ChannelReq c : q.channels) {
                    sessions.put(c.sessionId, new Sess(c.sessionId, c.channelId, c.qosType, q.profile, q.initiatorId, q.acceptorId));
                    ch.append(ch.length() > 0 ? ", " : "").append("channel ").append(c.channelId).append(" (session ").append(c.sessionId)
                      .append(", ").append(qosName(c.qosType)).append(')');
                }
                if (show(q.profile)) o.println(at(f) + " " + dir(f) + " " + from + " opens " + q.profile + ": " + ch
                        + " [initiator " + q.initiatorId + " -> acceptor " + q.acceptorId + "]");
                break;
            }
            case SapProtocol.MSG_SERVICE_CONN_CREATE_RSP: {
                ConnResponse r = ConnResponse.parse(m);
                if (r.status != 0) for (int sid : r.sessions) sessions.remove(sid);
                if (show(r.profile)) o.println(at(f) + " " + dir(f) + " " + from + (r.status == 0 ? " accepts " : " REJECTS ")
                        + r.profile + (r.status == 0 ? "" : " (status " + r.status + ")"));
                break;
            }
            case SapProtocol.MSG_SERVICE_CONN_TERM_REQ: {
                ConnRequest t = SapMessages.parseTermRequest(m);
                // One profile can have several connections (file transfer: one per direction);
                // like SapConnection, close only those between these two components.
                int closed = 0;
                for (Iterator<Sess> it = sessions.values().iterator(); it.hasNext(); ) {
                    Sess s = it.next();
                    if (s.profile.equals(t.profile) && ((s.initiator == t.initiatorId && s.acceptor == t.acceptorId)
                            || (s.initiator == t.acceptorId && s.acceptor == t.initiatorId))) { it.remove(); closed++; }
                }
                if (show(t.profile)) o.println(at(f) + " " + dir(f) + " " + from + " closes " + t.profile
                        + " [" + t.initiatorId + " <-> " + t.acceptorId + ", " + closed + " session" + (closed == 1 ? "" : "s") + "]");
                break;
            }
            case SapProtocol.MSG_SERVICE_CONN_TERM_RSP: {
                ConnRequest t = SapMessages.parseTermRequest(m);
                if (verbose) o.println(at(f) + " " + dir(f) + " " + from + " confirms closing " + t.profile);
                break;
            }
            default:
                o.println(at(f) + " " + dir(f) + " unknown connection message " + (m[0] & 0xFF) + ": " + dump(m, 48));
        }
    }

    void data(Frame f, int sid, byte[] body) {
        Sess s = sessions.get(sid);
        if (s == null) {
            unknownSession++;
            o.println(at(f) + " " + dir(f) + " data on unknown session " + sid + " (opened before the recording?): " + dump(body, 48));
            return;
        }
        boolean seqOn = SapMessages.hasSeq(s.qos, peer.version, peer.tlMode);
        byte[][] msg = new byte[1][];
        int seq = SapMessages.unwrapData(seqOn, body, msg);
        List<byte[]> deliver;
        if (seqOn) {
            SapReliability.RxResult r = s.rx.computeIfAbsent(f.out, x -> new SapReliability.Receiver()).onData(seq, msg[0]);
            deliver = r.deliver;
            if (deliver.isEmpty()) { dupes++; if (verbose) o.println(at(f) + " " + dir(f) + " " + s.profile + " seq " + seq + ": duplicate or held"); }
        } else deliver = Collections.singletonList(msg[0]);
        for (byte[] m : deliver) message(f, s, m);
    }

    void message(Frame f, Sess s, byte[] m) {
        if (s.cap) { capability(f, m); return; }
        if (m.length == 0) return;
        int flags = m[0] & 0xFF;
        byte[] d = Arrays.copyOfRange(m, 1, m.length);
        int[] c = perProfile.computeIfAbsent(s.profile, x -> new int[3]);
        if ((flags & SapProtocol.MSGFLAG_ENCRYPTED) != 0) {
            c[f.out ? 1 : 0]++; c[2]++;
            if (show(s.profile)) o.println(at(f) + " " + dir(f) + " " + label(s) + " [encrypted, " + d.length + " B: not decodable offline]");
            return;
        }
        if ((flags & SapProtocol.MSGFLAG_COMPRESSED) != 0) {
            byte[] p = SapCompression.inflate(d);
            if (p == null) { errors++; o.println(at(f) + " " + dir(f) + " " + label(s) + " corrupt compressed message"); return; }
            d = p;
        }
        SapFragments.Reassembler a = s.asm.computeIfAbsent(f.out, x -> new SapFragments.Reassembler(peer.apdu));
        byte[] whole = a.accept(flags, d);
        if (a.lastError != null) { errors++; o.println(at(f) + " " + dir(f) + " " + label(s) + " reassembly: " + a.lastError); }
        if (whole == null) return;
        c[f.out ? 1 : 0]++;
        if (!show(s.profile)) return;
        o.println(at(f) + " " + dir(f) + " " + label(s) + " " + whole.length + " B" + render(whole));
        if (s.profile.equals("/system/hostmanager")) {
            String id = HmJsonCodec.peekMsgId(whole);
            try { HostManagerSession.guard(id); }
            catch (SecurityException e) {
                forbidden++;
                o.println("              !! " + id + " is on Watch Bridge's never-send list (reset, lock, wipe, account...)"
                        + (f.out ? ": the PHONE sent it" : ""));
            }
        }
        if (!f.out && export != null) export.println(fixtureLine(s.profile, whole));
        if (!f.out && routerOn && !s.profile.equals("/system/filetransfer")) routed(s.profile, whole);
    }

    // ---- replay fixtures (services/*/fixtures/*.txt, FixtureReplayTests) --------------------
    /** "profile TAB hex-prefix TAB text": a binary prefix (such as host manager's framing) as hex, then
     *  the rest as UTF-8 text when it is printable and has no tab or line break; otherwise all of it
     *  as hex with an empty text column. Exact both ways (fixturePayload). */
    public static String fixtureLine(String profile, byte[] p) {
        int i = 0; while (i < p.length && i < 16 && p[i] != '{' && p[i] != '[') i++;
        if (i < p.length && (p[i] == '{' || p[i] == '[')) {
            String t = new String(p, i, p.length - i, StandardCharsets.UTF_8);
            boolean clean = Arrays.equals(t.getBytes(StandardCharsets.UTF_8), Arrays.copyOfRange(p, i, p.length));
            for (int k = 0; clean && k < t.length(); k++) { char c = t.charAt(k); if (c < 0x20 || c == 0x7f) clean = false; }
            if (clean) return profile + "\t" + hexOf(Arrays.copyOf(p, i), Integer.MAX_VALUE).replace(" ", "") + "\t" + t;
        }
        return profile + "\t" + hexOf(p, Integer.MAX_VALUE).replace(" ", "") + "\t";
    }
    /** The payload a fixture line holds, or null if the line isn't one. */
    public static byte[] fixturePayload(String line) {
        String[] c = line.split("\t", 3); if (c.length < 3) return null;
        byte[] head = unhex(c[1]), text = c[2].getBytes(StandardCharsets.UTF_8);
        if (head == null) return null;
        byte[] out = Arrays.copyOf(head, head.length + text.length);
        System.arraycopy(text, 0, out, head.length, text.length); return out;
    }
    static byte[] unhex(String h) {
        if (h.length() % 2 != 0) return null;
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(h.charAt(2 * i), 16), lo = Character.digit(h.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null; b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }
    /** What Watch Bridge does with one message from the watch: the recorded calls and replies, and
     *  "error: ..." if the router threw. Used by FixtureReplayTests; prints nothing. */
    public List<String> replay(String profile, byte[] payload) {
        if (router == null) router = newRouter();
        calls.clear();
        List<String> out = new ArrayList<>();
        try { router.route(profile, payload); }
        catch (Throwable t) { out.addAll(calls); out.add("error: " + t); return out; }
        out.addAll(calls); return out;
    }

    // ---- what Watch Bridge does with a message from the watch ---------------------------
    WatchRouter router;
    final List<String> calls = new ArrayList<>();
    final HmFraming.Reader hmReader = new HmFraming.Reader();

    void routed(String profile, byte[] payload) {
        if (router == null) router = newRouter();
        calls.clear();
        String error = null;
        try { router.route(profile, payload); }
        catch (Throwable t) { error = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : ""); }
        boolean none = calls.isEmpty() || calls.stream().allMatch(x -> x.startsWith("unhandled("));
        if (calls.stream().anyMatch(x -> x.startsWith("unhandled("))) unhandled++;
        StringBuilder b = new StringBuilder("              -> Watch Bridge: ");
        b.append(none && error == null && calls.isEmpty() ? "nothing (no action, no reply)" : String.join("; ", calls));
        if (error != null) b.append(calls.isEmpty() ? "" : "; ").append("stopped with ").append(error)
                            .append(" (the decoder has no phone data to give it)");
        o.println(b);
    }

    /** A WatchRouter whose Android side records calls instead of acting. Methods that only
     *  read phone state (no arguments, a return value) aren't listed. */
    WatchRouter newRouter() {
        WatchRouter.Actions actions = (WatchRouter.Actions) Proxy.newProxyInstance(
            FrameDecoder.class.getClassLoader(), new Class<?>[]{ WatchRouter.Actions.class }, (proxy, m, args) -> {
                if (m.getDeclaringClass() == Object.class) {
                    switch (m.getName()) { case "hashCode": return 0; case "equals": return proxy == args[0]; default: return "decoder-actions"; }
                }
                if (m.getName().equals("hostManagerReader")) return hmReader;
                Class<?> r = m.getReturnType();
                if (r == void.class || (args != null && args.length > 0)) calls.add(m.getName() + "(" + (redact ? (args == null ? "" : "…") : brief(args)) + ")");
                if (r == boolean.class) return false;
                if (r == int.class) return 0;
                if (r == long.class) return 0L;
                if (List.class.isAssignableFrom(r)) return new ArrayList<>();
                if (r == String.class) return "";
                try { return r.getConstructor().newInstance(); } catch (ReflectiveOperationException | RuntimeException e) { return null; }
            });
        WatchRouter.Replier replier = new WatchRouter.Replier() {
            @Override public void reply(String profile, byte[] payload) { reply(profile, payload, true); }
            @Override public void reply(String profile, byte[] payload, boolean secure) {
                String id = HmJsonCodec.peekMsgId(payload);
                calls.add("replies on " + profile + (secure ? " (encrypted)" : "") + ", " + payload.length + " B"
                        + (id != null ? " " + id : ""));
            }
        };
        return new WatchRouter(actions, replier);
    }

    static String brief(Object[] args) {
        if (args == null) return "";
        StringBuilder s = new StringBuilder();
        for (Object a : args) {
            if (s.length() > 0) s.append(", ");
            String v = a == null ? "null" : a instanceof byte[] ? ((byte[]) a).length + " B"
                     : a instanceof String ? "\"" + a + "\"" : String.valueOf(a);
            s.append(v.length() > 60 ? v.substring(0, 60) + "..." : v);
        }
        return s.toString();
    }

    void capability(Frame f, byte[] m) {
        int t = m[0] & 0xFF;
        String from = f.out ? "phone" : "watch";
        if (t == SapProtocol.CAP_QUERY) {
            o.println(at(f) + " " + dir(f) + " " + from + " asks for services: " + String.join(", ", SapMessages.parseCapQueryProfiles(m)));
        } else if (t == SapProtocol.CAP_RESPONSE) {
            List<CapProvider> ps = SapMessages.parseCapResponse(m);
            int n = 0; for (CapProvider p : ps) n += p.services.size();
            o.println(at(f) + " " + dir(f) + " " + from + " lists " + n + " services:");
            for (CapProvider p : ps)
                for (CapService cs : p.services)
                    o.println("              " + (cs.role == SapProtocol.ROLE_PROVIDER ? "provider " : "consumer ") + cs.profile
                            + "  (component " + cs.componentId + ", app \"" + p.name + "\")");
        } else o.println(at(f) + " " + dir(f) + " capability message type " + t + ": " + dump(m, 48));
    }

    // ---- presentation -------------------------------------------------------------
    boolean show(String profile) { return profileFilter == null || (profile != null && profile.contains(profileFilter)); }
    static String label(Sess s) { return s.profile + " ch " + s.channel; }
    static String qosName(int q) {
        switch (q) {
            case SapProtocol.QOS_UNRESTRICTED_INORDER: return "unrestricted in-order";
            case SapProtocol.QOS_UNRESTRICTED:         return "unrestricted";
            case SapProtocol.QOS_RESTRICTED_INORDER:   return "restricted in-order";
            case SapProtocol.QOS_RESTRICTED:           return "restricted";
            case SapProtocol.QOS_RELIABILITY_DISABLE:  return "reliability disabled";
            case SapProtocol.QOS_RELIABILITY_ENABLE:   return "reliable";
            default: return "qos " + q;
        }
    }

    /** Text if the payload is (mostly) text after a short binary prefix, else hex. In privacy mode
     *  JSON keeps only its structure, other text and binary only their size. */
    String render(byte[] b) {
        int start = -1;
        for (int i = 0; i < Math.min(b.length, 16); i++) if (b[i] == '{' || b[i] == '[') { start = i; break; }
        if (start < 0 && printable(b, 0)) start = 0;
        boolean text = start >= 0 && printable(b, start);
        if (redact) {
            String prefix = text && start > 0 ? "  " + hexOf(Arrays.copyOf(b, start), start) + " |" : "";
            if (text) {
                String s = new String(b, start, b.length - start, StandardCharsets.UTF_8), masked = Redactor.maskJson(s);
                return prefix + "  " + (masked != null ? masked : "<text " + s.length() + " chars>");
            }
            return "  <binary " + b.length + " B, starts " + hexOf(Arrays.copyOf(b, Math.min(4, b.length)), 4) + ">";
        }
        if (text) {
            String s = new String(b, start, b.length - start, StandardCharsets.UTF_8);
            if (!fullHex && s.length() > 400) s = s.substring(0, 400) + "... (" + b.length + " B, -x for all)";
            return (start > 0 ? "  " + hexOf(Arrays.copyOf(b, start), start) + " |" : "") + "  " + s;
        }
        return "\n              " + hexOf(b, fullHex ? Integer.MAX_VALUE : 96);
    }
    /** A payload outside a decoded message: hex, or just its size in privacy mode. */
    String dump(byte[] b, int max) { return redact ? "<" + b.length + " B>" : hexOf(b, max); }
    static boolean printable(byte[] b, int from) {
        if (b.length - from < 2) return false;
        int bad = 0;
        for (int i = from; i < b.length; i++) { int c = b[i] & 0xFF; if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') bad++; }
        return bad * 20 <= b.length - from;
    }
    static String hexOf(byte[] b, int max) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length && i < max; i++) s.append(String.format("%02x", b[i]));
        if (b.length > max) s.append("... (").append(b.length).append(" B, -x for all)");
        return s.toString();
    }

    void summary() {
        o.println("\nSummary:");
        o.printf("  %-58s %6s %6s %9s%n", "service", "W->P", "P->W", "encrypted");
        for (Map.Entry<String, int[]> e : perProfile.entrySet())
            o.printf("  %-58s %6d %6d %9d%n", e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2]);
        o.println("  acks " + acks + ", NAKs " + naks + ", duplicates/held " + dupes + ", data on unknown sessions "
                + unknownSession + ", decode errors " + errors);
        o.println("  watch messages Watch Bridge doesn't handle: " + unhandled + ", never-send host-manager messages: " + forbidden);
    }

    // ---- main -----------------------------------------------------------------------
    public static void main(String[] a) throws IOException {
        FrameDecoder d = new FrameDecoder(System.out);
        String file = null;
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "-x": d.fullHex = true; break;
                case "-v": d.verbose = true; break;
                case "-n": d.routerOn = false; break;
                case "-r": d.redact = true; break;
                case "-p": if (i + 1 < a.length) d.profileFilter = a[++i]; break;
                case "-e": if (i + 1 < a.length) d.export = new PrintStream(new FileOutputStream(a[++i]), true, "UTF-8"); break;
                case "-h": case "--help": file = null; i = a.length; break;
                default: file = a[i];
            }
        }
        if (file == null) {
            System.err.println("usage: decode-frames.sh FRAMES.txt [-x full payloads] [-p PROFILE substring] [-v acks, duplicates] [-n don't show what Watch Bridge does] [-r privacy mode, as shared from the app] [-e FILE write the watch's messages as a replay fixture]");
            System.exit(2);
        }
        List<String> warnings = new ArrayList<>();
        List<Frame> fs = parse(Files.readAllLines(Paths.get(file), StandardCharsets.ISO_8859_1), warnings);
        for (String w : warnings) System.out.println("warning: " + w);
        System.exit(d.decode(fs));
    }
}
