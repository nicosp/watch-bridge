// Tests for WsmLibrary's pure-Java part: finding Samsung's library in an APK or an APK bundle,
// and refusing anything but the audited build. Args: <env.sh> [Samsung Accessory APK, optional].
package io.github.nicosp.watchbridge.app;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

public class WsmLibraryTests {
    static int pass, fail;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) { z.putNextEntry(new ZipEntry(e.getKey())); z.write(e.getValue()); z.closeEntry(); }
        }
        return b.toByteArray();
    }
    static Map<String, byte[]> scan(byte[] zip) throws IOException { Map<String, byte[]> f = new HashMap<>(); WsmLibrary.scan(new ByteArrayInputStream(zip), f, 0); return f; }

    public static void main(String[] a) throws Exception {
        byte[] engine = "fake engine".getBytes(), bridge = "fake bridge".getBytes();
        Map<String, String> audited = new HashMap<>();
        audited.put(WsmLibrary.sha256(engine), "libwsm2.so"); audited.put(WsmLibrary.sha256(bridge), "libwsm2_jni.so");
        Map<String, byte[]> apk = new LinkedHashMap<>();
        apk.put("AndroidManifest.xml", new byte[10]); apk.put("lib/arm64-v8a/libwsm2.so", engine); apk.put("lib/arm64-v8a/libwsm2_jni.so", bridge);
        apk.put("lib/armeabi-v7a/libwsm2.so", "32-bit".getBytes());
        File dir = Files.createTempDirectory("wsmlib").toFile();

        Map<String, byte[]> found = scan(zip(apk));
        ok("APK: both arm64 libraries found, 32-bit ignored", found.size() == 2 && Arrays.equals(found.get("libwsm2.so"), engine));
        ok("audited build is installed", WsmLibrary.install(found, dir, audited) == null
            && Arrays.equals(Files.readAllBytes(new File(dir, "libwsm2_jni.so").toPath()), bridge));
        ok("installed files are read-only", !new File(dir, "libwsm2.so").canWrite());
        ok("installing again replaces them", WsmLibrary.install(found, dir, audited) == null);

        Map<String, byte[]> split = new LinkedHashMap<>(); split.put("base.apk", zip(Collections.singletonMap("classes.dex", new byte[4])));
        Map<String, byte[]> abi = new LinkedHashMap<>(apk); abi.remove("AndroidManifest.xml");
        split.put("split_config.arm64_v8a.apk", zip(abi));
        ok("APK bundle (.apks / .xapk): found inside the split APK", scan(zip(split)).size() == 2);

        File dir2 = Files.createTempDirectory("wsmlib").toFile();
        Map<String, byte[]> other = new HashMap<>(found); other.put("libwsm2.so", "patched engine".getBytes());
        String err = WsmLibrary.install(other, dir2, audited);
        ok("a different build is refused, with its hash, nothing written", err != null && err.contains(WsmLibrary.sha256("patched engine".getBytes()))
            && !new File(dir2, "libwsm2.so").exists() && !new File(dir2, "libwsm2_jni.so").exists());
        Map<String, byte[]> swapped = new HashMap<>(); swapped.put("libwsm2.so", bridge); swapped.put("libwsm2_jni.so", engine);
        ok("audited files under each other's names are refused", WsmLibrary.install(swapped, dir2, audited) != null);
        ok("an APK without the library is refused", WsmLibrary.install(scan(zip(Collections.singletonMap("classes.dex", new byte[4]))), dir2, audited) != null);
        ok("not a zip: nothing found", scan("hello".getBytes()).isEmpty());

        String env = new String(Files.readAllBytes(new File(a[0]).toPath()));
        String block = env.substring(env.indexOf("WSM_AUDITED=\""), env.indexOf("\"", env.indexOf("WSM_AUDITED=\"") + 13));
        Map<String, String> fromEnv = new HashMap<>();
        for (String l : block.split("\n")) { String[] p = l.trim().split(" "); if (p.length == 2 && p[0].matches("[0-9a-f]{64}")) fromEnv.put(p[0], p[1]); }
        ok("AUDITED matches WSM_AUDITED in env.sh", !fromEnv.isEmpty() && fromEnv.equals(WsmLibrary.AUDITED));

        if (a.length > 1 && new File(a[1]).isFile()) {
            Map<String, byte[]> real = new HashMap<>();
            try (InputStream in = new FileInputStream(a[1])) { WsmLibrary.scan(in, real, 0); }
            ok("the real Samsung Accessory APK is accepted", WsmLibrary.install(real, Files.createTempDirectory("wsmlib").toFile(), WsmLibrary.AUDITED) == null);
        } else System.out.println("  (no Samsung APK: real-APK check skipped)");

        System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
