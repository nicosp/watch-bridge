package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * What a Tizen watch package file is, and whether a watch is likely to install it, read before
 * Watch Bridge sends it (docs/services/packages/INSTALL.md). A package is a zip: a .tpk (native) with
 * tizen-manifest.xml, or a .wgt (web) with config.xml; watch faces are both kinds.
 *
 * The watch checks the package's distributor signature (signature1.xml) and refuses what it doesn't
 * trust. As far as is known (INSTALL.md §3): packages with their Galaxy Store signature install on
 * any watch; developer-signed ones only on the watches (DUIDs) they list; packages signed with
 * Tizen Studio's default certificate, or with the certificates Samsung has issued since 2025, are
 * refused. Nothing here is a guarantee: only the watch decides.
 */
public final class TizenPackage {
    public enum Kind { TPK, WGT, UNKNOWN }
    public enum Signature {
        /** Galaxy Store / Samsung production distributor: should install on any watch. */
        STORE("Galaxy Store signature: should install on any watch"),
        /** Samsung developer distributor certificate: only on the watches it lists. */
        DEVICES("Developer signature: installs only on the watches it was signed for"),
        /** A distributor the watches are known to refuse (Tizen Studio default, new TV-chain certificates). */
        REFUSED("Signed with a certificate watches refuse: it will most likely fail"),
        /** No distributor signature at all. */
        UNSIGNED("Not signed for distribution: watches refuse it"),
        UNKNOWN("Unknown signature: the watch decides");
        public final String text;
        Signature(String t) { text = t; }
    }

    public Kind kind = Kind.UNKNOWN;
    public String packageId, appId, version, label, requiredVersion;
    public boolean watchFace;
    public Signature signature = Signature.UNSIGNED;
    /** Subject common names of the distributor certificates (leaf first). */
    public final List<String> distributors = new ArrayList<>();
    /** Device ids a developer distributor certificate lists (empty otherwise). */
    public final List<String> deviceIds = new ArrayList<>();
    public final List<String> problems = new ArrayList<>();

    private static final int MAX_ENTRY = 1 << 20;                   // manifests and signatures are small

    /** Reads a package from its bytes; never throws (problems are listed). */
    public static TizenPackage read(InputStream in) {
        TizenPackage p = new TizenPackage();
        String manifest = null, config = null, signature = null;
        try (ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e; int entries = 0;
            while ((e = z.getNextEntry()) != null) {
                entries++;
                String n = e.getName();
                if (n.equals("tizen-manifest.xml")) manifest = text(z);
                else if (n.equals("config.xml")) config = text(z);
                else if (n.equals("signature1.xml")) signature = text(z);
            }
            if (entries == 0) { p.problems.add("not a zip file: a .tpk or .wgt is a zip"); return p; }
        } catch (Exception e) { p.problems.add("can't read the file as a package: " + e.getMessage()); return p; }

        if (manifest != null) {
            p.kind = Kind.TPK;
            String root = element(manifest, "manifest");
            p.packageId = attr(root, "package"); p.version = attr(root, "version"); p.requiredVersion = attr(root, "api-version");
            p.watchFace = manifest.contains("<watch-application");
            String app = element(manifest, p.watchFace ? "watch-application" : "ui-application");
            if (app == null) app = element(manifest, "service-application");
            p.appId = attr(app, "appid");
            p.label = inner(manifest, "label");
        } else if (config != null) {
            p.kind = Kind.WGT;
            String app = element(config, "tizen:application");
            p.packageId = attr(app, "package"); p.appId = attr(app, "id"); p.requiredVersion = attr(app, "required_version");
            p.version = attr(element(config, "widget"), "version");
            // the Tizen category (wearable_clock), or the older Gear one that 2016-2017 store faces use
            p.watchFace = config.contains("wearable_clock") || config.contains("com.samsung.wmanager.WATCH_CLOCK");
            p.label = inner(config, "name");
        } else p.problems.add("no tizen-manifest.xml or config.xml: not a Tizen package");
        if (p.packageId == null && p.kind != Kind.UNKNOWN) p.problems.add("the manifest names no package id");

        if (signature == null) p.signature = Signature.UNSIGNED;
        else p.readSignature(signature);
        return p;
    }

