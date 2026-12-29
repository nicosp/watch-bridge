// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Map;

/** The text of a QR code in a camera frame or a picture (ZXing), on the phone itself; null if there is none. */
final class QrReader {
    private QrReader() {}

    /** A camera frame's brightness plane; stride: bytes per line. */
    static String frame(byte[] y, int stride, int width, int height) {
        return read(new PlanarYUVLuminanceSource(y, stride, height, 0, 0, width, height, false), false);
    }
    static String picture(int[] argb, int width, int height) {
        LuminanceSource s = new RGBLuminanceSource(width, height, argb);
        String t = read(s, true);
        return t != null ? t : read(s.invert(), true);                    // light on dark, as some phones show it in dark mode
    }
    private static String read(LuminanceSource s, boolean hard) {
        try {
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(s)), hard ? Map.of(DecodeHintType.TRY_HARDER, true) : null).getText();
        } catch (ReaderException | RuntimeException e) { return null; }
    }
}
