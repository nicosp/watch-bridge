package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Host-manager payload framing (plugin HMSAPSASocket): every payload starts with a
 * 2-byte little-endian header. 00 00 = whole message. JSON longer than 65527 bytes is
 * split; each chunk's header: bit0 fragmented, bit1 last, bits 2..15 = 1-based index.
 */
public final class HmFraming {
    public static final int MAX_CHUNK = 65527;
    private HmFraming() {}

    public static List<byte[]> frame(byte[] json) {
        List<byte[]> out = new ArrayList<>();
        if (json.length <= MAX_CHUNK) { byte[] b = new byte[json.length + 2]; System.arraycopy(json, 0, b, 2, json.length); out.add(b); return out; }
        int n = (json.length + MAX_CHUNK - 1) / MAX_CHUNK;
        for (int i = 0; i < n; i++) {
            int off = i * MAX_CHUNK, len = Math.min(MAX_CHUNK, json.length - off);
            int h = ((i + 1) << 2) | 1 | (i == n - 1 ? 2 : 0);
            byte[] b = new byte[len + 2]; b[0] = (byte) h; b[1] = (byte) (h >> 8);
            System.arraycopy(json, off, b, 2, len); out.add(b);
        }
        return out;
    }

    /** Per-connection reassembly. accept() returns the whole JSON bytes, or null while collecting / on error. */
    public static final class Reader {
        private ByteArrayOutputStream buf; private int expect = 1; public String lastError;
        public byte[] accept(byte[] p) {
            lastError = null;
            if (p == null || p.length < 2) { lastError = "short host-manager payload"; return null; }
            int h = (p[0] & 0xFF) | ((p[1] & 0xFF) << 8);
            byte[] body = Arrays.copyOfRange(p, 2, p.length);
            if ((h & 1) == 0) { buf = null; expect = 1; return body; }          // not fragmented
            int idx = h >> 2; boolean last = (h & 2) != 0;
            if (idx == 1) { buf = new ByteArrayOutputStream(); expect = 1; }
            if (buf == null || idx != expect) { lastError = "fragment " + idx + " out of order (expected " + expect + ")"; buf = null; expect = 1; return null; }
            buf.write(body, 0, body.length); expect++;
            if (buf.size() > 64 << 20) { lastError = "host-manager message too large"; buf = null; return null; }
            if (!last) return null;
            byte[] whole = buf.toByteArray(); buf = null; expect = 1; return whole;
        }
    }
}
