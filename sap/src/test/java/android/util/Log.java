package android.util;

/**
 * Stand-in for Android's Log on the desktop JVM, for the tests only: android.jar is compile-only and
 * its methods throw "Stub!". SapConnection logs through it. Silent unless the test JVM has the
 * system property wb.log (set it in an IDE run to see the connection's log next to a failure).
 */
public final class Log {
    private Log() {}
    private static final boolean ON = System.getProperty("wb.log") != null;
    private static int p(String level, String tag, String msg, Throwable t) {
        if (ON) { System.out.println(level + "/" + tag + ": " + msg); if (t != null) t.printStackTrace(System.out); }
        return 0;
    }
    public static int v(String tag, String msg) { return p("V", tag, msg, null); }
    public static int d(String tag, String msg) { return p("D", tag, msg, null); }
    public static int i(String tag, String msg) { return p("I", tag, msg, null); }
    public static int w(String tag, String msg) { return p("W", tag, msg, null); }
    public static int e(String tag, String msg) { return p("E", tag, msg, null); }
    public static int w(String tag, String msg, Throwable t) { return p("W", tag, msg, t); }
    public static int e(String tag, String msg, Throwable t) { return p("E", tag, msg, t); }
}
