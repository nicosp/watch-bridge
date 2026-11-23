package com.sec.android.WSM;

/** Minimal SERVER-side JNI surface, used ONLY if the watch requests a role switch
 *  during auth (authType==1). Lazily reached — the phone is normally the client. */
class ServerNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long init(String s, String c);
    public native long init(String s, String c, int v);     // forces long-name mangling
    public native int generateClientChallenge(long id, byte[] buf);
    public native int checkAndGenerateClientResponse(long id, byte[] in, byte[] out);
    public native int generateConfirmMessage(long id, StringBuilder sb);
    public native int getESAPKey(long id, byte[] out);
    public native int destroy(long id);
}
