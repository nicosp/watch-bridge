// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

/** Lower-case hex, for logs, recordings and test input. Pure Java. */
public final class Hex {
    private static final char[] DIGITS = "0123456789abcdef".toCharArray();
    private Hex() {}

    /** Every byte as two lower-case digits; "" for null. */
    public static String of(byte[] b) { return b == null ? "" : of(b, b.length); }
    /** The first max bytes (all of them if fewer); "" for null. Callers add their own "…" note. */
    public static String of(byte[] b, int max) {
        if (b == null) return "";
        int n = Math.max(0, Math.min(b.length, max));
        char[] c = new char[2 * n];
        for (int i = 0; i < n; i++) { c[2 * i] = DIGITS[(b[i] >> 4) & 15]; c[2 * i + 1] = DIGITS[b[i] & 15]; }
        return new String(c);
    }
    /** Strict: an even number of hex digits and nothing else, or IllegalArgumentException. */
    public static byte[] parse(String s) {
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("odd hex length");
        byte[] b = parseOrNull(s);
        if (b == null) throw new IllegalArgumentException("bad hex");
        return b;
    }
    /** As parse, but null for an odd length or a character that isn't a hex digit. */
    public static byte[] parseOrNull(String s) {
        if ((s.length() & 1) != 0) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }
    /** Lenient, for hand-typed input: skips anything that isn't a hex digit (spaces, colons) and a
     *  last odd digit. */
    public static byte[] parseLenient(String s) { String h = s.replaceAll("[^0-9a-fA-F]", ""); return parseOrNull(h.substring(0, h.length() & ~1)); }
}
