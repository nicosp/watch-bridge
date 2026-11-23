package com.sec.android.WSM;

/** Minimal AppCipher JNI surface: create key + in-place encrypt/decrypt + destroy.
 *  (No nonce/wrap/delegated variants — the app only does whole-payload crypto.) */
class AppCipherNative {
    static { System.loadLibrary("wsm2_jni"); }
    public native long createAppKey(long wsmId, int providerId, int[] consumerIds, int n);
    public native long encrypt(long appId, byte[] buf, long off, long len);
    public native long decrypt(long appId, byte[] buf, long off, long len);
    public native int destroyAppKey(long appId);
}
