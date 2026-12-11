package io.github.nicosp.watchbridge.transport;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * SAP RFCOMM wire framing — VERIFIED from SABtRfConnection.ReaderThread and
 * SAConnection (the writer).
 *
 * On-wire frame layout (big-endian lengths, CRC-16/ARC):
 *   [2B payloadLength][2B payloadLengthCrc][payload ...][2B payloadCrc]
 * where payloadLengthCrc = Crc16(the 2 length bytes), payloadCrc = Crc16(payload).
 *
 * The payload begins with the 2-byte SAP protocol header (SapProtocol), then the
 * message body (message-type byte + fields). This class handles only the outer
 * frame + the 2-byte header; message bodies are built/parsed by SapConnection.
 */
public final class SapFrame {
    private SapFrame() {}

    /**
     * Configurable link framing (Samsung SAConnection + sapd):
     *  - crc=false (pre-auth / clMode!=1):  [len (lenSize B)][payload]
     *  - crc=true,  lenSize=2:              [len 2][crc16(len) 2][payload][crc16(payload) 2]
     *  - crc=true,  lenSize=1:              [len 1][len 1][payload][crc16(payload) 2]
     *    (for 1-byte lengths Samsung writes the length value itself as the "length CRC").
     */
    public static void write(OutputStream out, byte[] payload, int lenSize, boolean crc) throws IOException {
        int len = payload.length;
        if (lenSize == 1 && len > 0xFF) throw new IOException("payload too long for 1-byte length: " + len);
        ByteArrayOutputStream b = new ByteArrayOutputStream(len + 8);
        byte[] lenB = (lenSize == 1) ? new byte[]{ (byte) len } : new byte[]{ (byte) (len >> 8), (byte) len };
        b.write(lenB);
        if (crc) {
            if (lenSize == 1) b.write(len & 0xFF);
            else { int lc = Crc16.compute(lenB); b.write(lc >> 8); b.write(lc); }
        }
        b.write(payload);
        if (crc) { int pc = Crc16.compute(payload); b.write(pc >> 8); b.write(pc); }
        out.write(b.toByteArray());
        out.flush();
    }

    public static byte[] read(InputStream in, int lenSize, boolean crc) throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] lenB = new byte[lenSize];
        d.readFully(lenB);
        int len = (lenSize == 1) ? (lenB[0] & 0xFF) : (((lenB[0] & 0xFF) << 8) | (lenB[1] & 0xFF));
        if (crc) {
            if (lenSize == 1) {
                if ((d.readUnsignedByte()) != len) throw new IOException("SAP length check mismatch");
            } else {
                int lc = d.readUnsignedShort();
                if (Crc16.compute(lenB) != lc) throw new IOException("SAP length CRC mismatch");
            }
        }
        if (len <= 0) throw new IOException("SAP invalid payload length " + len);
        byte[] payload = new byte[len];
        d.readFully(payload);
        if (crc) {
            int pc = d.readUnsignedShort();
            if (Crc16.compute(payload) != pc) throw new IOException("SAP payload CRC mismatch");
        }
        return payload;
    }

    /** Read exactly one full frame's payload (header+body) off the stream, verifying CRCs. */
    public static byte[] readPayload(InputStream in) throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] lenB = new byte[2];
        d.readFully(lenB);
        int len = ((lenB[0] & 0xFF) << 8) | (lenB[1] & 0xFF);
        byte[] lenCrcB = new byte[2];
        d.readFully(lenCrcB);
        int lenCrc = ((lenCrcB[0] & 0xFF) << 8) | (lenCrcB[1] & 0xFF);
        if (Crc16.compute(lenB) != lenCrc)
            throw new IOException("SAP length CRC mismatch");
        if (len <= 0 || len > 0x10000) throw new IOException("SAP invalid payload length " + len);
        byte[] payload = new byte[len];
        d.readFully(payload);
        byte[] crcB = new byte[2];
        d.readFully(crcB);
        int crc = ((crcB[0] & 0xFF) << 8) | (crcB[1] & 0xFF);
        if (Crc16.compute(payload) != crc)
            throw new IOException("SAP payload CRC mismatch");
        return payload;
    }

    /** Frame and write one payload (header+body already assembled by caller). */
    public static void writePayload(OutputStream out, byte[] payload) throws IOException {
        int len = payload.length;
        byte[] lenB = { (byte) (len >> 8), (byte) len };
        int lenCrc = Crc16.compute(lenB);
        int crc = Crc16.compute(payload);
        byte[] frame = new byte[2 + 2 + len + 2];
        int p = 0;
        frame[p++] = lenB[0]; frame[p++] = lenB[1];
        frame[p++] = (byte) (lenCrc >> 8); frame[p++] = (byte) lenCrc;
        System.arraycopy(payload, 0, frame, p, len); p += len;
        frame[p++] = (byte) (crc >> 8); frame[p++] = (byte) crc;
        out.write(frame);
        out.flush();
    }

    /** Build the 2-byte SAP header, per SAProtocolHeaderConstants:
     *   byte0: version (bits 5-7) | frameType (bit 4) | sessionId MSB (bits 0-3)
     *   byte1: sessionId LSB (bits 2-7) | fragmentation (bits 0-1)
     *  sessionId is 10 bits (4 MSB + 6 LSB). TODO(capture): confirm against a real
     *  session; the field masks/shifts are from the decompiled constants. */
    public static byte[] header(int version, int frameType, int frag, int sessionId) {
        int b0 = ((version << SapProtocol.VERSION_SHIFT) & SapProtocol.VERSION_MASK)
               | ((frameType << SapProtocol.FRAME_TYPE_SHIFT) & SapProtocol.FRAME_TYPE_MASK)
               | ((sessionId >> 6) & 0x0F);          // session id MSB (4 bits), byte0 low nibble
        int b1 = ((sessionId << 2) & 0xFC)           // session id LSB (6 bits), byte1 high bits
               | (frag & SapProtocol.FRAG_MASK);     // fragmentation, byte1 bits 0-1
        return new byte[] { (byte) b0, (byte) b1 };
    }

    /** Decode the fields of a 2-byte SAP header (inverse of {@link #header}). */
    public static int headerVersion(byte[] h)   { return (h[0] & SapProtocol.VERSION_MASK) >> SapProtocol.VERSION_SHIFT; }
    public static int headerFrameType(byte[] h) { return (h[0] & SapProtocol.FRAME_TYPE_MASK) >> SapProtocol.FRAME_TYPE_SHIFT; }
    public static int headerFrag(byte[] h)      { return h[1] & SapProtocol.FRAG_MASK; }
    public static int headerSessionId(byte[] h) { return ((h[0] & 0x0F) << 6) | ((h[1] & 0xFC) >> 2); }
}
