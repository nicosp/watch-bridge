package io.github.nicosp.watchbridge.transport.secure;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * The pure-Java WSM (JavaWsmCrypto): known-answer vectors from the verified model (re/wsm_model.py)
 * for the confirmation code and AppCipher v2, and a full fresh-pairing handshake run between a
 * client and a server instance. Re-authentication follows the model that matched the library
 * byte for byte (re/wsm_model.py, wsmcli reauth); it is not run against the library here.
 */
public class JavaWsmCryptoTests {
    static int pass, fail;
    static void ok(String what, boolean c) { if (c) pass++; else fail++; System.out.println((c ? "  PASS " : "  FAIL ") + what); }
    static byte[] hex(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x & 0xFF)); return s.toString(); }

    public static void main(String[] a) throws Exception {
        // 1. confirmation code (JavaWsmCrypto.code vs the model)
        ok("code: all-zero key -> AAAAAA", JavaWsmCrypto.code(hex("0000000000000000000000000000000000000000000000000000000000000000")).equals("AAAAAA"));
        ok("code: 00..1f -> BQwqpl", JavaWsmCrypto.code(hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")).equals("BQwqpl"));
        ok("code: all-ff -> BxScML", JavaWsmCrypto.code(hex("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")).equals("BxScML"));
        ok("code: sha256(\"wsm\") -> wsecqt", JavaWsmCrypto.code(hex("8939c757bbcf296675094b8c395fa4b33ba1ed5be8d7d67fcb74752ebb7e2b5b")).equals("wsecqt"));

        // 2. AppCipher v2 against the model's vector (same key for AES and HMAC; iv | body | counter | mac)
        byte[] key = hex("134043b392d518680e5d2b1ee00b0ab099bd4d526b919298f9ca8c75ae7eb73a");
        byte[] iv = hex("000102030405060708090a0b0c0d0e0f");
        byte[] pt = hex("6865616c7468207061796c6f61642121");
        byte[] expect = hex("000102030405060708090a0b0c0d0e0f73476f62cd6e80e84aba10540162c86307000000077e7d9ce847955e74e6235a12c81b28f661cda87a8fc375b3e86ceb2cf83c38d21bed76cf2a1aea8fef3b8daf0a4c8aafce691d33932956017f3a46b79f3dde");
        // fixed IV and counter=7 for the vector
        CipherChannel vec = new JavaWsmCrypto("W", "P").openChannelForTest(key);
        byte[] frame = vec.encrypt(pt);   // random IV; so instead check decrypt of the known frame and the body math
        ok("AppCipher v2: decrypt the model's frame -> plaintext", Arrays.equals(vec.decrypt(expect), pt));
        ok("AppCipher v2: a fresh encrypt round-trips", Arrays.equals(vec.decrypt(frame), pt));
        byte[] tampered = expect.clone(); tampered[20] ^= 1;
        boolean rejected; try { vec.decrypt(tampered); rejected = false; } catch (RuntimeException e) { rejected = true; }
        ok("AppCipher v2: a flipped bit is rejected (MAC)", rejected);
        ok("AppCipher v2: random IV each message (not deterministic)", !Arrays.equals(vec.encrypt(pt), vec.encrypt(pt)));

        // 3. a full fresh handshake: phone (client) against a watch (server)
        SecureRandom r = new SecureRandom();
        String watch = "34:14:5F:00:11:22", phone = "AA:BB:CC:DD:EE:FF";
        JavaWsmCrypto ph = new JavaWsmCrypto(watch, phone);
        JavaWsmCrypto wa = JavaWsmCrypto.forTestWatch(watch, phone, r);
        byte[] m1 = ph.commitment();
        ok("commitment: [2][6][67]", m1.length == 67 && m1[0] == 2 && m1[1] == 6 && (m1[2] & 0xFF) == 67);
        byte[] m2 = wa.serverClientChallenge(m1);
        ok("watch challenge: [2][0][136]", m2.length == 136 && m2[1] == 0);
        byte[] m3 = ph.serverChallenge(m2);
        ok("phone server-challenge: [2][1][200]", m3.length == 200 && m3[1] == 1);
        byte[] m4 = wa.serverClientResponse(m3);
        ok("watch response: [2][2][67]", m4.length == 67 && m4[1] == 2);
        ph.verifyResponse(m4);
        ok("both sides agree on the confirmation code", ph.confirmCode().equals(wa.confirmCode()) && ph.confirmCode().length() == 6);
        ok("both sides derive the same session key", Arrays.equals(ph.exportSessionKey(), wa.exportSessionKey()));

        // the session's channels interoperate both ways
        CipherChannel pc = ph.openChannel(1, 2), wc = wa.openChannel(1, 2);
        byte[] msg = "hello from the phone".getBytes();
        ok("phone -> watch message decrypts", Arrays.equals(wc.decrypt(pc.encrypt(msg)), msg));
        byte[] back = "watch reply".getBytes();
        ok("watch -> phone message decrypts", Arrays.equals(pc.decrypt(wc.encrypt(back)), back));
        ok("a tampered app message is rejected", tamperRejected(pc, wc, msg));

        // a wrong-key channel cannot read it
        JavaWsmCrypto other = new JavaWsmCrypto(watch, phone);
        other.commitment(); // just to have a (different) session key via a second full run would be heavy; use a random key channel
        boolean wrong; try { wrong = !Arrays.equals(other.openChannelForTest(new byte[32]).decrypt(pc.encrypt(msg)), msg); } catch (RuntimeException e) { wrong = true; }
        ok("a different key does not decrypt", wrong);

        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static boolean tamperRejected(CipherChannel enc, CipherChannel dec, byte[] msg) {
        byte[] c = enc.encrypt(msg); c[18] ^= 0x40;
        try { dec.decrypt(c); return false; } catch (RuntimeException e) { return true; }
    }
}
