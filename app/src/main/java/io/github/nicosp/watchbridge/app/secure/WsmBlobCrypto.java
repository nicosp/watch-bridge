package io.github.nicosp.watchbridge.app.secure;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.CipherChannel;

import com.sec.android.WSM.AppCipher;
import com.sec.android.WSM.AuthPacket;
import com.sec.android.WSM.Client;
import com.sec.android.WSM.Common;
import com.sec.android.WSM.ESAPKey;
import com.sec.android.WSM.Server;

import java.util.Arrays;

/**
 * The ONLY class in the app that references the JNI-locked blob
 * (com.sec.android.WSM / libwsm2.so). Constructing it is what first loads the
 * native library — and SapConnection constructs it ONLY when the watch demands
 * authMode==3. On authMode==0 this class is never instantiated and the blob is
 * never loaded.
 *
 * Holds the CLIENT role normally; switches to the SERVER role only if the watch
 * requests a role switch during auth (authType==1). All WSM entry points are
 * reached through this one class.
 */
/* Identities (Samsung SASecurityUtil): watchAddr = the REMOTE identity = the watch's peer id
 * (peer-description unique id) when the negotiated version >= 770, else its BT address;
 * phoneAddr = BluetoothAdapter.getAddress() (02:00:00:00:00:00 on non-Samsung phones,
 * exactly what Samsung's Accessory Service uses there). */
public final class WsmBlobCrypto implements WsmCrypto {
    private final String watchAddr, phoneAddr;
    private Client client;     // active in client role
    private Server server;     // active after switchToServer()
    private byte[] esap;       // session key, finalized after auth (Samsung updateEsapKey)

    /** Fresh pairing (client role). protocolVersion: 1 (old watches, watch starts)
     *  or 2 (commitment first) — from SapConnection.authProtocolVersion(). */
    public WsmBlobCrypto(String watchAddr, String phoneAddr, int protocolVersion) {
        this.watchAddr = watchAddr; this.phoneAddr = phoneAddr;
        Common.set_protocol_version(protocolVersion);
        this.client = new Client(watchAddr, phoneAddr);   // loads libwsm2 here, lazily
    }
    /** Re-authentication from a previously exported session key (fast reconnect). */
    public WsmBlobCrypto(String watchAddr, String phoneAddr, byte[] storedKey, int protocolVersion) {
        this.watchAddr = watchAddr; this.phoneAddr = phoneAddr;
        Common.set_protocol_version(protocolVersion);
        this.client = new Client(watchAddr, phoneAddr, new ESAPKey(storedKey));
    }
    public WsmBlobCrypto(String watchAddr, String phoneAddr) { this(watchAddr, phoneAddr, 2); }
    /** Loads the library and makes one harmless call. Throws if it can't load. */
    public static int selfTest() { return Common.get_current_protocol_version(); }
    /** The user-added libwsm2.so as an open descriptor (isolated WSM process; see WsmService). */
    public static void useEngineFd(int fd) { com.sec.android.WSM.Loader.useEngineFd(fd); }

    // --- client role ---
    @Override public byte[] commitment() { return client.generateCommitment().getPayload(); }
    @Override public byte[] serverChallenge(byte[] clientChallenge) {
        return client.checkAndGenerateServerChallenge(new AuthPacket(clientChallenge)).getPayload();
    }
    @Override public void verifyResponse(byte[] clientResponse) {
        client.checkClientResponse(new AuthPacket(clientResponse));
        finalizeSession();
    }

    /** Samsung's FSMs call updateEsapKey() (getESAPKey) right after auth on BOTH
     *  roles before the session is CONFIRMED; createAppKey fails (rc=0) without it. */
    private void finalizeSession() {
        esap = (server != null ? server.getESAPKey() : client.getESAPKey()).toByteArray();
    }
    @Override public byte[] exportSessionKey() {
        if (esap == null) finalizeSession();
        return esap.clone();
    }
    @Override public byte[] reauthServerChallenge(byte[] clientChallenge) {
        return client.recheckAndGenerateServerChallenge(new AuthPacket(clientChallenge)).getPayload();
    }
    @Override public void reauthVerify(byte[] clientResponse) {
        client.recheckClientResponse(new AuthPacket(clientResponse));
        finalizeSession();
    }

    // --- role switch -> server role ---
    @Override public void switchToServer() {
        if (client != null) { try { client.destroy(); } catch (Throwable ignored) {} client = null; }
        // Samsung SASecurityUtil.getServerDetails: new Server(localAddress, remoteAddress) — the SERVER's
        // identity comes first (Client(remote, local) on the other side). As server, that is the phone.
        server = new Server(phoneAddr, watchAddr);
    }
    @Override public byte[] serverClientChallenge(byte[] commitment) {
        // The challenge is built in place: 136 bytes after the commitment in v2; in v1 there is no
        // commitment and the challenge is 70 bytes (re/wsm-cli, FINDINGS §65). The buffer must be exactly
        // the challenge's size, because AuthPacket checks its length byte against the array.
        int n = Common.get_current_protocol_version() == 1 ? 70 : 136;
        byte[] buf = new byte[n];
        if (commitment != null) System.arraycopy(commitment, 0, buf, 0, Math.min(commitment.length, n));
        return server.generateClientChallenge(buf).getPayload();
    }
    @Override public byte[] serverClientResponse(byte[] serverChallenge) {
        byte[] r = server.checkAndGenerateClientResponse(new AuthPacket(serverChallenge)).getPayload();
        finalizeSession();
        return r;
    }

    @Override public String confirmCode() {
        return (server != null) ? server.generateConfirmMessage() : client.generateConfirmMessage();
    }

    @Override public CipherChannel openChannel(long providerId, long consumerId) {
        final AppCipher cipher = (server != null)
            ? new AppCipher(server, providerId, new long[]{ consumerId })
            : new AppCipher(client, providerId, new long[]{ consumerId });
        return new CipherChannel() {
            @Override public byte[] encrypt(byte[] plain) {
                byte[] buf = new byte[plain.length + 128];
                System.arraycopy(plain, 0, buf, 0, plain.length);
                int n = cipher.encrypt(buf, 0, plain.length);
                return Arrays.copyOf(buf, n);
            }
            @Override public byte[] decrypt(byte[] c) {
                byte[] buf = Arrays.copyOf(c, c.length);
                int n = cipher.decrypt(buf, 0, c.length);
                return Arrays.copyOf(buf, n);
            }
            @Override public void close() { try { cipher.destroy(); } catch (Throwable ignored) {} }
        };
    }

    @Override public void close() {
        try { if (client != null) client.destroy(); } catch (Throwable ignored) {}
        try { if (server != null) server.destroy(); } catch (Throwable ignored) {}
    }
}
