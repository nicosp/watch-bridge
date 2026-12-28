package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * H.264 frames as Wi-Fi Display sends them: an MPEG transport stream with one video stream, seven
 * 188-byte packets to an RTP packet (payload type 33, 90 kHz). Video only.
 */
public final class RtpTsPacker {
    private static final int TS = 188, PER_RTP = 7, PMT_PID = 0x100, VIDEO_PID = 0x1011;
    /** A frame is due this long after its clock value, so that it has arrived by then. */
    private static final long DELAY_90K = 4500;                              // 50 ms
    private static final byte[] AUD = { 0, 0, 0, 1, 9, (byte) 0xF0 };        // access unit delimiter
    private final int ssrc;
    private int seq, patCc, pmtCc, videoCc;
    private long early90k;

    public RtpTsPacker(int ssrc, int firstSeq) { this.ssrc = ssrc; seq = firstSeq & 0xFFFF; }

    /**
     * Mark the frames from now on as due this much earlier. The watch's player times frames from when
     * its clock first started, then restarts the clock once its decoder is ready, so it shows every
     * frame late by the time between. Too much and it drops frames as late.
     */
    public void early(long us) { early90k = us * 9 / 100; }

    /** One frame (Annex B; a key frame starts with SPS and PPS), taken at timeUs, as RTP packets. */
    public List<byte[]> frame(byte[] annexB, boolean key, long timeUs) {
        long clock = timeUs * 9 / 100;
        ByteArrayOutputStream ts = new ByteArrayOutputStream(annexB.length + annexB.length / 20 + 4 * TS);
        section(ts, 0, patCc++, new byte[] { 0, (byte) 0xB0, 13, 0, 1, (byte) 0xC1, 0, 0, 0, 1, (byte) (0xE0 | PMT_PID >> 8), (byte) PMT_PID });
        section(ts, PMT_PID, pmtCc++, new byte[] { 2, (byte) 0xB0, 18, 0, 1, (byte) 0xC1, 0, 0,
            (byte) (0xE0 | VIDEO_PID >> 8), VIDEO_PID & 0xFF, (byte) 0xF0, 0, 0x1B, (byte) (0xE0 | VIDEO_PID >> 8), VIDEO_PID & 0xFF, (byte) 0xF0, 0 });
        video(ts, pes(annexB, clock + DELAY_90K - early90k), key, clock);
        return rtp(ts.toByteArray(), clock);
    }

    private static byte[] pes(byte[] annexB, long pts) {
        byte[] h = { 0, 0, 1, (byte) 0xE0, 0, 0, (byte) 0x84, (byte) 0x80, 5,         // length 0: as long as it is; aligned; PTS only
            (byte) (0x21 | (pts >> 29 & 0x0E)), (byte) (pts >> 22), (byte) (pts >> 14 | 1), (byte) (pts >> 7), (byte) (pts << 1 | 1) };
        byte[] p = new byte[h.length + AUD.length + annexB.length];
        System.arraycopy(h, 0, p, 0, h.length);
        System.arraycopy(AUD, 0, p, h.length, AUD.length);
        System.arraycopy(annexB, 0, p, h.length + AUD.length, annexB.length);
        return p;
    }
    private void video(ByteArrayOutputStream out, byte[] pes, boolean key, long clock) {
        for (int at = 0; at < pes.length; ) {
            boolean first = at == 0;
            int room = TS - 4 - (first ? 8 : 0), n = Math.min(room, pes.length - at), stuff = room - n;
            out.write(0x47); out.write((first ? 0x40 : 0) | VIDEO_PID >> 8); out.write(VIDEO_PID & 0xFF);
            out.write((first || stuff > 0 ? 0x30 : 0x10) | videoCc++ & 0xF);
            if (first) {                                                     // adaptation field with the clock (PCR)
                out.write(7 + stuff); out.write(0x10 | (key ? 0x40 : 0));
                out.write((int) (clock >> 25)); out.write((int) (clock >> 17)); out.write((int) (clock >> 9)); out.write((int) (clock >> 1));
                out.write((int) (clock << 7) & 0x80 | 0x7E); out.write(0);
                for (int i = 0; i < stuff; i++) out.write(0xFF);
            } else if (stuff > 0) {
                out.write(stuff - 1);
                if (stuff > 1) out.write(0);
                for (int i = 2; i < stuff; i++) out.write(0xFF);
            }
            out.write(pes, at, n); at += n;
        }
    }
    /** A PAT or PMT in a packet of its own. */
    private static void section(ByteArrayOutputStream out, int pid, int cc, byte[] s) {
        out.write(0x47); out.write(0x40 | pid >> 8); out.write(pid); out.write(0x10 | cc & 0xF); out.write(0);
        out.write(s, 0, s.length);
        int c = crc(s, s.length);
        out.write(c >> 24); out.write(c >> 16); out.write(c >> 8); out.write(c);
        for (int i = 4 + 1 + s.length + 4; i < TS; i++) out.write(0xFF);
    }
    /** CRC-32/MPEG-2. */
    static int crc(byte[] b, int n) {
        int c = -1;
        for (int i = 0; i < n; i++) { c ^= b[i] << 24; for (int k = 0; k < 8; k++) c = c < 0 ? c << 1 ^ 0x04C11DB7 : c << 1; }
        return c;
    }
    private List<byte[]> rtp(byte[] ts, long clock) {
        List<byte[]> l = new ArrayList<>();
        for (int at = 0; at < ts.length; at += TS * PER_RTP) {
            int n = Math.min(TS * PER_RTP, ts.length - at);
            byte[] p = new byte[12 + n];
            p[0] = (byte) 0x80; p[1] = 33; p[2] = (byte) (seq >> 8); p[3] = (byte) seq; seq = seq + 1 & 0xFFFF;
            for (int i = 0; i < 4; i++) { p[4 + i] = (byte) (clock >> 24 - 8 * i); p[8 + i] = (byte) (ssrc >> 24 - 8 * i); }
            System.arraycopy(ts, at, p, 12, n);
            l.add(p);
        }
        return l;
    }
}
