package com.sec.android.WSM;

import java.io.File;

/**
 * Loads Samsung's WSM library: the copy bundled in the APK if there is one, else the copy the user
 * added from Samsung's APK (the directory in the "watchbridge.wsm.dir" system property, set by the
 * app; see WsmLibrary). libwsm2.so is loaded first so libwsm2_jni.so's dependency on it resolves.
 */
final class Loader {
    private Loader() {}
    private static boolean loaded;

    static synchronized void load() {
        if (loaded) return;
        try {
            System.loadLibrary("wsm2_jni");                                  // bundled at build time
        } catch (UnsatisfiedLinkError notBundled) {
            String dir = System.getProperty("watchbridge.wsm.dir");
            File engine = dir == null ? null : new File(dir, "libwsm2.so"), bridge = dir == null ? null : new File(dir, "libwsm2_jni.so");
            if (engine == null || !engine.isFile() || !bridge.isFile())
                throw new UnsatisfiedLinkError("Samsung's WSM library is not installed (add it in Watch Bridge)");
            System.load(engine.getAbsolutePath());
            System.load(bridge.getAbsolutePath());
        }
        loaded = true;
    }
}
