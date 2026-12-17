package io.github.nicosp.watchbridge.transport.secure;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * A clean-room WSM implementation in pure Java (no Samsung library), for protocol v2. It covers
 * first-pairing, the confirmation code, re-authentication from a stored key, and AppCipher v2 —
 * everything the app needs for a modern watch. The protocol was recovered by tracing Samsung's
 * own BoringSSL calls and verified byte for byte (docs/re/WSM-PROTOCOL.md); this class reimplements
 * it with Android's standard crypto, which is BoringSSL underneath, so there is no JNI and no
 * isolated process.
 *
 * It is NOT used for protocol v1, whose key schedule needs a secret table inside Samsung's
 * library; v1 watches keep using {@code WsmBlobCrypto}. The app chooses between the two
 * (Developer options); interoperability against the real library is checked by the sim-test.
 *
 * All state here is the handshake's own; the exported key to persist is the 32-byte session key,
 * not Samsung's 96-byte white-box blob.
 */
public final class JavaWsmCrypto implements WsmCrypto {
    private static final int COORD = 66, POINT = 1 + 2 * COORD;   // secp521r1: 66-byte coordinates, 133-byte point
    private static final byte NEW_NO_POPUP = 0;                   // message types (header [2][type][len])
    private static final byte COMMIT = 6, CHALLENGE = 0, SERVER_CHALLENGE = 1, RESPONSE = 2;
    private static final int REAUTH_FLAG = 0x80;
    private static final BigInteger CODE_MOD = BigInteger.valueOf(52).pow(6);

    private final String watchAddr, phoneAddr;
    private byte[] serverId, clientId;   // Samsung's order: server first. Phone as client: server = watch.
    private final SecureRandom random;
    private ECParameterSpec curve;
    private boolean serverRole;

    private KeyPair ephemeral;          // our key pair for this (re)handshake
    private byte[] ourPub, peerPub;     // 133-byte points
    private byte[] commitment;          // the peer's commitment (server role), to check against its key
    private byte[] z;                   // the current shared secret (66 bytes): fresh Z, or reauth Z'
    private byte[] sk;                   // the session key: in re-auth the stored key coming in, rotated out
    private byte[] pendingSk;           // SK' derived during re-auth, adopted on a good response
    private boolean reauth;

    public JavaWsmCrypto(String watchAddr, String phoneAddr) { this(watchAddr, phoneAddr, null); }
    /** Re-authentication: storedSk is what exportSessionKey returned last time (32 bytes). */
    public JavaWsmCrypto(String watchAddr, String phoneAddr, byte[] storedSk) {
        this(watchAddr, phoneAddr, storedSk, new SecureRandom());
    }
    JavaWsmCrypto(String watchAddr, String phoneAddr, byte[] storedSk, SecureRandom random) {
        this.watchAddr = watchAddr; this.phoneAddr = phoneAddr; this.random = random;
        this.sk = storedSk == null ? null : storedSk.clone();
        this.reauth = storedSk != null;
        this.serverId = watchAddr.getBytes(StandardCharsets.UTF_8);     // phone = client, watch = server
        this.clientId = phoneAddr.getBytes(StandardCharsets.UTF_8);
    }

    /** The watch's side for the simulated watch (sim-test, SIM_WSM=java): server role, watch's identities. */
    public static JavaWsmCrypto forSimulatedWatch(String watchAddr, String phoneAddr) {
        return forTestWatch(watchAddr, phoneAddr, new SecureRandom());
    }

    /** Test seam: an instance that plays the watch (server role, but the watch's identities). */
    static JavaWsmCrypto forTestWatch(String watchAddr, String phoneAddr, SecureRandom r) {
        JavaWsmCrypto w = new JavaWsmCrypto(watchAddr, phoneAddr, null, r);
        w.serverRole = true;                                            // generic server; identities stay (watch, phone)
        return w;
    }

    private byte[] sid() { return serverId; }
    private byte[] cid() { return clientId; }

    // ---------------------------------------------------------------- client role (fresh pairing)
    @Override public synchronized byte[] commitment() throws Exception {
        ephemeral = generateKey(); ourPub = encodePoint((ECPublicKey) ephemeral.getPublic());
        return frame(COMMIT, sha512(ourPub));                     // [2][6][67] SHA-512(our key)
    }

