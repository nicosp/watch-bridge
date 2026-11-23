package com.sec.android.WSM;

import java.io.File;

/**
 * Loads Samsung's WSM library: the copy bundled in the APK if there is one, else the copy the user
 * added (the directory in the "watchbridge.wsm.dir" system property, set by the app; see WsmLibrary).
 * The added libwsm2.so is loaded first, so the bridge's dependency on it (soname libwsm2.so) resolves
 * to it; the bridge is the bundled one (ours, in release builds) or Samsung's, added with it.
 */
final class Loader {
    private Loader() {}
    private static boolean loaded;

    static synchronized void load() {
        if (loaded) return;
        try {
            System.loadLibrary("wsm2_jni");                                  // both bundled at build time
        } catch (UnsatisfiedLinkError notBundled) {
            String dir = System.getProperty("watchbridge.wsm.dir");
            File engine = dir == null ? null : new File(dir, "libwsm2.so");
            if (engine == null || !engine.isFile())
                throw new UnsatisfiedLinkError("Samsung's WSM library is not installed (add it in Watch Bridge)");
            System.load(engine.getAbsolutePath());                           // the added engine first...
            try {
                System.loadLibrary("wsm2_jni");                              // ...then our bundled bridge (release builds)
            } catch (UnsatisfiedLinkError noBridge) {
                File bridge = new File(dir, "libwsm2_jni.so");               // or Samsung's, added with the engine
                if (!bridge.isFile()) throw noBridge;
                System.load(bridge.getAbsolutePath());
            }
        }
        loaded = true;
    }
}
