package com.sec.android.WSM;

/** The exported WSM session key (ESAP key). Persist it (encrypted at rest) after
 *  a fresh pairing, and feed it back via Client(serverID, clientID, ESAPKey) to
 *  RE-AUTHENTICATE on reconnect instead of a full fresh handshake. */
public final class ESAPKey {
    private final byte[] key;
    public ESAPKey(byte[] k) { key = (k == null) ? new byte[0] : k.clone(); }
    public byte[] toByteArray() { return key.clone(); }
}
