package com.sec.android.WSM;

/**
 * Minimal CLIENT-side JNI surface to libwsm2 — only the handshake methods the
 * phone actually calls. (Full set, server role, key export and re-auth are NOT
 * declared, so the app binds the bare minimum of the locked binary.)
 * Package MUST remain com.sec.android.WSM — JNI symbol names depend on it.
 */
class ClientNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long init(String s, String c);
    public native long init(String s, String c, int v);         // forces long-name JNI mangling
    public native int generateCommitment(long id, byte[] out);
    public native int checkAndGenerateServerChallenge(long id, byte[] in, byte[] out);
    public native int checkClientResponse(long id, byte[] in);
    public native int generateConfirmMessage(long id, StringBuilder sb);
    public native int destroy(long id);
    // --- reconnect: export the session key + re-auth from a stored key ---
    public native int getESAPKey(long id, byte[] out);
    public native long init(String s, String c, byte[] esapKey);
    public native long init(String s, String c, byte[] esapKey, int v);
    public native int recheckAndGenerateServerChallenge(long id, byte[] in, byte[] out);
    public native int recheckClientResponse(long id, byte[] in);
}
