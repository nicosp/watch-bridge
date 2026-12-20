package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.Intent;

import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

/**
 * The builds with no way to use Samsung's WSM library: Google Play's (WSM_LIBS=play), which doesn't
 * allow loading native code from outside the APK, and F-Droid's (WSM_LIBS=fdroid), which holds only
 * free software. They leave out the library code, the screen for adding it and the isolated process
 * (app/src/samsung). Every watch logs in with the open-source WSM; WSM v1 watches, which only
 * Samsung's library speaks, can't connect.
 */
final class SamsungWsm {
    private SamsungWsm() {}
    static final boolean SUPPORTED = false;
    static boolean available(Context c) { return false; }
    static String describe(Context c) { return "not in this build"; }
    static int statusLabel(Context c) { return 0; }
    static Intent libraryScreen(Context c) { return null; }
    static WsmCrypto crypto(Context c, String remoteId, String localId, int protocolVersion) throws Exception {
        throw new UnsupportedOperationException("this build can't use Samsung's library");
    }
}
