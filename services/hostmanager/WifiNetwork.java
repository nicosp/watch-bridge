package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * A Wi-Fi network to save on the watch (mgr_wifi_networks_info_ind; HOSTMANAGER.md §5.6), typed in or
 * read from a Wi-Fi QR code. Holds a password: toString leaves it out, and nothing may log xml().
 */
public final class WifiNetwork {
    /** xml: the watch's key_sec. WPA3 has no name there, only Android's number for it (KeyMgmt.SAE). */
    public enum Security {
        WPA("WPA_PSK"), WPA3("8"), OPEN("NONE");
        final String keySec;
        Security(String keySec) { this.keySec = keySec; }
    }
    public enum Problem { NAME_MISSING, NAME_TOO_LONG, NAME_INVALID, PASSWORD_LENGTH, PASSWORD_INVALID }

    /** 802.11's limit, which the watch checks too (wifi_manager_config_create). */
    public static final int MAX_NAME_BYTES = 32;

    public final String name, password;
    public final Security security;
    public final boolean hidden;

    public WifiNetwork(String name, String password, Security security, boolean hidden) {
        this.name = name == null ? "" : name;
        this.security = security;
        this.password = password == null || security == Security.OPEN ? "" : password;
        this.hidden = hidden;
    }

    /** What is wrong with it, or null. The watch never reports a refused network, so it is checked here. */
    public Problem problem() {
        if (name.isEmpty()) return Problem.NAME_MISSING;
        if (name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) return Problem.NAME_TOO_LONG;
        if (!name.codePoints().allMatch(WifiNetwork::xmlChar)) return Problem.NAME_INVALID;
        if (security == Security.OPEN) return null;
        if (!password.codePoints().allMatch(c -> c >= 0x20 && c <= 0x7e)) return Problem.PASSWORD_INVALID;
        int n = password.length();
        if (security == Security.WPA && n == 64 && password.matches("[0-9A-Fa-f]{64}")) return null;    // the key itself
        return n < (security == Security.WPA ? 8 : 1) || n > 63 ? Problem.PASSWORD_LENGTH : null;
    }
    private static boolean xmlChar(int c) { return c >= 0x20 && c != 0x7f && !(c >= 0xd800 && c <= 0xdfff) && c != 0xfffe && c != 0xffff; }

    /**
     * WifiData, as Samsung's phone app builds it (WiFiDataAggregator.buildXMLOutput). No channel: the
     * watch skips a network whose channel isn't a 2.4 GHz frequency, and takes one without.
     * The watch files a saved network under its type and takes a router that offers WPA2 and WPA3
     * together as WPA3, so such a network must be sent as WPA3; as WPA it is saved but never used.
     */
    String xml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><configured_networks><network ssid=\"" + esc(name) + "\"><psk>" + esc(password) + "</psk>"
            + (hidden ? "<hidden>true</hidden>" : "") + "<key_sec>" + security.keySec + "</key_sec></network></configured_networks>";
    }
    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }

    /**
     * The network in a Wi-Fi QR code ("WIFI:T:WPA;S:name;P:password;H:true;;", any order, \ before
     * \ ; , : and "), or null if it isn't one the watch can take (other text, WEP, a company login).
     */
    public static WifiNetwork fromQr(String text) {
        if (text == null || !text.regionMatches(true, 0, "WIFI:", 0, 5)) return null;
        String name = null, password = null, type = ""; boolean hidden = false;
        int i = 5;
        while (i < text.length()) {
            int colon = text.indexOf(':', i); if (colon < 0) break;
            String key = text.substring(i, colon);
            StringBuilder v = new StringBuilder(); boolean quotedStart = false, quotedEnd = false;
            for (i = colon + 1; i < text.length() && text.charAt(i) != ';'; i++) {
                char c = text.charAt(i);
                if (c == '\\' && i + 1 < text.length()) { v.append(text.charAt(++i)); quotedEnd = false; continue; }
                quotedEnd = c == '"' && v.length() > 0;
                if (c == '"' && v.length() == 0) quotedStart = true;
                v.append(c);
            }
            i++;                                                           // past the ;
            // "name" in plain quotes: a name that could be read as a hexadecimal number
            String s = quotedStart && quotedEnd ? v.substring(1, v.length() - 1) : v.toString();
            switch (key.toUpperCase(Locale.ROOT)) {
                case "S": name = s; break;
                case "P": password = s; break;
                case "T": type = s.toUpperCase(Locale.ROOT); break;
                case "H": hidden = s.equalsIgnoreCase("true"); break;
                default:                                                   // R:1 (WPA3 only), and what others add
            }
        }
        if (name == null || name.isEmpty()) return null;
        Security sec;
        switch (type) {
            case "WPA": case "WPA2": case "WPA/WPA2": sec = Security.WPA; break;
            case "SAE": case "WPA3": sec = Security.WPA3; break;
            case "": case "NOPASS": sec = password == null || password.isEmpty() ? Security.OPEN : Security.WPA; break;
            default: return null;
        }
        return new WifiNetwork(name, password, sec, hidden);
    }

    @Override public String toString() { return "Wi-Fi network (" + security + (hidden ? ", hidden" : "") + ")"; }
}
