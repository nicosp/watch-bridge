package io.github.nicosp.watchbridge.app;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Check for updates" (Settings, About): asks GitHub which release is the latest, only when the user
 * taps it. Not in the F-Droid and Play builds (R.bool.check_updates), whose stores update the app.
 */
final class Updates {
    private Updates() {}
    /** GitHub redirects this to the newest release's page, leaving out prereleases and drafts. */
    static final String LATEST = "https://github.com/nicosp/watch-bridge/releases/latest";
    private static final Pattern TAG = Pattern.compile("/releases/tag/v(\\d+(?:\\.\\d+)*)$");
    private static final int TIMEOUT_MS = 10_000;

    /** The latest release's version, like "1.2.3". Blocks: not on the main thread. */
    static String latest() throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(LATEST).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS); c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);                       // where it points is the answer
            c.setRequestMethod("HEAD");
            c.setRequestProperty("User-Agent", "WatchBridge");         // Android's own names the phone model
            int code = c.getResponseCode();
            String v = versionOf(c.getHeaderField("Location"));
            if (v == null) throw new IOException("no release in the answer (HTTP " + code + ")");
            return v;
        } finally { c.disconnect(); }
    }

    /** The version in a release page's address; null if it isn't one. */
    static String versionOf(String url) {
        Matcher m = url == null ? null : TAG.matcher(url);
        return m != null && m.find() ? m.group(1) : null;
    }

    /** Whether a release is newer than the installed version. A test build ("1.2.3-dev") counts as the
     *  version it is named after, and one without a number as older than any release. */
    static boolean newer(String release, String installed) {
        int[] r = numbers(release), i = numbers(installed);
        for (int n = 0; n < Math.max(r.length, i.length); n++) {
            int a = n < r.length ? r[n] : 0, b = n < i.length ? i[n] : 0;
            if (a != b) return a > b;
        }
        return false;
    }
    private static int[] numbers(String version) {
        Matcher m = Pattern.compile("^\\d{1,6}(?:\\.\\d{1,6})*").matcher(version);
        if (!m.find()) return new int[0];
        String[] parts = m.group().split("\\.");
        int[] n = new int[parts.length];
        for (int k = 0; k < n.length; k++) n[k] = Integer.parseInt(parts[k]);
        return n;
    }
}
