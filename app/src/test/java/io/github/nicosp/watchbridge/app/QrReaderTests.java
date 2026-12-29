package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.junit.Test;

import java.util.Arrays;

/** QR codes in pictures and camera frames (QrReader). */
public class QrReaderTests {
    static final String TEXT = "WIFI:T:WPA;S:Home network;P:a long password, 1234567890;;";
    static final int W = 640, H = 480;

    /** The code, 300 pixels wide, somewhere in a W x H picture. */
    static boolean[] dark() throws Exception {
        BitMatrix m = new QRCodeWriter().encode(TEXT, BarcodeFormat.QR_CODE, 300, 300);
        boolean[] d = new boolean[W * H];
        for (int y = 0; y < 300; y++) for (int x = 0; x < 300; x++) d[(y + 90) * W + x + 200] = m.get(x, y);
        return d;
    }
    static int[] argb(boolean[] d, int on, int off) { int[] p = new int[d.length]; for (int i = 0; i < p.length; i++) p[i] = d[i] ? on : off; return p; }

    @Test public void picture() throws Exception {
        assertEquals(TEXT, QrReader.picture(argb(dark(), 0xff000000, 0xffffffff), W, H));
        assertEquals("light on dark", TEXT, QrReader.picture(argb(dark(), 0xffffffff, 0xff101010), W, H));
        int[] none = new int[W * H]; Arrays.fill(none, 0xff808080);
        assertNull(QrReader.picture(none, W, H));
        assertNull("too small", QrReader.picture(new int[]{ 0xff000000 }, 1, 1));
    }
    /** Lines longer than the picture, and turned on its side, as the camera gives them to an upright phone. */
    @Test public void frame() throws Exception {
        boolean[] d = dark(); int stride = 512;
        byte[] y = new byte[stride * W];
        for (int r = 0; r < W; r++) for (int c = 0; c < H; c++) y[r * stride + c] = (byte) (d[(H - 1 - c) * W + r] ? 30 : 220);
        assertEquals(TEXT, QrReader.frame(y, stride, H, W));
        assertNull(QrReader.frame(new byte[stride * W], stride, H, W));
    }
}
