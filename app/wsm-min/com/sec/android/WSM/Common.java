package com.sec.android.WSM;
public class Common {
    private static CommonNative i = new CommonNative();
    public static int get_current_protocol_version(){ return i.getCurrentProtocolVersion(); }
    public static boolean is_daemon_reachable(){ return i.isDaemonReachable(); }
    public static int set_protocol_version(int v){ return i.setProtocolVersion(v); }
}
