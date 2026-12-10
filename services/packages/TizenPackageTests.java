import io.github.nicosp.watchbridge.services.TizenPackage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Reading Tizen packages (services/packages/INSTALL.md). The distributor certificates are made with
 * keytool at run time, named like the real ones (no Samsung material in the repository).
 */
public class TizenPackageTests {
    static int pass, fail;
    static void ok(String what, boolean c) { if (c) pass++; else fail++; System.out.println((c ? "  PASS " : "  FAIL ") + what); }

    static File tmp;
    /** A PEM-less base64 certificate with this subject CN (and, optionally, a device-id SAN). */
    static String cert(String cn, String deviceIds) throws Exception {
        File ks = new File(tmp, "k" + System.nanoTime() + ".p12");
        List<String> cmd = new ArrayList<>(List.of("keytool", "-genkeypair", "-keystore", ks.getPath(), "-storepass", "testpass",
            "-alias", "a", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=" + cn + ", O=Test", "-validity", "2"));
        if (deviceIds != null) { cmd.add("-ext"); cmd.add("SAN=" + deviceIds); }
        run(cmd);
        File out = new File(tmp, "c" + System.nanoTime() + ".der");
        run(List.of("keytool", "-exportcert", "-keystore", ks.getPath(), "-storepass", "testpass", "-alias", "a", "-file", out.getPath()));
        return Base64.getMimeEncoder().encodeToString(Files.readAllBytes(out.toPath()));
    }
    static void run(List<String> cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String o = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IllegalStateException(String.join(" ", cmd) + ": " + o);
    }
    static String sig(String... certs) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\"?><Signature xmlns=\"http://www.w3.org/2000/09/xmldsig#\" Id=\"DistributorSignature\"><KeyInfo><X509Data>");
        for (String c : certs) b.append("<X509Certificate>\n").append(c).append("\n</X509Certificate>");
        return b.append("</X509Data></KeyInfo></Signature>").toString();
    }
    static byte[] zip(String... nameContent) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            for (int i = 0; i + 1 < nameContent.length; i += 2) {
                z.putNextEntry(new ZipEntry(nameContent[i])); z.write(nameContent[i + 1].getBytes(StandardCharsets.UTF_8)); z.closeEntry();
            }
        }
        return o.toByteArray();
    }
    static TizenPackage read(byte[] b) { return TizenPackage.read(new ByteArrayInputStream(b)); }

    static final String TPK_FACE = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<manifest xmlns=\"http://tizen.org/ns/packages\" api-version=\"4.0\" package=\"com.example.face\" version=\"1.2.0\">\n"
        + "  <profile name=\"wearable\"/>\n  <watch-application appid=\"com.example.face.watch\" exec=\"face\" type=\"capp\">\n    <label>Simple Face</label>\n  </watch-application>\n</manifest>";
    static final String TPK_APP = "<manifest xmlns=\"http://tizen.org/ns/packages\" api-version='2.3.2' package='org.example.timer' version='0.9'>"
        + "<ui-application appid='org.example.timer.ui' exec='timer' type='capp'><label>Timer</label></ui-application></manifest>";
    static final String WGT_FACE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<widget xmlns=\"http://www.w3.org/ns/widgets\" xmlns:tizen=\"http://tizen.org/ns/widgets\" id=\"http://x/face\" version=\"2.0.1\">\n"
        + "  <tizen:application id=\"Ab12Cd34Ef.Face\" package=\"Ab12Cd34Ef\" required_version=\"2.3.1\"/>\n  <tizen:category name=\"http://tizen.org/category/wearable_clock\"/>\n  <name>Web Face</name>\n</widget>";

    /** The test certificates: made with keytool here, or (on Android, which has no keytool) read from a file
     *  made beforehand with --make-certs <file> on a desktop JVM. */
    static Map<String, String> certs(String file) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        if (file != null && new File(file).isFile()) {
            for (String l : Files.readAllLines(new File(file).toPath())) { int i = l.indexOf('='); if (i > 0) m.put(l.substring(0, i), l.substring(i + 1)); }
            return m;
        }
        m.put("store", cert("GEAR2 PROD Public Distributor", null)); m.put("storeCa", cert("GEAR2 PROD Public CA", null));
        m.put("dev", cert("Samsung Tizen DEVELOPER Public Distributor", "uri:URN:tizen:deviceid=AAAA1111,uri:URN:tizen:deviceid=BBBB2222"));
        m.put("vd", cert("VD DEVELOPER Public Distributor", null)); m.put("tizenDefault", cert("Tizen Distributor", null)); m.put("other", cert("Someone Else", null));
        for (Map.Entry<String, String> e : m.entrySet()) e.setValue(e.getValue().replaceAll("\\s", ""));
        return m;
    }

    public static void main(String[] a) throws Exception {
        tmp = Files.createTempDirectory("tpk").toFile();
        if (a.length == 2 && a[0].equals("--make-certs")) {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : certs(null).entrySet()) b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            Files.write(new File(a[1]).toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        try {
            Map<String, String> c = certs(a.length > 0 ? a[0] : null);
            String store = c.get("store"), storeCa = c.get("storeCa"), dev = c.get("dev"), vd = c.get("vd"), tizenDefault = c.get("tizenDefault"), other = c.get("other");

            TizenPackage f = read(zip("tizen-manifest.xml", TPK_FACE, "signature1.xml", sig(store, storeCa), "author-signature.xml", "<x/>", "bin/face", "ELF"));
            ok("tpk: kind, package, version, api-version", f.kind == TizenPackage.Kind.TPK && "com.example.face".equals(f.packageId) && "1.2.0".equals(f.version) && "4.0".equals(f.requiredVersion));
            ok("tpk: watch-application -> a watch face, its appid and label", f.watchFace && "com.example.face.watch".equals(f.appId) && "Simple Face".equals(f.label));
            ok("store signature -> STORE (both certificates listed)", f.signature == TizenPackage.Signature.STORE && f.distributors.size() == 2 && f.installable());
            ok("summary mentions the face and the verdict", f.summary().startsWith("Watch face (.tpk)") && f.summary().contains("should install on any watch"));

            TizenPackage t = read(zip("tizen-manifest.xml", TPK_APP, "signature1.xml", sig(dev)));
            ok("tpk app: single-quoted attributes, not a face", !t.watchFace && "org.example.timer".equals(t.packageId) && "2.3.2".equals(t.requiredVersion) && "Timer".equals(t.label));
            ok("developer certificate -> DEVICES with its device ids", t.signature == TizenPackage.Signature.DEVICES && t.deviceIds.equals(List.of("AAAA1111", "BBBB2222")));
            ok("summary says how many watches", t.summary().contains("Signed for 2 watches"));

            TizenPackage w = read(zip("config.xml", WGT_FACE, "signature1.xml", sig(vd)));
            ok("wgt: package, app id, required version, version, name", w.kind == TizenPackage.Kind.WGT && "Ab12Cd34Ef".equals(w.packageId) && "Ab12Cd34Ef.Face".equals(w.appId)
                && "2.3.1".equals(w.requiredVersion) && "2.0.1".equals(w.version) && "Web Face".equals(w.label));
            ok("wgt: wearable_clock category -> a watch face", w.watchFace);
            TizenPackage gear = read(zip("config.xml", WGT_FACE.replace("http://tizen.org/category/wearable_clock", "com.samsung.wmanager.WATCH_CLOCK"), "signature1.xml", sig(vd)));
            ok("wgt: older Gear category (com.samsung.wmanager.WATCH_CLOCK) -> a watch face", gear.watchFace);
            ok("VD DEVELOPER (2025+ certificates) -> REFUSED", w.signature == TizenPackage.Signature.REFUSED);
            ok("Tizen Studio default distributor -> REFUSED", read(zip("config.xml", WGT_FACE, "signature1.xml", sig(tizenDefault))).signature == TizenPackage.Signature.REFUSED);
            ok("unknown distributor -> UNKNOWN", read(zip("config.xml", WGT_FACE, "signature1.xml", sig(other))).signature == TizenPackage.Signature.UNKNOWN);
            ok("store anywhere in the chain wins", read(zip("config.xml", WGT_FACE, "signature1.xml", sig(other, storeCa))).signature == TizenPackage.Signature.STORE);

            TizenPackage u = read(zip("config.xml", WGT_FACE));
            ok("no signature1.xml -> UNSIGNED, still readable", u.signature == TizenPackage.Signature.UNSIGNED && u.installable());
            TizenPackage n = read(zip("readme.txt", "hello"));
            ok("zip without a manifest -> not installable, with a reason", !n.installable() && n.problems.get(0).contains("not a Tizen package"));
            TizenPackage g = read("not a zip at all".getBytes(StandardCharsets.UTF_8));
            ok("not a zip -> not installable, never throws", !g.installable() && g.problems.get(0).contains("zip"));
            TizenPackage bad = read(zip("config.xml", WGT_FACE, "signature1.xml", sig("bm90IGEgY2VydA==")));
            ok("garbage certificate -> a problem, not a crash", bad.problems.stream().anyMatch(s -> s.contains("certificate")) && bad.signature == TizenPackage.Signature.UNSIGNED);
            TizenPackage noId = read(zip("tizen-manifest.xml", "<manifest api-version=\"4.0\"><watch-application appid=\"x\"/></manifest>"));
            ok("manifest without a package id -> not installable", !noId.installable() && noId.problems.stream().anyMatch(s -> s.contains("package id")));
            ok("versions: 5.5 >= 4.0, 4.0 >= 4.0.0, 2.3.1 < 2.3.2, 3 < 4.0", TizenPackage.versionAtLeast("5.5", "4.0") && TizenPackage.versionAtLeast("4.0", "4.0.0")
                && !TizenPackage.versionAtLeast("2.3.1", "2.3.2") && !TizenPackage.versionAtLeast("3", "4.0"));
            ok("versions: unreadable -> null", TizenPackage.versionAtLeast("x.5", "4.0") == null && TizenPackage.versionAtLeast(null, "4.0") == null);
        } finally {
            File[] l = tmp.listFiles(); if (l != null) for (File x : l) x.delete(); tmp.delete();
        }
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
