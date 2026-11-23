package com.sec.android.WSM;

/**
 * Loads Samsung's WSM library. Either both libraries are bundled in the APK (System.loadLibrary), or
 * the user added libwsm2.so and Watch Bridge's isolated WSM process received it as a file descriptor
 * (engineFd): our small loader (app/wsm-jni/wsm_loader.c) maps it, then our bundled bridge,
 * libwsm2_jni.so, loads and resolves its dependency on libwsm2.so to it.
 */
public final class Loader {
    private Loader() {}
    private static boolean loaded;
    private static int engineFd = -1;

    /** Before the first WSM call: the added libwsm2.so, open read-only (-1: bundled). */
    public static synchronized void useEngineFd(int fd) { engineFd = fd; }

    static synchronized void load() {
        if (loaded) return;
        if (engineFd >= 0) {
            System.loadLibrary("wsm2_loader");
            String err = loadFromFd(engineFd);
            if (err != null) throw new UnsatisfiedLinkError("libwsm2.so: " + err);
        }
        System.loadLibrary("wsm2_jni");
        loaded = true;
    }
    private static native String loadFromFd(int fd);
}
