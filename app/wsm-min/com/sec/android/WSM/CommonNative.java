package com.sec.android.WSM;
class CommonNative {
    static { Loader.load(); }
    public native int getCurrentProtocolVersion();
    public native boolean isDaemonReachable();
    public native int setProtocolVersion(int v);
}
