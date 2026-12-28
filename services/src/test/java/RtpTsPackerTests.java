import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.RtpTsPacker;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** The camera preview's transport stream: taken apart again, it is the frames that went in. */
public class RtpTsPackerTests extends Checks {
    @Test public void roundTrip() {
        RtpTsPacker p = new RtpTsPacker(0x01020304, 0xFFFE);
        Random rnd = new Random(1);
        int seq = 0xFFFE, videoCc = 0;
        long t = 95_443_717_688L;                                            // clock past 32 bits: 33-bit PTS and PCR
        for (int size = 1; size < 3000; size += size < 400 ? 1 : 97, t += 66_667) {
            byte[] f = new byte[size]; rnd.nextBytes(f);
            long early = size % 3 * 2_000_000L; p.early(early);
            List<byte[]> rtp = p.frame(f, size % 5 == 0, t);
            ByteArrayOutputStream pes = new ByteArrayOutputStream();
            long pcr = -1; int sections = 0; boolean good = true;
            for (byte[] r : rtp) {
                good &= r[0] == (byte) 0x80 && r[1] == 33 && u(r, 2, 2) == seq && u(r, 8, 4) == 0x01020304 && (r.length - 12) % 188 == 0 && r.length <= 1328;
                good &= u(r, 4, 4) == (t * 9 / 100 & 0xFFFFFFFFL);
                seq = seq + 1 & 0xFFFF;
                for (int at = 12; at < r.length; at += 188) {
                    int pid = (int) u(r, at + 1, 2) & 0x1FFF, afc = r[at + 3] >> 4 & 3, data = at + 4;
                    good &= r[at] == 0x47;
                    if (pid != 0x1011) { sections++; good &= crcOk(r, at + 5); continue; }
                    good &= (r[at + 3] & 15) == (videoCc++ & 15);
                    if ((afc & 2) != 0) {
                        int len = r[data] & 0xFF;
                        if (len > 0 && (r[data + 1] & 0x10) != 0) pcr = u(r, data + 2, 4) << 1 | (r[data + 6] >> 7 & 1);
                        data += 1 + len;
                    }
                    pes.write(r, data, at + 188 - data);
                }
            }
            byte[] b = pes.toByteArray();
            long pts = (long) (b[9] >> 1 & 7) << 30 | u(b, 10, 2) >> 1 << 15 | u(b, 12, 2) >> 1;
            good &= sections == 2 && u(b, 0, 4) == 0x1E0 && b[8] == 5;
            good &= pcr == (t * 9 / 100 & 0x1FFFFFFFFL) && pts == (pcr + 4500 - early * 9 / 100 & 0x1FFFFFFFFL);          // both wrap
            good &= b[18] == 9 && Arrays.equals(Arrays.copyOfRange(b, 20, b.length), f);
            if (!good) { ok("frame of " + size + " bytes", false); return; }
        }
        ok("every frame comes out as it went in", true);
    }
    private static long u(byte[] b, int at, int n) { long v = 0; for (int i = 0; i < n; i++) v = v << 8 | b[at + i] & 0xFF; return v; }
    private static boolean crcOk(byte[] b, int at) {
        int n = 3 + ((int) u(b, at + 1, 2) & 0xFFF), c = -1;
        for (int i = 0; i < n; i++) { c ^= b[at + i] << 24; for (int k = 0; k < 8; k++) c = c < 0 ? c << 1 ^ 0x04C11DB7 : c << 1; }
        return c == 0;
    }
}
