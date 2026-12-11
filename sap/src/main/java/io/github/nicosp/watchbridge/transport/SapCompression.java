package io.github.nicosp.watchbridge.transport;

import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Message compression exactly as Samsung Accessory Service (SACodec +
 * SAFrameworkConnection.write + SAFCServiceConnectionHelper.sendDataToApp):
 *  - codec: java.util.zip Deflater/Inflater, default level, zlib wrapper;
 *  - applies to the bytes AFTER the flags byte; flag 0x10 marks it;
 *  - send: only if compression was negotiated for the link and the message
 *    (flags byte + data) is > 512 bytes; kept only if not larger than the input;
 *  - order: compress -> encrypt on send, decrypt -> inflate on receive;
 *  - receive: output capped at 65531 (Config.MAX_SSDU_SIZE_SUPPORTED); a packet
 *    that does not inflate completely is dropped ("Corrupt packet").
 */
public final class SapCompression {
    public static final int MIN_MESSAGE = 512, MAX_OUTPUT = SapProtocol.PHONE_SSDU;
    private SapCompression() {}

    /** Samsung's default send rule (SASocket.send = mode 3). */
    public static boolean shouldCompress(boolean linkEnabled, int dataLength) {
        return linkEnabled && dataLength + 1 > MIN_MESSAGE;
    }

    /** Deflated bytes, or null when compression would not help / failed. */
    public static byte[] deflate(byte[] d) {
        Deflater def = new Deflater();
        try {
            def.setInput(d); def.finish();
            byte[] out = new byte[MAX_OUTPUT];
            int n = def.deflate(out);
            if (!def.finished() || n > d.length) return null;
            return Arrays.copyOf(out, n);
        } finally { def.end(); }
    }

    /** Inflated bytes, or null if corrupt, incomplete, or larger than MAX_OUTPUT. */
    public static byte[] inflate(byte[] d) {
        Inflater inf = new Inflater();
        try {
            inf.setInput(d);
            byte[] out = new byte[MAX_OUTPUT + 1];
            int n = 0;
            while (!inf.finished() && n <= MAX_OUTPUT) {
                int k = inf.inflate(out, n, out.length - n);
                if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                n += k;
            }
            if (!inf.finished() || n > MAX_OUTPUT) return null;
            return Arrays.copyOf(out, n);
        } catch (DataFormatException e) {
            return null;
        } finally { inf.end(); }
    }
}