    @Override public synchronized byte[] serverChallenge(byte[] clientChallenge) throws Exception {
        // The watch's client-challenge is its public key; reply with ours and a MAC.
        peerPub = payload(clientChallenge, POINT);
        z = ecdh(ephemeral, peerPub);
        byte[] mac = hmacSha512(macKey1(z), concat(sid(), cid()));
        rememberSessionKey();                                     // client=phone, server=watch
        return frame(SERVER_CHALLENGE, concat(ourPub, mac));      // [2][1][200] our key | MAC1
    }

    @Override public synchronized void verifyResponse(byte[] clientResponse) throws Exception {
        byte[] got = payload(clientResponse, 64);
        if (!MessageDigest.isEqual(got, hmacSha512(macKey2(z), concat(cid(), sid()))))
            throw new SecurityException("WSM: the watch's response did not verify");
    }

    // ---------------------------------------------------------------- re-authentication (reconnect)
    @Override public synchronized byte[] reauthServerChallenge(byte[] clientChallenge) throws Exception {
        if (sk == null) throw new IllegalStateException("re-auth needs a stored session key");
        peerPub = payload(clientChallenge, POINT);               // the watch's ephemeral key
        ephemeral = generateKey(); ourPub = encodePoint((ECPublicKey) ephemeral.getPublic());
        z = ecdh(ephemeral, peerPub);
        byte[] mac = hmacSha512(reauthKey(sk, concat(sid(), cid())), concat(z, sid(), cid()));
        pendingSk = sessionKey(z, ourPub, peerPub);              // SK' for after a good response
        return frame((byte) (SERVER_CHALLENGE | REAUTH_FLAG), concat(ourPub, mac));
    }

    @Override public synchronized void reauthVerify(byte[] clientResponse) throws Exception {
        byte[] got = payload(clientResponse, 64);
        if (!MessageDigest.isEqual(got, hmacSha512(reauthKey(sk, concat(cid(), sid())), concat(z, cid(), sid()))))
            throw new SecurityException("WSM: the watch's re-auth response did not verify");
        sk = pendingSk; pendingSk = null;                        // the stored key rotates
    }

    // ---------------------------------------------------------------- server role (watch asked us to be server)
    @Override public synchronized void switchToServer() {
        serverRole = true; ephemeral = null; ourPub = peerPub = z = null;
        serverId = phoneAddr.getBytes(StandardCharsets.UTF_8);          // the phone is now the server
        clientId = watchAddr.getBytes(StandardCharsets.UTF_8);
    }

    @Override public synchronized byte[] serverClientChallenge(byte[] peerCommitment) throws Exception {
        commitment = payload(peerCommitment, 64);                // the watch's SHA-512(its key)
        ephemeral = generateKey(); ourPub = encodePoint((ECPublicKey) ephemeral.getPublic());
        return frame(CHALLENGE, ourPub);                         // [2][0][136] our key
    }

    @Override public synchronized byte[] serverClientResponse(byte[] serverChallenge) throws Exception {
        peerPub = payload(serverChallenge, POINT + 64);          // the watch's key | its MAC1
        byte[] peerKey = Arrays.copyOf(peerPub, POINT);
        byte[] peerMac = Arrays.copyOfRange(peerPub, POINT, POINT + 64);
        peerPub = peerKey;
        if (commitment != null && !MessageDigest.isEqual(commitment, sha512(peerKey)))
            throw new SecurityException("WSM: the watch's key did not match its commitment");
        z = ecdh(ephemeral, peerKey);
        if (!MessageDigest.isEqual(peerMac, hmacSha512(macKey1(z), concat(sid(), cid()))))
            throw new SecurityException("WSM: the watch's challenge did not verify");
        rememberSessionKey();
        return frame(RESPONSE, hmacSha512(macKey2(z), concat(cid(), sid())));
    }

    // ---------------------------------------------------------------- shared
    @Override public synchronized String confirmCode() throws Exception {
        return code(macKey2(z));                                  // from SHA-512(Z | S | C)
    }