    private void readSignature(String xml) {
        Matcher m = Pattern.compile("<(?:\\w+:)?X509Certificate>([^<]+)</(?:\\w+:)?X509Certificate>").matcher(xml);
        List<String> names = new ArrayList<>();
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            while (m.find()) {
                byte[] der = Base64.getMimeDecoder().decode(m.group(1).trim());
                X509Certificate c = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
                String subject = cn(c.getSubjectX500Principal().getName()), issuer = cn(c.getIssuerX500Principal().getName());
                if (subject != null) { distributors.add(subject); names.add(subject); }
                if (issuer != null) names.add(issuer);
                Collection<List<?>> san = c.getSubjectAlternativeNames();
                if (san != null) for (List<?> s : san) {
                    String v = String.valueOf(s.get(1));
                    int i = v.toLowerCase(Locale.ROOT).indexOf("deviceid=");
                    if (i >= 0) deviceIds.add(v.substring(i + 9));
                }
            }
        } catch (Exception e) { problems.add("unreadable distributor certificate: " + e.getMessage()); }
        signature = classify(names, !deviceIds.isEmpty());
    }

    /** From the certificate names in the distributor chain (INSTALL.md §3). */
    static Signature classify(List<String> names, boolean listsDevices) {
        if (names.isEmpty()) return Signature.UNSIGNED;
        boolean store = false, dev = false, refused = false;
        for (String n : names) {
            String s = n.toUpperCase(Locale.ROOT);
            if (s.contains("GEAR2 PROD") || s.equals("SAMSUNG TIZEN PARTNER") || s.startsWith("TIZEN STORE")) store = true;
            else if (s.contains("SAMSUNG TIZEN DEVELOPER")) dev = true;
            else if (s.startsWith("VD DEVELOPER") || s.contains("TIZEN DEVELOPERS CA") || s.contains("TIZEN DISTRIBUTOR") || s.contains("TIZEN-DISTRIBUTOR")) refused = true;
        }
        if (store) return Signature.STORE;
        if (refused) return Signature.REFUSED;
        if (dev || listsDevices) return Signature.DEVICES;
        return Signature.UNKNOWN;
    }

    /** One line per fact, for the confirmation dialog. */
    public String summary() {
        StringBuilder b = new StringBuilder();
        b.append(watchFace ? "Watch face" : "Watch app").append(kind == Kind.UNKNOWN ? "" : " (." + kind.name().toLowerCase(Locale.ROOT) + ")").append('\n');
        if (label != null) b.append("Name: ").append(label).append('\n');
        if (packageId != null) b.append("Package: ").append(packageId).append(version != null ? " " + version : "").append('\n');
        if (requiredVersion != null) b.append("Needs Tizen ").append(requiredVersion).append(" or later\n");
        b.append(signature.text);
        if (!distributors.isEmpty()) b.append(" (").append(String.join(" / ", distributors)).append(')');
        b.append('\n');
        if (!deviceIds.isEmpty()) b.append("Signed for ").append(deviceIds.size()).append(deviceIds.size() == 1 ? " watch\n" : " watches\n");
        for (String p : problems) b.append("Problem: ").append(p).append('\n');
        return b.toString().trim();
    }
    /** have >= need, numerically, missing parts counting as 0 ("4.0" >= "4.0.0"); null when either can't be read. */
    public static Boolean versionAtLeast(String have, String need) {
        if (have == null || need == null) return null;
        String[] a = have.trim().split("\\."), b = need.trim().split("\\.");
        try {
            for (int i = 0; i < Math.max(a.length, b.length); i++) {
                int x = i < a.length ? Integer.parseInt(a[i]) : 0, y = i < b.length ? Integer.parseInt(b[i]) : 0;
                if (x != y) return x > y;
            }
            return true;
        } catch (NumberFormatException e) { return null; }
    }
    /** Worth sending at all: a Tizen package with a readable manifest. */
    public boolean installable() { return kind != Kind.UNKNOWN && packageId != null; }

    // ---- small XML helpers (the manifests are simple; no parser needed on both runtimes) ----
    private static String text(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > MAX_ENTRY) throw new IllegalStateException("manifest too large"); }
        return o.toString(StandardCharsets.UTF_8.name());
    }
    /** The start tag of the first element with this name, or null. */
    static String element(String xml, String name) {
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + "(\\s[^>]*)?/?>", Pattern.DOTALL).matcher(xml);
        return m.find() ? m.group() : null;
    }
    static String attr(String tag, String name) {
        if (tag == null) return null;
        Matcher m = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')").matcher(tag);
        return m.find() ? (m.group(2) != null ? m.group(2) : m.group(3)) : null;
    }
    static String inner(String xml, String name) {
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + "(?:\\s[^>]*)?>([^<]*)</" + Pattern.quote(name) + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : null;
    }
    private static String cn(String dn) {
        Matcher m = Pattern.compile("(?:^|,)\\s*CN=((?:\\\\.|[^,])*)").matcher(dn);
        return m.find() ? m.group(1).replace("\\", "").trim() : null;
    }
}
