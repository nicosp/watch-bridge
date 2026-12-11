package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Samsung's WSM library (libwsm2.so + libwsm2_jni.so), which most watches need before they talk to
 * the phone. A build can bundle it (app/build-app.sh with Samsung's APK), or it is built without it
 * (our own bridge, app/wsm-jni, is built in) and the user adds libwsm2.so here from Samsung Accessory
 * Service: the app installed on this phone, an APK / APK bundle file, or libwsm2.so itself. It only
 * ever runs in the isolated WSM process (secure/WsmService), which gets the added file as a descriptor. Only the privacy-audited builds are accepted (AUDITED, the same hashes as
 * WSM_AUDITED in env.sh; see SAMSUNG-BLOB.md). Nothing else is taken from Samsung's APK.
 */
final class WsmLibrary {
    private WsmLibrary() {}

    static final String SAMSUNG_PACKAGE = "com.samsung.accessory";
    /** How to get the library, for people (linked from the app). */
    static final String HELP_URL = "https://github.com/nicosp/watch-bridge/blob/main/GET-SAMSUNG-LIBRARY.md";
    static final String ENGINE = "libwsm2.so", BRIDGE = "libwsm2_jni.so";
    /** sha256 -> file name. Keep in sync with WSM_AUDITED in env.sh (run-all-tests.sh checks). */
    static final Map<String, String> AUDITED;
    static {
        Map<String, String> m = new HashMap<>();
        m.put("1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8", ENGINE);
        m.put("d2f95e2d85082150fbecaec87e35ca5656123445f5c99a7d62168aed1a6bd93a", BRIDGE);
        AUDITED = Collections.unmodifiableMap(m);
    }
    private static final String ABI_DIR = "lib/arm64-v8a/";

    static File dir(Context c) { return new File(c.getFilesDir(), "wsm"); }

    /** The added libwsm2.so, or null when the APK bundles the library (what WsmHost needs). */
    static File engineFile(Context c) { return bundled(c) ? null : new File(dir(c), ENGINE); }

    private static boolean inApk(Context c, String name) {
        try (ZipFile z = new ZipFile(c.getApplicationInfo().sourceDir)) { return z.getEntry(ABI_DIR + name) != null; }
        catch (IOException e) { return false; }
    }
    /** Built into this APK. */
    static boolean bundled(Context c) { return inApk(c, ENGINE); }
    /** Not bundled: our bridge is built in, so only libwsm2.so is needed (and kept). */
    static boolean engineOnly(Context c) { return !inApk(c, ENGINE); }
    /** Added by the user. */
    static boolean added(Context c) { return new File(dir(c), ENGINE).isFile(); }
    static boolean available(Context c) { return bundled(c) || added(c); }

    /** Samsung Accessory Service installed on this phone, or null. */
    static ApplicationInfo installedSamsungApp(Context c) {
        try { return c.getPackageManager().getApplicationInfo(SAMSUNG_PACKAGE, 0); } catch (Exception e) { return null; }
    }

    /** From the installed Samsung Accessory Service (base APK and its splits). Null on success, else why not. */
    static String addFromInstalled(Context c) {
        ApplicationInfo ai = installedSamsungApp(c);
        if (ai == null) return "Samsung Accessory Service is not installed on this phone.";
        Map<String, byte[]> found = new HashMap<>();
        List<String> apks = new ArrayList<>(); apks.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) Collections.addAll(apks, ai.splitSourceDirs);
        try {
            for (String apk : apks) try (InputStream in = new FileInputStream(apk)) { scan(in, found, 0); }
        } catch (IOException e) { return "Could not read Samsung Accessory Service: " + e.getMessage(); }
        return install(found, dir(c), AUDITED, engineOnly(c));
    }
    /** From a file the user picked: libwsm2.so itself, an APK, or an APK bundle (.apks / .xapk / .apkm). */
    static String addFromStream(Context c, InputStream in) {
        Map<String, byte[]> found = new HashMap<>();
        try { read(in, found, AUDITED); } catch (IOException e) { return "Could not read the file: " + e.getMessage(); }
        return install(found, dir(c), AUDITED, engineOnly(c));
    }
    static void remove(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    // --- pure Java below (tested on the desktop: app/test/WsmLibraryTests.java) ---

    /** A picked file: a bare library (ELF; the hash check decides which one it is) or a zip. */
    static void read(InputStream in, Map<String, byte[]> found, Map<String, String> audited) throws IOException {
        BufferedInputStream b = new BufferedInputStream(in);
        b.mark(4); byte[] magic = new byte[4]; int n = b.read(magic); b.reset();
        if (n == 4 && magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F') {
            byte[] so = readAll(b, 32 << 20);
            String name = audited.get(sha256(so));
            found.put(name != null ? name : ENGINE, so);                    // unknown: checked (and refused) as the engine
        } else scan(b, found, 0);
    }
    /** Collects lib/arm64-v8a/libwsm2*.so from a zip, looking inside nested APKs (bundles, depth 2). */
    static void scan(InputStream in, Map<String, byte[]> found, int depth) throws IOException {
        ZipInputStream z = new ZipInputStream(in);
        for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
            String n = e.getName();
            if (n.equals(ABI_DIR + ENGINE) || n.equals(ABI_DIR + BRIDGE)) found.put(n.substring(ABI_DIR.length()), readAll(z, 32 << 20));
            else if (depth < 2 && n.endsWith(".apk")) scan(new ByteArrayInputStream(readAll(z, 256 << 20)), found, depth + 1);
            if (found.size() == 2) return;
        }
    }
    /** Checks the needed files against the audited hashes, then writes them read-only. Null on success.
     *  engineOnly: only libwsm2.so is needed and kept (our bridge is built in). */
    static String install(Map<String, byte[]> found, File dir, Map<String, String> audited, boolean engineOnly) {
        String[] need = engineOnly ? new String[]{ ENGINE } : new String[]{ ENGINE, BRIDGE };
        for (String f : need) if (!found.containsKey(f))
            return "This file doesn't contain " + (engineOnly ? ENGINE : ENGINE + " and " + BRIDGE) + " for arm64 phones"
                + (found.isEmpty() ? "" : " (it has " + String.join(", ", found.keySet()) + ")")
                + ". It is in Samsung Accessory Service (com.samsung.accessory), under " + ABI_DIR + ".";
        StringBuilder bad = new StringBuilder();
        for (String f : need) {
            String h = sha256(found.get(f));
            if (!f.equals(audited.get(h))) bad.append("\n").append(f).append(": ").append(h);
        }
        if (bad.length() > 0)
            return "This is a different build of Samsung's library from the one Watch Bridge has checked (see SAMSUNG-BLOB.md), so it was not added:"
                + bad + "\nTry the Samsung Accessory Service version named in the guide (How to get it).";
        dir.mkdirs();
        try {
            for (String f : need) {
                File tmp = new File(dir, f + ".tmp"), dst = new File(dir, f);
                try (OutputStream o = new FileOutputStream(tmp)) { o.write(found.get(f)); }
                dst.delete();
                if (!tmp.renameTo(dst)) throw new IOException("rename " + tmp);
                dst.setWritable(false, false); dst.setReadOnly();
            }
        } catch (IOException e) { return "Could not save the library: " + e.getMessage(); }
        return null;
    }
    static String sha256(byte[] b) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
            return s.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > max) throw new IOException("entry too large"); }
        return o.toByteArray();
    }
}
