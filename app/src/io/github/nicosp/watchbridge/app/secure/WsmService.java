package io.github.nicosp.watchbridge.app.secure;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Log;

import io.github.nicosp.watchbridge.transport.secure.CipherChannel;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Samsung's WSM library runs here, in an isolated process (android:isolatedProcess): no permissions,
 * no access to Watch Bridge's files, contacts, notifications or network. If its old code (a 2016-era
 * BoringSSL inside libwsm2.so) were ever exploited through the handshake, or simply crashed, only this
 * empty process is affected.
 *
 * The process lives while a watch connection uses it (WsmHost binds per connection and unbinds when the
 * last one closes), so the library is unloaded whenever no watch is connected. A user-added
 * libwsm2.so arrives as a file descriptor (LOAD), since this process can't open the app's files.
 *
 * Protocol (hand-written, no AIDL): every call starts with the interface token; every reply starts with
 * an int, 1 = ok then the result, 0 = failed then a message. See WsmHost / RemoteWsmCrypto.
 */
public class WsmService extends Service {
    static final String DESCRIPTOR = "io.github.nicosp.watchbridge.wsm";
    static final int LOAD = 1, NEW_SESSION = 2, COMMITMENT = 3, SERVER_CHALLENGE = 4, VERIFY_RESPONSE = 5, CONFIRM_CODE = 6,
        EXPORT_KEY = 7, REAUTH_SERVER_CHALLENGE = 8, REAUTH_VERIFY = 9, SWITCH_TO_SERVER = 10, SERVER_CLIENT_CHALLENGE = 11,
        SERVER_CLIENT_RESPONSE = 12, OPEN_CHANNEL = 13, ENCRYPT = 14, DECRYPT = 15, CLOSE_CHANNEL = 16, CLOSE_SESSION = 17;

    private static final String TAG = "WsmService";
    private final Map<Integer, WsmBlobCrypto> sessions = new ConcurrentHashMap<>();
    private final Map<Integer, CipherChannel> channels = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private int protocol = -1;                                         // set once the library is loaded

    private final Binder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
            if (code < LOAD || code > CLOSE_SESSION) return super.onTransact(code, in, out, flags);
            in.enforceInterface(DESCRIPTOR);
            try {
                Object r = handle(code, in);
                out.writeInt(1);
                if (r instanceof byte[]) out.writeByteArray((byte[]) r);
                else if (r instanceof String) out.writeString((String) r);
                else if (r instanceof Integer) out.writeInt((Integer) r);
            } catch (Throwable t) {                                    // incl. UnsatisfiedLinkError, WSMException
                Log.w(TAG, "call " + code + " failed: " + t);
                out.writeInt(0); out.writeString(t.toString());
            }
            return true;
        }
    };

    @Override public IBinder onBind(Intent i) { return binder; }

    private Object handle(int code, Parcel in) throws Exception {
        switch (code) {
            case LOAD: return load(in);
            case NEW_SESSION: {
                String watch = in.readString(), phone = in.readString(); int version = in.readInt(); byte[] stored = in.createByteArray();
                WsmBlobCrypto c = stored != null ? new WsmBlobCrypto(watch, phone, stored, version) : new WsmBlobCrypto(watch, phone, version);
                int id = ids.incrementAndGet(); sessions.put(id, c); return id;
            }
            case COMMITMENT: return session(in).commitment();
            case SERVER_CHALLENGE: { WsmBlobCrypto s = session(in); return s.serverChallenge(in.createByteArray()); }
            case VERIFY_RESPONSE: { WsmBlobCrypto s = session(in); s.verifyResponse(in.createByteArray()); return null; }
            case CONFIRM_CODE: return session(in).confirmCode();
            case EXPORT_KEY: return session(in).exportSessionKey();
            case REAUTH_SERVER_CHALLENGE: { WsmBlobCrypto s = session(in); return s.reauthServerChallenge(in.createByteArray()); }
            case REAUTH_VERIFY: { WsmBlobCrypto s = session(in); s.reauthVerify(in.createByteArray()); return null; }
            case SWITCH_TO_SERVER: session(in).switchToServer(); return null;
            case SERVER_CLIENT_CHALLENGE: { WsmBlobCrypto s = session(in); return s.serverClientChallenge(in.createByteArray()); }
            case SERVER_CLIENT_RESPONSE: { WsmBlobCrypto s = session(in); return s.serverClientResponse(in.createByteArray()); }
            case OPEN_CHANNEL: {
                WsmBlobCrypto s = session(in); long provider = in.readLong(), consumer = in.readLong();
                int id = ids.incrementAndGet(); channels.put(id, s.openChannel(provider, consumer)); return id;
            }
            case ENCRYPT: { CipherChannel ch = channel(in); return ch.encrypt(in.createByteArray()); }
            case DECRYPT: { CipherChannel ch = channel(in); return ch.decrypt(in.createByteArray()); }
            case CLOSE_CHANNEL: { CipherChannel ch = channels.remove(in.readInt()); if (ch != null) ch.close(); return null; }
            case CLOSE_SESSION: { WsmBlobCrypto s = sessions.remove(in.readInt()); if (s != null) s.close(); return null; }
            default: throw new IllegalArgumentException("unknown call " + code);
        }
    }

    /** Loads the library once (bundled, or the added libwsm2.so from the descriptor) and returns
     *  WSM's protocol version, as a check that it works. */
    private synchronized Object load(Parcel in) throws Exception {
        boolean hasFd = in.readInt() == 1;
        ParcelFileDescriptor fd = hasFd ? in.readFileDescriptor() : null;
        try {
            if (protocol < 0) {
                if (fd != null) WsmBlobCrypto.useEngineFd(fd.getFd());
                protocol = WsmBlobCrypto.selfTest();                   // loads it; the mapping outlives the descriptor
                Log.i(TAG, "WSM library loaded in the isolated process (" + (fd != null ? "added by the user" : "bundled") + "), protocol " + protocol);
            }
            return protocol;
        } finally {
            if (fd != null) fd.close();
        }
    }
    private WsmBlobCrypto session(Parcel in) {
        WsmBlobCrypto s = sessions.get(in.readInt());
        if (s == null) throw new IllegalStateException("no such WSM session");
        return s;
    }
    private CipherChannel channel(Parcel in) {
        CipherChannel c = channels.get(in.readInt());
        if (c == null) throw new IllegalStateException("no such WSM channel");
        return c;
    }
}