    @Override public synchronized byte[] exportSessionKey() {
        if (sk == null) throw new IllegalStateException("no session key yet (handshake not finished)");
        return sk.clone();
    }

    @Override public synchronized CipherChannel openChannel(long providerId, long consumerId) throws Exception {
        byte[] appKey = hmacSha256(sk, concat(sk, le32(providerId), le32(consumerId)));
        return new AppCipherV2(appKey);
    }

    @Override public synchronized void close() {
        wipe(sk); wipe(pendingSk); wipe(z);
    }

    /** Test seam: a channel from a raw 32-byte app key (bypasses the handshake). */
    CipherChannel openChannelForTest(byte[] appKey) { return new AppCipherV2(appKey.clone()); }

    // client=phone, server=watch (or swapped in server role): SK = HMAC-SHA256(Z[:32], Z|Cpub|Spub|S|C)
    private void rememberSessionKey() throws Exception { sk = sessionKey(z, serverRole ? peerPub : ourPub, serverRole ? ourPub : peerPub); }
    private byte[] sessionKey(byte[] zz, byte[] clientPub, byte[] serverPub) throws Exception {
        return hmacSha256(Arrays.copyOf(zz, 32), concat(zz, clientPub, serverPub, sid(), cid()));
    }
    private byte[] macKey1(byte[] zz) throws Exception { return Arrays.copyOf(sha512(concat(zz, new byte[16], sid(), cid())), 32); }
    private byte[] macKey2(byte[] zz) throws Exception { return Arrays.copyOf(sha512(concat(zz, sid(), cid())), 32); }
    private static byte[] reauthKey(byte[] sk, byte[] ids) throws Exception { return Arrays.copyOf(sha512(concat(sk, ids)), 32); }

