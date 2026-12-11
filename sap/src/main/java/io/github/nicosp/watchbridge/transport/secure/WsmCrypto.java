package io.github.nicosp.watchbridge.transport.secure;

/**
 * The ENTIRE surface the app uses from Samsung's JNI-locked blob (libwsm2.so),
 * behind one interface. The rest of the app depends only on this — never on
 * com.sec.android.WSM. Benefits:
 *   - the blob is loaded ONLY when a WsmCrypto impl that uses it is instantiated,
 *     which happens ONLY on the authMode==3 (secure) path (see SapConnection);
 *   - a future clean-room WSM reimplementation can replace WsmBlobCrypto with
 *     zero changes elsewhere;
 *   - authMode==0 watches run the whole app with the blob never loaded.
 *
 * This is the "bare minimum" use of the locked binary: 4 handshake calls + a
 * per-channel cipher, nothing else (no key export, no server/re-auth paths).
 */
public interface WsmCrypto {
    /** 1. our commitment (AUTHINIT body). */
    byte[] commitment() throws Exception;
    /** 2->3. given the watch's client-challenge, return our server-challenge. */
    byte[] serverChallenge(byte[] clientChallenge) throws Exception;
    /** 4. verify the watch's client-response (throws on auth failure). */
    void verifyResponse(byte[] clientResponse) throws Exception;
    /** short confirmation code (for logs / optional user confirm). */
    String confirmCode() throws Exception;
    /** per-service AppCipher for the shared session key. */
    CipherChannel openChannel(long providerId, long consumerId) throws Exception;

    // --- reconnect: export after fresh auth, re-auth from the stored key ---
    /** After a successful fresh handshake, the session key to persist (encrypted
     *  at rest) so the next connect can re-auth instead of re-pairing. */
    byte[] exportSessionKey() throws Exception;
    /** RE-AUTH step: the watch (server) sends the client-challenge first on
     *  reconnect; return our server-challenge. (Impl built from a stored key.) */
    byte[] reauthServerChallenge(byte[] clientChallenge) throws Exception;
    /** RE-AUTH verify: check the watch's response (throws on failure). */
    void reauthVerify(byte[] clientResponse) throws Exception;

    // --- role switch: the watch (authType==1) asks us (client) to become server ---
    /** Re-create as the SERVER role for this connection. */
    void switchToServer() throws Exception;
    /** Server step: given the peer's commitment, return the client-challenge. */
    byte[] serverClientChallenge(byte[] commitment) throws Exception;
    /** Server step: given the peer's server-challenge, return the client-response. */
    byte[] serverClientResponse(byte[] serverChallenge) throws Exception;

    void close();
}
