package io.github.nicosp.watchbridge.transport;

/**
 * CRC-16/ARC (poly 0xA001 reflected, init 0x0000) — VERIFIED from Samsung
 * Accessory Service SAFrameworkUtils.computeCrc / CHECKSUM_TABLE (table[1]=0xC0C1).
 * Used for both the 2-byte payload-length CRC and the payload CRC on the wire.
 */
public final class Crc16 {
    private Crc16() {}
    public static int compute(byte[] data, int offset, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= (data[offset + i] & 0xFF);
            for (int b = 0; b < 8; b++) {
                crc = ((crc & 1) != 0) ? ((crc >>> 1) ^ 0xA001) : (crc >>> 1);
            }
        }
        return crc & 0xFFFF;
    }
    public static int compute(byte[] data) { return compute(data, 0, data.length); }
}
