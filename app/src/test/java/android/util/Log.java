package android.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Android's Log for the unit tests (android.jar's only throws): keeps the lines, so a test can check what was logged. */
public final class Log {
    public static final List<String> LINES = Collections.synchronizedList(new ArrayList<>());
    private Log() {}
    private static int add(String level, String tag, String msg) { LINES.add(level + " " + tag + ": " + msg); return 0; }
    public static int d(String tag, String msg) { return add("D", tag, msg); }
    public static int i(String tag, String msg) { return add("I", tag, msg); }
    public static int w(String tag, String msg) { return add("W", tag, msg); }
    public static int w(String tag, String msg, Throwable t) { return add("W", tag, msg + " " + t); }
    public static int e(String tag, String msg) { return add("E", tag, msg); }
    public static int e(String tag, String msg, Throwable t) { return add("E", tag, msg + " " + t); }
}