    /** The 6-letter confirmation code from a 32-byte key (docs/re/WSM-PROTOCOL.md). */
    static String code(byte[] key32) {
        BigInteger r = new BigInteger(1, key32).mod(CODE_MOD);
        byte[] be = r.toByteArray();
        if (be.length > 1 && be[0] == 0) be = Arrays.copyOfRange(be, 1, be.length);   // strip sign byte
        long x = 0;                                                                    // the big-endian bytes read back little-endian
        for (int i = 0; i < 8 && i < be.length; i++) x |= (be[i] & 0xFFL) << (8 * i);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            int d = (int) Long.remainderUnsigned(x, 52);
            if (d > 25) d += 6;                                  // the library's quirk: it subtracts the adjusted digit
            s.append((char) (0x41 + d));
            x = Long.divideUnsigned(x - d, 52);
        }
        return s.toString();
    }

    // ---------------------------------------------------------------- AppCipher v2
    private final class AppCipherV2 implements CipherChannel {
        private final SecretKeySpec aes; private final byte[] key; private int counter;
        AppCipherV2(byte[] key) { this.key = key; this.aes = new SecretKeySpec(key, "AES"); }
        @Override public byte[] encrypt(byte[] plain) {
            try {
                byte[] iv = new byte[16]; random.nextBytes(iv);
                byte[] body = gcmKeystream(iv, plain);
                byte[] ctr = le32(counter++ & 0xFFFFFFFFL);
                byte[] mac = hmacSha512(key, concat(iv, body, ctr));
                return concat(iv, body, ctr, mac);
            } catch (Exception e) { throw new RuntimeException("AppCipher encrypt", e); }
        }
        @Override public byte[] decrypt(byte[] c) {
            try {
                if (c.length < 16 + 4 + 64) throw new SecurityException("AppCipher: short frame");
                byte[] iv = Arrays.copyOf(c, 16);
                byte[] body = Arrays.copyOfRange(c, 16, c.length - 68);
                byte[] tail = Arrays.copyOfRange(c, c.length - 68, c.length);       // counter(4) | mac(64)
                byte[] mac = hmacSha512(key, concat(iv, body, Arrays.copyOf(tail, 4)));
                if (!MessageDigest.isEqual(mac, Arrays.copyOfRange(tail, 4, 68)))
                    throw new SecurityException("AppCipher: MAC check failed");
                return gcmKeystream(iv, body);                                       // GCM keystream is symmetric
            } catch (Exception e) { throw new RuntimeException("AppCipher decrypt", e); }
        }
        // AES-256 in GCM's counter mode with a 16-byte IV, tag dropped. Encrypting the ciphertext
        // body with the same key and IV reverses it (the keystream depends only on key and IV).
        private byte[] gcmKeystream(byte[] iv, byte[] in) throws Exception {
            Cipher gcm = Cipher.getInstance("AES/GCM/NoPadding");
            gcm.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, iv));
            byte[] out = gcm.doFinal(in);
            return Arrays.copyOf(out, in.length);                                    // drop the 16-byte tag
        }
        @Override public void close() { wipe(key); }
    }

    // ---------------------------------------------------------------- crypto helpers
    private synchronized ECParameterSpec curve() throws Exception {
        if (curve == null) {
            AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
            p.init(new ECGenParameterSpec("secp521r1"));
            curve = p.getParameterSpec(ECParameterSpec.class);
        }
        return curve;
    }
    private KeyPair generateKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp521r1"), random);
        KeyPair kp = g.generateKeyPair();
        curve = ((ECPublicKey) kp.getPublic()).getParams();
        return kp;
    }
    private byte[] ecdh(KeyPair own, byte[] peerPoint) throws Exception {
        ECPoint w = decodePoint(peerPoint);
        ECPublicKey peer = (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, curve()));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(own.getPrivate());
        ka.doPhase(peer, true);
        return leftPad(ka.generateSecret(), COORD);              // the x coordinate, 66 bytes
    }
    private static byte[] encodePoint(ECPublicKey k) {
        ECPoint w = k.getW();
        byte[] out = new byte[POINT]; out[0] = 0x04;
        System.arraycopy(leftPad(toUnsigned(w.getAffineX()), COORD), 0, out, 1, COORD);
        System.arraycopy(leftPad(toUnsigned(w.getAffineY()), COORD), 0, out, 1 + COORD, COORD);
        return out;
    }
    private static ECPoint decodePoint(byte[] p) {
        if (p.length != POINT || p[0] != 0x04) throw new IllegalArgumentException("not a 133-byte uncompressed point");
        return new ECPoint(new BigInteger(1, Arrays.copyOfRange(p, 1, 1 + COORD)),
                           new BigInteger(1, Arrays.copyOfRange(p, 1 + COORD, POINT)));
    }

    private static byte[] sha512(byte[] b) throws Exception { return MessageDigest.getInstance("SHA-512").digest(b); }
    private static byte[] hmacSha512(byte[] key, byte[] data) throws Exception { return hmac("HmacSHA512", key, data); }
    private static byte[] hmacSha256(byte[] key, byte[] data) throws Exception { return hmac("HmacSHA256", key, data); }
    private static byte[] hmac(String alg, byte[] key, byte[] data) throws Exception {
        Mac m = Mac.getInstance(alg); m.init(new SecretKeySpec(key, alg)); return m.doFinal(data);
    }

    // ---------------------------------------------------------------- bytes
    private static byte[] frame(byte type, byte[] body) {
        byte[] out = new byte[3 + body.length];
        out[0] = 2; out[1] = type; out[2] = (byte) (3 + body.length);
        System.arraycopy(body, 0, out, 3, body.length);
        return out;
    }
    private static byte[] payload(byte[] msg, int expectLen) {
        if (msg.length < 3 + expectLen) throw new IllegalArgumentException("WSM message too short");
        return Arrays.copyOfRange(msg, 3, 3 + expectLen);
    }
    private static byte[] concat(byte[]... parts) {
        int n = 0; for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n]; int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }
    private static byte[] le32(long v) { return new byte[]{ (byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24) }; }
    private static byte[] leftPad(byte[] b, int n) {
        if (b.length == n) return b;
        byte[] out = new byte[n];
        System.arraycopy(b, Math.max(0, b.length - n), out, Math.max(0, n - b.length), Math.min(b.length, n));
        return out;
    }
    private static byte[] toUnsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        return (b.length > 1 && b[0] == 0) ? Arrays.copyOfRange(b, 1, b.length) : b;
    }
    private static void wipe(byte[] b) { if (b != null) Arrays.fill(b, (byte) 0); }
}
