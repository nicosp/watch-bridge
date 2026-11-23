package io.github.nicosp.watchbridge.app.secure;

import android.content.Context;
import android.os.IBinder;
import android.os.Parcel;

import io.github.nicosp.watchbridge.transport.secure.CipherChannel;
import io.github.nicosp.watchbridge.transport.secure.WsmCrypto;

import java.io.File;

/**
 * WsmCrypto for one watch connection, run in the isolated WSM process (WsmService): every call,
 * including each message's encryption, is a call into that process. close() (the connection
 * ending) releases the process, which unloads the library when no other connection uses it.
 */
public final class RemoteWsmCrypto implements WsmCrypto {
    private final IBinder b;
    private final int session;
    private boolean closed;

    /** Fresh pairing (storedKey null) or re-authentication from a stored session key.
     *  engine: the user-added libwsm2.so, or null when the APK bundles the library. */
    public RemoteWsmCrypto(Context ctx, File engine, String watchAddr, String phoneAddr, byte[] storedKey, int protocolVersion) throws Exception {
        b = WsmHost.acquire(ctx, engine);
        try {
            session = WsmHost.call(b, WsmService.NEW_SESSION, p -> {
                p.writeString(watchAddr); p.writeString(phoneAddr); p.writeInt(protocolVersion); p.writeByteArray(storedKey);
            }, Parcel::readInt);
        } catch (Exception e) { WsmHost.release(); throw e; }
    }

    private byte[] bytes(int code, byte[] arg) throws Exception {
        return WsmHost.call(b, code, p -> { p.writeInt(session); if (arg != null) p.writeByteArray(arg); }, Parcel::createByteArray);
    }
    private void run(int code, byte[] arg) throws Exception {
        WsmHost.call(b, code, p -> { p.writeInt(session); if (arg != null) p.writeByteArray(arg); }, null);
    }

    @Override public byte[] commitment() throws Exception { return bytes(WsmService.COMMITMENT, null); }
    @Override public byte[] serverChallenge(byte[] c) throws Exception { return bytes(WsmService.SERVER_CHALLENGE, c); }
    @Override public void verifyResponse(byte[] r) throws Exception { run(WsmService.VERIFY_RESPONSE, r); }
    @Override public String confirmCode() throws Exception {
        return WsmHost.call(b, WsmService.CONFIRM_CODE, p -> p.writeInt(session), Parcel::readString);
    }
    @Override public byte[] exportSessionKey() throws Exception { return bytes(WsmService.EXPORT_KEY, null); }
    @Override public byte[] reauthServerChallenge(byte[] c) throws Exception { return bytes(WsmService.REAUTH_SERVER_CHALLENGE, c); }
    @Override public void reauthVerify(byte[] r) throws Exception { run(WsmService.REAUTH_VERIFY, r); }
    @Override public void switchToServer() throws Exception { run(WsmService.SWITCH_TO_SERVER, null); }
    @Override public byte[] serverClientChallenge(byte[] c) throws Exception { return bytes(WsmService.SERVER_CLIENT_CHALLENGE, c); }
    @Override public byte[] serverClientResponse(byte[] c) throws Exception { return bytes(WsmService.SERVER_CLIENT_RESPONSE, c); }

    @Override public CipherChannel openChannel(long providerId, long consumerId) throws Exception {
        final int ch = WsmHost.call(b, WsmService.OPEN_CHANNEL, p -> { p.writeInt(session); p.writeLong(providerId); p.writeLong(consumerId); }, Parcel::readInt);
        return new CipherChannel() {
            private byte[] crypt(int code, byte[] data) {
                try { return WsmHost.call(b, code, p -> { p.writeInt(ch); p.writeByteArray(data); }, Parcel::createByteArray); }
                catch (Exception e) { throw new IllegalStateException("WSM " + (code == WsmService.ENCRYPT ? "encrypt" : "decrypt") + ": " + e.getMessage(), e); }
            }
            @Override public byte[] encrypt(byte[] plain) { return crypt(WsmService.ENCRYPT, plain); }
            @Override public byte[] decrypt(byte[] cipher) { return crypt(WsmService.DECRYPT, cipher); }
            @Override public void close() { try { WsmHost.call(b, WsmService.CLOSE_CHANNEL, p -> p.writeInt(ch), null); } catch (Exception ignored) {} }
        };
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { WsmHost.call(b, WsmService.CLOSE_SESSION, p -> p.writeInt(session), null); } catch (Exception ignored) {}   // process may be gone
        WsmHost.release();
    }
}
