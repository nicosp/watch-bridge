package com.sec.android.WSM;

/** Minimal SERVER-side WSM wrapper, used only on a role switch (watch asks the
 *  phone to be the server). Mirrors the client but server-role. */
public final class Server {
    private final ServerNative sn = new ServerNative();
    private long id;

    public Server(String serverID, String clientID) {
        if (serverID == null || clientID == null) throw new WSMException("Server: null id");
        id = sn.init(serverID, clientID);
        if (id <= 0) throw new WSMException("Server.init rc=" + id);
    }
    private int ver() { return Common.get_current_protocol_version(); }

    /** buf must be the challenge-output size (136 for v2) and hold the peer's
     *  commitment at the front; native overwrites it with the client-challenge. */
    public AuthPacket generateClientChallenge(byte[] buf) {
        if (sn.generateClientChallenge(id, buf) <= 0) throw new WSMException("generateClientChallenge");
        return new AuthPacket(buf);
    }
    public AuthPacket checkAndGenerateClientResponse(AuthPacket serverChallenge) {
        int n = (ver() == 1) ? 35 : 67;
        byte[] out = new byte[n];
        if (sn.checkAndGenerateClientResponse(id, serverChallenge.getPayload(), out) <= 0)
            throw new WSMException("checkAndGenerateClientResponse");
        return new AuthPacket(out);
    }
    public String generateConfirmMessage() {
        StringBuilder sb = new StringBuilder();
        if (sn.generateConfirmMessage(id, sb) <= 0) throw new WSMException("generateConfirmMessage");
        return sb.toString();
    }
    public ESAPKey getESAPKey() {
        byte[] b = new byte[96];
        if (sn.getESAPKey(id, b) <= 0) throw new WSMException("getESAPKey");
        return new ESAPKey(b);
    }
    public long getID() { return id; }
    public void destroy() { sn.destroy(id); }
}
