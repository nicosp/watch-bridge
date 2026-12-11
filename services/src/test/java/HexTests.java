// SPDX-License-Identifier: GPL-3.0-or-later
import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.Hex;
import java.util.Arrays;
import java.util.Random;

/**
 * Hex replaced six hand-written helpers. Each old helper is copied here as it was, and compared
 * with what now replaces it, on random and edge-case input.
 */
public class HexTests extends Checks {

    // ---- the old helpers, verbatim ----
    static String oldWatchActionsHex(byte[] b, int max) {            // WatchActions.hex
        if (b == null) return "";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(b.length, max); i++) s.append(String.format("%02x", b[i]));
        return b.length > max ? s + "…" : s.toString();
    }
    static String oldDebugInjectHexOf(byte[] b, int max) { StringBuilder s = new StringBuilder(); for (int i = 0; i < b.length && i < max; i++) s.append(String.format("%02x", b[i] & 0xFF)); if (b.length > max) s.append("... (").append(b.length).append(" bytes)"); return s.toString(); }
    static byte[] oldDebugInjectUnhex(String h) { h = h.replaceAll("[^0-9a-fA-F]", ""); byte[] b = new byte[h.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16); return b; }
    static byte[] oldDecoderHex(String s) {                          // FrameDecoder.hex
        if ((s.length() & 1) != 0) throw new IllegalArgumentException("odd hex length");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("bad hex");
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }
    static byte[] oldDecoderUnhex(String h) {                        // FrameDecoder.unhex
        if (h.length() % 2 != 0) return null;
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(h.charAt(2 * i), 16), lo = Character.digit(h.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null; b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }
    static String oldDecoderHexOf(byte[] b, int max) {               // FrameDecoder.hexOf
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length && i < max; i++) s.append(String.format("%02x", b[i]));
        if (b.length > max) s.append("... (").append(b.length).append(" B, -x for all)");
        return s.toString();
    }
    static String oldFormatAll(byte[] data) { StringBuilder h = new StringBuilder(); for (byte b : data) h.append(String.format("%02x", b)); return h.toString(); }   // FeatureExchange, WsmLibrary
    static String oldForDigit(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) { s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16)); } return s.toString(); }   // FrameRecorder

    // ---- what replaces them (the same expressions the callers now use) ----
    static String newWatchActionsHex(byte[] b, int max) { return b == null ? "" : Hex.of(b, max) + (b.length > max ? "…" : ""); }
    static String newDebugInjectHexOf(byte[] b, int max) { return Hex.of(b, max) + (b.length > max ? "... (" + b.length + " bytes)" : ""); }
    static String newDecoderHexOf(byte[] b, int max) { return Hex.of(b, max) + (b.length > max ? "... (" + b.length + " B, -x for all)" : ""); }

    static Object call(java.util.function.Supplier<Object> f) { try { return f.get(); } catch (IllegalArgumentException e) { return "IAE " + e.getMessage(); } }
    static boolean same(Object x, Object y) { return x instanceof byte[] && y instanceof byte[] ? Arrays.equals((byte[]) x, (byte[]) y) : java.util.Objects.equals(x, y); }

    @Test public void run() {
        System.out.println("Hex (services/util):");
        Random r = new Random(42);
        boolean enc = true, dec = true, lenient = true;
        for (int i = 0; i < 2000; i++) {
            byte[] b = new byte[r.nextInt(80)]; r.nextBytes(b);
            int max = r.nextInt(100);
            enc &= oldWatchActionsHex(b, max).equals(newWatchActionsHex(b, max))
                && oldDebugInjectHexOf(b, max).equals(newDebugInjectHexOf(b, max))
                && oldDecoderHexOf(b, max).equals(newDecoderHexOf(b, max))
                && oldFormatAll(b).equals(Hex.of(b)) && oldForDigit(b).equals(Hex.of(b));
            // decoders: valid, upper case, odd, junk characters
            String h = Hex.of(b), up = h.toUpperCase();
            String odd = h + "a", junk = h.isEmpty() ? "zz" : h.substring(0, h.length() - 1) + "g";
            for (String s : new String[]{ h, up, odd, junk }) {
                dec &= same(call(() -> oldDecoderHex(s)), call(() -> Hex.parse(s)))
                    && same(oldDecoderUnhex(s), Hex.parseOrNull(s));
            }
            String spaced = h.replaceAll("(..)", "$1 ") + (r.nextBoolean() ? "f" : "");   // hand-typed: spaces, a stray digit
            lenient &= Arrays.equals(oldDebugInjectUnhex(spaced), Hex.parseLenient(spaced));
        }
        ok("encoders: same text as all six old helpers (2000 random inputs)", enc);
        ok("strict and null-on-error decoders: same as FrameDecoder's (valid, upper case, odd, junk)", dec);
        ok("lenient decoder: same as DebugInject's (spaces, a stray last digit)", lenient);
        ok("null input: \"\" as WatchActions gave", Hex.of(null).equals("") && newWatchActionsHex(null, 5).equals(oldWatchActionsHex(null, 5)));
        ok("negative max: nothing", Hex.of(new byte[]{ 1, 2 }, -1).equals(""));
    }
}
