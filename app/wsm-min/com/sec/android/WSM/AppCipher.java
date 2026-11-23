package com.sec.android.WSM;

/** Minimal client-side AppCipher: derive the per-channel app key from the shared
 *  session, then in-place encrypt/decrypt. Server constructor and the
 *  nonce/wrap methods are omitted — the app never needs them. */
public final class AppCipher {
    private final AppCipherNative an = new AppCipherNative();
    private long appID;

    public AppCipher(Client client, long providerId, long[] consumerIds) {
        this(client == null ? 0 : client.getID(), providerId, consumerIds, "Client");
    }
    public AppCipher(Server server, long providerId, long[] consumerIds) {
        this(server == null ? 0 : server.getID(), providerId, consumerIds, "Server");
    }
    private AppCipher(long wsmId, long providerId, long[] consumerIds, String role) {
        if (wsmId == 0 || providerId == 0 || consumerIds == null)
            throw new WSMException("AppCipher: bad args (" + role + ")");
        int[] c = new int[consumerIds.length];
        for (int i = 0; i < consumerIds.length; i++) c[i] = (int) consumerIds[i];
        appID = an.createAppKey(wsmId, (int) providerId, c, consumerIds.length);
        if (appID <= 0) throw new WSMException("createAppKey rc=" + appID);
    }
    /** In-place; returns new length. */
    public int encrypt(byte[] buf, int off, int len) {
        int r = (int) an.encrypt(appID, buf, off, len);
        if (r <= 0) throw new WSMException("encrypt rc=" + r);
        return r;
    }
    public int decrypt(byte[] buf, int off, int len) {
        int r = (int) an.decrypt(appID, buf, off, len);
        if (r <= 0) throw new WSMException("decrypt rc=" + r);
        return r;
    }
    public void destroy() { an.destroyAppKey(appID); }
}
