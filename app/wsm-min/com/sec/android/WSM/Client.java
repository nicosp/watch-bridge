package com.sec.android.WSM;

/**
 * Minimal CLIENT-side WSM wrapper — only the 4-step handshake + confirm + id,
 * which is all WsmBlobCrypto needs. No key export (getESAPKey/getWSMEncKey),
 * no re-auth — those blob entry points are intentionally not used.
 */
public class Client {
    private final ClientNative cn = new ClientNative();
    private long id;

    private boolean isKeyUpdate;

    /** Fresh pairing. */
    public Client(String serverID, String clientID) {
        if (serverID == null || clientID == null) throw new WSMException("Client: null id");
        id = cn.init(serverID, clientID);
        if (id <= 0) throw new WSMException("Client.init rc=" + id);
    }
    /** Re-authentication from a stored ESAP key (fast reconnect). */
    public Client(String serverID, String clientID, ESAPKey esapKey) {
        if (serverID == null || clientID == null || esapKey == null) throw new WSMException("Client: null arg");
        id = cn.init(serverID, clientID, esapKey.toByteArray());
        if (id <= 0) throw new WSMException("Client.init(ESAPKey) rc=" + id);
    }
    private int ver() { return Common.get_current_protocol_version(); }

    public AuthPacket generateCommitment() {
        byte[] b = new byte[67];
        if (cn.generateCommitment(id, b) <= 0) throw new WSMException("generateCommitment");
        return new AuthPacket(b);
    }
    public AuthPacket checkAndGenerateServerChallenge(AuthPacket clientChallenge) {
        int n = (ver() == 1) ? 102 : 200;
        byte[] out = new byte[n];
        if (cn.checkAndGenerateServerChallenge(id, clientChallenge.getPayload(), out) <= 0)
            throw new WSMException("checkAndGenerateServerChallenge");
        return new AuthPacket(out);
    }
    public void checkClientResponse(AuthPacket clientResponse) {
        int rc = cn.checkClientResponse(id, clientResponse.getPayload());
        if (rc == -1) throw new WSMException("checkClientResponse: HMAC mismatch (auth failed)");
        if (rc <= 0)  throw new WSMException("checkClientResponse rc=" + rc);
    }
    public String generateConfirmMessage() {
        StringBuilder sb = new StringBuilder();
        if (cn.generateConfirmMessage(id, sb) <= 0) throw new WSMException("generateConfirmMessage");
        return sb.toString();
    }
    // --- reconnect / re-auth ---
    public ESAPKey getESAPKey() {
        byte[] b = new byte[96];                 // WSM_SO_ESAP_KEY_SIZE_EX
        if (cn.getESAPKey(id, b) <= 0) throw new WSMException("getESAPKey");
        return new ESAPKey(b);
    }
    public AuthPacket recheckAndGenerateServerChallenge(AuthPacket clientChallenge) {
        int max = (ver() == 1) ? 100 : 200;
        byte[] bArr = new byte[max];
        int rc = cn.recheckAndGenerateServerChallenge(id, clientChallenge.getPayload(), bArr);
        if (rc <= 0) throw new WSMException("recheckAndGenerateServerChallenge rc=" + rc);
        if (rc == 2) {                            // key-update variant (full-length)
            if ((bArr[2] & 255) == max) { isKeyUpdate = true; return new AuthPacket(bArr); }
            throw new WSMException("recheck keyupdate length");
        }
        int n = (ver() == 1) ? 51 : 99;           // REAUTH_SERVER_CHALLENGE_LEN
        if ((bArr[2] & 255) == n) {
            isKeyUpdate = false;
            byte[] b2 = new byte[n]; System.arraycopy(bArr, 0, b2, 0, n);
            return new AuthPacket(b2);
        }
        throw new WSMException("recheck length");
    }
    public void recheckClientResponse(AuthPacket clientResponse) {
        if (cn.recheckClientResponse(id, clientResponse.getPayload()) <= 0)
            throw new WSMException("recheckClientResponse");
    }
    public boolean isKeyUpdate() { return isKeyUpdate; }

    public long getID() { return id; }
    public void destroy() { cn.destroy(id); }
}
