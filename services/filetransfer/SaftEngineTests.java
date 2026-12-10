import io.github.nicosp.watchbridge.services.Saft;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.UnaryOperator;

/** SAFT engine (SAFT-WIRE.md): exact JSON, and two engines back to back (phone sender <-> watch receiver). */
public class SaftEngineTests {
    static int pass, fail;
    static void ok(String n, boolean c) { if (c) pass++; else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }

    /** Wire two engines: whatever A sends arrives at B and vice versa (on separate threads, like SAP). */
    static final class Pair {
        final List<String> aCtrl = Collections.synchronizedList(new ArrayList<>()), bCtrl = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> dataSizes = Collections.synchronizedList(new ArrayList<>());
        final ExecutorService toA = Executors.newSingleThreadExecutor(), toB = Executors.newSingleThreadExecutor();
        Saft a, b; volatile boolean dropData;
        /** Rewrites what the receiver (b) sends before the sender sees it, e.g. a Watch3's ".name". */
        volatile UnaryOperator<String> bRewrite;
        Pair(Saft.Receiver ra, Saft.Receiver rb) {
            a = new Saft(new Saft.Link() {
                public void ctrl(byte[] j) { aCtrl.add(s(j)); toB.execute(() -> b.onMessage(j)); }
                public void data(byte[] f) { dataSizes.add(f.length); if (!dropData) toB.execute(() -> b.onMessage(f)); }
            }, ra, null);
            b = new Saft(new Saft.Link() {
                public void ctrl(byte[] j) {
                    bCtrl.add(s(j));
                    byte[] w = bRewrite == null ? j : bRewrite.apply(s(j)).getBytes(StandardCharsets.UTF_8);
                    toA.execute(() -> a.onMessage(w));
                }
                public void data(byte[] f) { toA.execute(() -> a.onMessage(f)); }
            }, rb, null);
            a.pacingMs = 0; b.pacingMs = 0;
        }
    }
    static class Sink implements Saft.Receiver {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(); final CountDownLatch done = new CountDownLatch(1);
        volatile boolean ok; volatile int reason; Saft.Setup setup; int rejectWith = -1;
        public OutputStream onSetup(Saft.Setup s, int[] r) { setup = s; if (rejectWith > 0) { r[0] = rejectWith; return null; } return out; }
        public void onReceived(Saft.Setup s, boolean k, int why) { ok = k; reason = why; done.countDown(); }
    }
    static final class Result implements Saft.SendListener {
        final CountDownLatch done = new CountDownLatch(1); volatile boolean ok; volatile int reason; final List<Long> prog = Collections.synchronizedList(new ArrayList<>());
        public void done(boolean k, int r) { ok = k; reason = r; done.countDown(); }
        public void progress(long b) { prog.add(b); }
    }

