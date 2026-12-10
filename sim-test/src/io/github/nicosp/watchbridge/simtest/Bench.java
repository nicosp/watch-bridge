package io.github.nicosp.watchbridge.simtest;

import android.content.Context;
import android.util.Log;

import io.github.nicosp.watchbridge.app.secure.RemoteWsmCrypto;
import io.github.nicosp.watchbridge.app.secure.WsmBlobCrypto;
import io.github.nicosp.watchbridge.transport.secure.CipherChannel;
import io.github.nicosp.watchbridge.transport.secure.JavaWsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

import java.util.Arrays;
import java.util.Locale;

/**
 * Cost of running Samsung's WSM library in the isolated process (RemoteWsmCrypto) compared with
 * loading it in the app's own process (WsmBlobCrypto), as the app did before. The "watch" side is
 * always in-process here. Results go to the log (tag WBBENCH); sim-test/bench.sh adds memory figures
 * from dumpsys at the BENCH_MEM_* markers.
 */
final class Bench {
    private static final String T = "WBBENCH";
    private static final String WATCH = "11111111-2222-3333-4444-555555555555", PHONE = SimWatch.PHONE;
    private static final int[] SIZES = { 64, 1024, 4096 };
    private static final int N = 2000, WARMUP = 200;

    static void run(Context ctx) {
        try {
            mark("BENCH_MEM_A", "nothing loaded");

            long t0 = System.nanoTime();
            WsmBlobCrypto first = new WsmBlobCrypto(WATCH, PHONE, 2);       // loads the library in this process
            log("in-process: first use (library load + session) %.1f ms", ms(t0));
            first.close();
            mark("BENCH_MEM_B", "library loaded in the app process");

            Pair local = handshake(() -> new WsmBlobCrypto(WATCH, PHONE, 2), "in-process");
            crypt(local, "in-process");
            local.close();

            // the open-source WSM (JavaWsmCrypto) as the phone, against Samsung's library as the watch:
            // proves interop, and times it against the library (no process, no JNI).
            Pair java = handshake(() -> new JavaWsmCrypto(WATCH, PHONE), "open-source Java");
            crypt(java, "open-source Java");
            java.close();
            log("open-source Java interop with Samsung's library: OK");

            // isolated: cold start (process + library + session), several times
            for (int i = 1; i <= 5; i++) {
                Thread.sleep(2500);                                          // let the previous process end
                long s = System.nanoTime();
                RemoteWsmCrypto r = new RemoteWsmCrypto(ctx, null, WATCH, PHONE, null, 2);
                log("isolated: cold start %d (start process, load library, session) %.1f ms", i, ms(s));
                r.close();
            }
            Thread.sleep(2500);
            Pair remote = handshake(() -> new RemoteWsmCrypto(ctx, null, WATCH, PHONE, null, 2), "isolated");
            mark("BENCH_MEM_C", "isolated process running, session open");
            crypt(remote, "isolated");
            remote.close();
            log("BENCH_DONE");
        } catch (Throwable e) { Log.e(T, "BENCH FAIL: " + e, e); }
    }

    interface Maker { WsmCrypto make() throws Exception; }
    static final class Pair {
        WsmCrypto phone; WsmBlobCrypto watch; CipherChannel pc, wc;
        void close() { pc.close(); wc.close(); phone.close(); watch.close(); }
    }

    /** Fresh WSM v2 handshake: phone = client (made by m), watch = server (in-process), as SimWatch. */
    private static Pair handshake(Maker m, String what) throws Exception {
        Pair p = new Pair();
        long t = System.nanoTime();
        p.phone = m.make();
        p.watch = new WsmBlobCrypto(PHONE, WATCH, 2); p.watch.switchToServer();
        long made = System.nanoTime();
        byte[] cc = p.watch.serverClientChallenge(p.phone.commitment());
        byte[] resp = p.watch.serverClientResponse(p.phone.serverChallenge(cc));
        p.phone.verifyResponse(resp);
        if (!p.phone.confirmCode().equals(p.watch.confirmCode())) throw new IllegalStateException("confirm codes differ");
        log("%s: session %.1f ms, handshake %.2f ms", what, (made - t) / 1e6, ms(made));
        p.pc = p.phone.openChannel(1000, 2000); p.wc = p.watch.openChannel(1000, 2000);
        return p;
    }

    /** Phone-side encrypt and decrypt per message, after a warm-up; each result checked by the other side. */
    private static void crypt(Pair p, String what) {
        for (int size : SIZES) {
            byte[] plain = new byte[size]; Arrays.fill(plain, (byte) 0x5a);
            for (int i = 0; i < WARMUP; i++) { byte[] c = p.pc.encrypt(plain); p.wc.decrypt(c); }
            byte[][] out = new byte[N][];
            long t = System.nanoTime();
            for (int i = 0; i < N; i++) out[i] = p.pc.encrypt(plain);
            double enc = (System.nanoTime() - t) / 1e3 / N;
            for (byte[] c : out) if (!Arrays.equals(p.wc.decrypt(c), plain)) throw new IllegalStateException("decrypt mismatch");

            for (int i = 0; i < WARMUP; i++) p.pc.decrypt(p.wc.encrypt(plain));
            byte[][] in = new byte[N][];
            for (int i = 0; i < N; i++) in[i] = p.wc.encrypt(plain);
            t = System.nanoTime();
            for (int i = 0; i < N; i++) if (p.pc.decrypt(in[i]).length != size) throw new IllegalStateException("bad length");
            double dec = (System.nanoTime() - t) / 1e3 / N;
            log("%s: %5d B  encrypt %7.1f us  decrypt %7.1f us  (per message, n=%d)", what, size, enc, dec, N);
        }
    }

    private static void mark(String marker, String what) throws InterruptedException {
        Runtime.getRuntime().gc(); Thread.sleep(300); Runtime.getRuntime().gc();   // measure the library, not garbage
        Log.i(T, marker + " pid=" + android.os.Process.myPid() + " (" + what + ")");
        Thread.sleep(5000);                                                  // bench.sh reads dumpsys meanwhile
    }
    private static double ms(long since) { return (System.nanoTime() - since) / 1e6; }
    private static void log(String f, Object... a) { Log.i(T, String.format(Locale.ROOT, f, a)); }
}
