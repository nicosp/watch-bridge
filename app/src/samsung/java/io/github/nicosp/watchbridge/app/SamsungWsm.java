package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.Intent;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.app.secure.RemoteWsmCrypto;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

/**
 * The app's only way to Samsung's WSM library (WsmLibrary, the isolated WsmService). This copy is
 * in the builds that can use it (app/src/samsung: WSM_LIBS=bundle|none); the F-Droid and Play
 * builds (WSM_LIBS=fdroid|play) have app/src/nolib's instead, without the library code.
 */
final class SamsungWsm {
    private SamsungWsm() {}
    /** Whether this build can use Samsung's library at all. */
    static final boolean SUPPORTED = true;
    static boolean available(Context c) { return WsmLibrary.available(c); }
    /** For diagnostics. */
    static String describe(Context c) { return WsmLibrary.bundled(c) ? "bundled" : WsmLibrary.added(c) ? "added by the user" : "missing"; }
    /** The Developer options button text. */
    static int statusLabel(Context c) {
        return WsmLibrary.bundled(c) ? R.string.dev_library_bundled : WsmLibrary.added(c) ? R.string.dev_library_added : R.string.dev_library_missing;
    }
    /** The screen for adding the library. */
    static Intent libraryScreen(Context c) { return new Intent(c, WsmLibraryActivity.class); }
    /** One watch login through the library, in the isolated process. */
    static WsmCrypto crypto(Context c, String remoteId, String localId, int protocolVersion) throws Exception {
        return new RemoteWsmCrypto(c, WsmLibrary.engineFile(c), remoteId, localId, null, protocolVersion);
    }
}
