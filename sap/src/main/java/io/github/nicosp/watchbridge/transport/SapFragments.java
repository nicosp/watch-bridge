package io.github.nicosp.watchbridge.transport;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Message fragmentation exactly as Samsung's SDK (com.samsung.android.sdk.accessory
 * SAFragmenter / SAReassembler / SAServiceConnection.generateHeader), which is the
 * layer that splits large service messages (transport-level fragmentation is off:
 * the phone negotiates tlMode 2 = retransmission only).
 *
 * Fragment state lives in bits 0-1 of the per-message header byte (the same byte
 * as 0x04 encrypted / 0x10 compressed):
 *     00 whole message    01 first or middle piece    11 last piece
 * Pieces are cut from the plain application data at SSDU - 100 bytes when the
 * session is encrypted (Config.ENCRYPTION_PADDING_LENGTH), else at SSDU. Each piece
 * is then compressed (if > 512 B) and encrypted on its own; the receiver decrypts
 * and inflates each piece, then reassembles up to the negotiated APDU.
 */
public final class SapFragments {
    public static final int MASK = 0x03, WHOLE = 0x00, MORE = 0x01, LAST = 0x03;
    public static final int ENCRYPTION_PADDING = 100;
    private SapFragments() {}

    public static int pieceSize(int ssdu, boolean encrypted) {
        return Math.max(64, ssdu - (encrypted ? ENCRYPTION_PADDING : 0));
    }

    /** Split into pieces of at most {@code piece} bytes (one piece if it fits). */
    public static List<byte[]> split(byte[] data, int piece) {
        List<byte[]> out = new ArrayList<>();
        if (data.length <= piece) { out.add(data); return out; }
        for (int off = 0; off < data.length; off += piece)
            out.add(Arrays.copyOfRange(data, off, Math.min(data.length, off + piece)));
        return out;
    }

    /** Header fragment bits for piece {@code i} of {@code n}. */
    public static int bits(int i, int n) { return n == 1 ? WHOLE : (i == n - 1 ? LAST : MORE); }

    /** SDK receive mapping (SAServiceChannel.onRead): 11 -> last, x1 -> more, else whole. */
    static int index(int headerByte) {
        int b = headerByte & MASK;
        return b == LAST ? 2 : ((b & 1) == 1 ? 1 : 0);
    }

    /** Per-session reassembly (Samsung data mode). Not thread-safe; one per session. */
    public static final class Reassembler {
        private final int maxSize;
        private ByteArrayOutputStream buf;
        public String lastError;
        public Reassembler(long maxSize) { this.maxSize = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(1, maxSize)); }

        /** @return the complete message, or null while in progress / on error (see lastError). */
        public byte[] accept(int headerByte, byte[] piece) {
            lastError = null;
            switch (index(headerByte)) {
                case 0:
                    if (buf != null && buf.size() > 0) lastError = "whole message during reassembly; partial (" + buf.size() + " B) dropped";
                    buf = null;
                    return piece;
                case 1:
                    if (buf == null) buf = new ByteArrayOutputStream();
                    if (buf.size() + piece.length > maxSize) { lastError = "reassembly exceeds APDU " + maxSize; buf = null; return null; }
                    buf.write(piece, 0, piece.length);
                    return null;
                default:
                    if (buf == null || buf.size() == 0) { lastError = "last piece without a first piece; dropped"; return null; }
                    if (buf.size() + piece.length > maxSize) { lastError = "reassembly exceeds APDU " + maxSize; buf = null; return null; }
                    buf.write(piece, 0, piece.length);
                    byte[] whole = buf.toByteArray(); buf = null;
                    return whole;
            }
        }
        public boolean inProgress() { return buf != null && buf.size() > 0; }
    }
}