    public static void main(String[] x) throws Exception {
        // ---- exact JSON (SAFT-WIRE §2.1)
        ok("setup-req json", s(Saft.setupReq(7, "a.mp3", "/sdcard/a.mp3", 5, "1234", "99", 0)).equals(
            "{\"msgId\":\"filetransfer-setup-req\",\"transId\":7,\"fileName\":\"a.mp3\",\"filePath\":\"/sdcard/a.mp3\",\"fileSize\":5,\"peerId\":\"1234\",\"containerId\":\"99\",\"accId\":0}"));
        ok("setup-rsp accept: result 0 reason -1", s(Saft.rsp(Saft.SETUP_RSP, true, -1, "a.mp3")).equals("{\"msgId\":\"filetransfer-setup-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"a.mp3\"}"));
        ok("progress = cumulative bytes", s(Saft.progress(65534)).equals("{\"msgId\":\"filetransfer-receive-progress\",\"progress\":65534}"));
        ok("Samsung's uncompressed extensions", !Saft.compressible("a.JPG") && !Saft.compressible("b.mp3") && !Saft.compressible("c.zip") && Saft.compressible("Voice 001.m4a") && Saft.compressible("x.png") && Saft.compressible("noext"));
        ok("complete-req / cancel-req", s(Saft.completeReq("a")).equals("{\"msgId\":\"filetransfer-complete-req\",\"fileName\":\"a\"}")
            && s(Saft.cancelReq(4, "a")).equals("{\"msgId\":\"filetransfer-cancel-req\",\"reason\":4,\"fileName\":\"a\"}"));

        // ---- happy path: 3.5 chunks
        byte[] file = new byte[32767 * 3 + 1000]; new Random(1).nextBytes(file);
        Sink watch = new Sink(); Pair p = new Pair(null, watch); Result r = new Result();
        p.a.send("song.mp3", "/storage/emulated/0/Music/song.mp3", new ByteArrayInputStream(file), file.length, "4711", "308", 0, r);
        ok("transfer finished on both sides", r.done.await(5, TimeUnit.SECONDS) && watch.done.await(5, TimeUnit.SECONDS));
        ok("sender ok, receiver ok, bytes identical", r.ok && watch.ok && Arrays.equals(watch.out.toByteArray(), file));
        ok("receiver saw peerId/containerId/size", watch.setup != null && watch.setup.peerId.equals("4711") && watch.setup.containerId.equals("308") && watch.setup.fileSize == file.length);
        ok("chunks: [01]+32767 x3, then [01]+1000", p.dataSizes.equals(Arrays.asList(32768, 32768, 32768, 1001)));
        ok("receiver: final progress then complete-req; sender: complete-rsp ok",
            p.bCtrl.get(p.bCtrl.size() - 2).contains("\"progress\":" + file.length) && p.bCtrl.get(p.bCtrl.size() - 1).startsWith("{\"msgId\":\"filetransfer-complete-req\"")
            && p.aCtrl.get(p.aCtrl.size() - 1).equals("{\"msgId\":\"filetransfer-complete-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"song.mp3\"}"));
        ok("first sender message is the setup-req (no data before setup-rsp)", p.aCtrl.get(0).startsWith("{\"msgId\":\"filetransfer-setup-req\""));

        // ---- free space is measured on the folder, not on the file that doesn't exist yet
        File tdir = Files.createTempDirectory("saft").toFile(), missing = new File(new File(tdir, "sub"), "Voice 001.m4a");
        ok("free space for a file not yet written is the folder's (and the folder is made)", missing.getUsableSpace() == 0 && Saft.freeBytesFor(missing) > 0 && missing.getParentFile().isDirectory());
        missing.getParentFile().delete(); tdir.delete();

        // ---- a Watch3's Gallery/Music answer with a hidden ".<name>" (FINDINGS §71): still this file
        Sink wd = new Sink(); Pair pd = new Pair(null, wd); Result rd = new Result();
        pd.bRewrite = j -> j.replace("\"fileName\":\"42.jpg\"", "\"fileName\":\".42.jpg\"");
        byte[] photo = new byte[40000]; new Random(2).nextBytes(photo);
        pd.a.send("42.jpg", "/storage/emulated/0/DCIM/Camera/42.jpg", new ByteArrayInputStream(photo), photo.length, "16604", "14098", 1, rd);
        ok("answers named \".42.jpg\" still complete the send of 42.jpg", rd.done.await(5, TimeUnit.SECONDS) && rd.ok && wd.done.await(5, TimeUnit.SECONDS) && wd.ok
            && Arrays.equals(wd.out.toByteArray(), photo) && pd.aCtrl.get(pd.aCtrl.size() - 1).equals("{\"msgId\":\"filetransfer-complete-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"42.jpg\"}"));

        // progress every 5th chunk
        byte[] f2 = new byte[1000 * 11]; Sink w2 = new Sink(); Pair p2 = new Pair(null, w2); p2.a.chunk = 1000; Result r2 = new Result();
        p2.a.send("b.bin", "/x/b.bin", new ByteArrayInputStream(f2), f2.length, "1", "2", 0, r2);
        r2.done.await(5, TimeUnit.SECONDS);
        long progs = p2.bCtrl.stream().filter(c -> c.contains("receive-progress")).count();
        ok("progress after chunks 5 and 10, plus the final one", r2.ok && progs == 3 && r2.prog.contains(5000L) && r2.prog.contains(10000L));

        // ---- rejection
        Sink w3 = new Sink(); w3.rejectWith = 11; Pair p3 = new Pair(null, w3); Result r3 = new Result();
        p3.a.send("big.mp4", "/x/big.mp4", new ByteArrayInputStream(new byte[10]), 10, "1", "2", 0, r3);
        r3.done.await(5, TimeUnit.SECONDS);
        ok("watch refuses (no space, 11) -> sender fails with 11, no data sent", !r3.ok && r3.reason == 11 && p3.dataSizes.isEmpty());

        // ---- setup timeout -> cancel reason 4
        Saft lone = new Saft(new Saft.Link() { public void ctrl(byte[] j) { outQ.add(s(j)); } public void data(byte[] f) {} }, null, null);
        lone.setupTimeoutMs = 300; Result r4 = new Result();
        lone.send("c", "/c", new ByteArrayInputStream(new byte[3]), 3, "1", "2", 0, r4);
        r4.done.await(3, TimeUnit.SECONDS);
        ok("setup timeout -> cancel-req reason 4, fail 4", !r4.ok && r4.reason == 4 && outQ.contains("{\"msgId\":\"filetransfer-cancel-req\",\"reason\":4,\"fileName\":\"c\"}"));

        // ---- receiver: too much data aborts
        List<String> sent = Collections.synchronizedList(new ArrayList<>()); Sink w5 = new Sink();
        Saft rx = new Saft(new Saft.Link() { public void ctrl(byte[] j) { sent.add(s(j)); } public void data(byte[] f) {} }, w5, null);
        rx.onMessage(Saft.setupReq(1, "d", "/d", 4, "1", "2", 0));
        rx.onMessage(new byte[]{ 1, 9, 9, 9, 9, 9 });
        ok("more bytes than fileSize -> cancel-req reason 2, receive failed", sent.contains("{\"msgId\":\"filetransfer-cancel-req\",\"reason\":2,\"fileName\":\"d\"}") && w5.done.await(1, TimeUnit.SECONDS) && !w5.ok);
        // second setup while busy -> 8
        Sink w6 = new Sink(); List<String> s6 = Collections.synchronizedList(new ArrayList<>());
        Saft rx6 = new Saft(new Saft.Link() { public void ctrl(byte[] j) { s6.add(s(j)); } public void data(byte[] f) {} }, w6, null);
        rx6.onMessage(Saft.setupReq(1, "e", "/e", 4, "1", "2", 0)); rx6.onMessage(Saft.setupReq(2, "f", "/f", 4, "1", "2", 0));
        ok("busy receiver -> setup-rsp result 1 reason 8", s6.get(1).equals("{\"msgId\":\"filetransfer-setup-rsp\",\"result\":1,\"reason\":8,\"fileName\":\"f\"}"));
        rx6.onMessage(u("{\"msgId\":\"filetransfer-cancel-req\",\"reason\":9,\"fileName\":\"e\"}"));
        ok("cancel from the sender: cancel-rsp echoes the reason; receive fails", s6.get(2).equals("{\"msgId\":\"filetransfer-cancel-rsp\",\"result\":0,\"reason\":9,\"fileName\":\"e\"}") && w6.done.await(1, TimeUnit.SECONDS) && !w6.ok && w6.reason == 9);
        rx6.onMessage(u("{\"msgId\":\"filetransfer-setup-req\",\"transId\":1,\"fileName\":\"g\"}"));
        ok("setup-req missing mandatory keys -> reject 3", s6.get(s6.size() - 1).equals("{\"msgId\":\"filetransfer-setup-rsp\",\"result\":1,\"reason\":3,\"fileName\":\"g\"}"));
        rx6.onMessage(u("{\"msgId\":\"filetransfer-appalive-req\",\"fileName\":\"g\"}"));
        ok("appalive answered", s6.get(s6.size() - 1).equals("{\"msgId\":\"filetransfer-appalive-rsp\",\"result\":0,\"reason\":-1,\"fileName\":\"g\"}"));
        // data before accept is dropped
        Sink w7 = new Sink(); Saft rx7 = new Saft(new Saft.Link() { public void ctrl(byte[] j) {} public void data(byte[] f) {} }, w7, null);
        rx7.onMessage(new byte[]{ 1, 2, 3 });
        ok("data without accepted setup dropped", w7.setup == null && w7.out.size() == 0);
        // receiver watchdog
        Sink w8 = new Sink(); List<String> s8 = Collections.synchronizedList(new ArrayList<>());
        Saft rx8 = new Saft(new Saft.Link() { public void ctrl(byte[] j) { s8.add(s(j)); } public void data(byte[] f) {} }, w8, null); rx8.watchdogMs = 300;
        rx8.onMessage(Saft.setupReq(1, "h", "/h", 4, "1", "2", 0));
        ok("no data for the watchdog period -> cancel-req 9", w8.done.await(3, TimeUnit.SECONDS) && !w8.ok && s8.contains("{\"msgId\":\"filetransfer-cancel-req\",\"reason\":9,\"fileName\":\"h\"}"));
        // complete-req for the wrong file -> result 1 reason 3
        List<String> s9 = Collections.synchronizedList(new ArrayList<>());
        Saft tx9 = new Saft(new Saft.Link() { public void ctrl(byte[] j) { s9.add(s(j)); } public void data(byte[] f) {} }, null, null);
        tx9.onMessage(Saft.completeReq("nope"));
        ok("complete-req in the wrong state -> result 1 reason 3", s9.get(0).equals("{\"msgId\":\"filetransfer-complete-rsp\",\"result\":1,\"reason\":3,\"fileName\":\"nope\"}"));
        // link lost after complete-req counts as success for the receiver
        Sink w10 = new Sink(); Saft rx10 = new Saft(new Saft.Link() { public void ctrl(byte[] j) {} public void data(byte[] f) {} }, w10, null); rx10.completeTimeoutMs = 60_000;
        rx10.onMessage(Saft.setupReq(1, "i", "/i", 2, "1", "2", 0)); rx10.onMessage(new byte[]{ 1, 5, 6 }); rx10.linkLost();
        ok("link closed after complete-req -> received ok", w10.done.await(1, TimeUnit.SECONDS) && w10.ok && Arrays.equals(w10.out.toByteArray(), new byte[]{ 5, 6 }));
        // two files queued: one at a time over the same connection
        Sink w11 = new Sink() { int n; final List<String> names = new ArrayList<>(); @Override public OutputStream onSetup(Saft.Setup s, int[] r) { names.add(s.fileName); return new ByteArrayOutputStream(); } };
        Pair p11 = new Pair(null, w11); Result ra = new Result(), rb = new Result();
        p11.a.send("one", "/one", new ByteArrayInputStream(new byte[5]), 5, "1", "2", 0, ra);
        p11.a.send("two", "/two", new ByteArrayInputStream(new byte[6]), 6, "1", "2", 0, rb);
        ok("queued files go one after another", ra.done.await(5, TimeUnit.SECONDS) && rb.done.await(5, TimeUnit.SECONDS) && ra.ok && rb.ok
            && p11.aCtrl.stream().filter(c -> c.contains("setup-req")).count() == 2);
        Result r12 = new Result(); p11.a.send("empty", "/e", new ByteArrayInputStream(new byte[0]), 0, "1", "2", 0, r12);
        ok("empty file refused locally", r12.done.await(1, TimeUnit.SECONDS) && !r12.ok && r12.reason == 3);

        // ---- review regressions
        Saft dead = new Saft(new Saft.Link() { public void ctrl(byte[] j) {} public void data(byte[] f) {} }, null, null);
        dead.linkLost(); Result r13 = new Result();
        dead.send("late", "/late", new ByteArrayInputStream(new byte[3]), 3, "1", "2", 0, r13);
        ok("send on a closed engine completes with 'connection lost' (no hang)", r13.done.await(2, TimeUnit.SECONDS) && !r13.ok && r13.reason == Saft.R_CONNECTION_LOST);
        boolean[] failOnce = { true }; Sink w14 = new Sink(); List<String> s14 = Collections.synchronizedList(new ArrayList<>());
        Saft rx14 = new Saft(new Saft.Link() { public void ctrl(byte[] j) throws Exception { if (failOnce[0]) { failOnce[0] = false; throw new IOException("link"); } s14.add(s(j)); } public void data(byte[] f) {} }, w14, null);
        rx14.onMessage(Saft.setupReq(1, "j", "/j", 4, "1", "2", 0));
        rx14.onMessage(Saft.setupReq(2, "k", "/k", 4, "1", "2", 0));
        ok("failed setup-rsp send does not leave the receiver busy", w14.done.getCount() == 0 && !s14.isEmpty() && s14.get(0).contains("\"result\":0") && s14.get(0).contains("\"fileName\":\"k\""));
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
    static final List<String> outQ = Collections.synchronizedList(new ArrayList<>());
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
