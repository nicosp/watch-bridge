package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import org.json.JSONObject;

/**
 * /system/lbs-server (ch 169): phone location for the watch. Plain UTF-8 JSON, no header,
 * dispatch by msgId substring (SALbsServerProviderImpl). Spec: docs/services/location/LOCATION.md.
 */
public final class LbsCodec {
    public static final String LOC_REQ = "lbs-tracking-location-req", LOC_RSP = "lbs-tracking-location-rsp",
        SETTING_CHECK_REQ = "lbs-location-setting-check-req", SETTING_CHECK_RSP = "lbs-location-setting-check-rsp",
        SWITCH_REQ = "lbs-switch-location-setting-req", SWITCH_RSP = "lbs-switch-location-setting-rsp",
        NTP_REQ = "lbs-ntp-time-req", NTP_RSP = "lbs-ntp-time-rsp",
        GPS_PLUS_REQ = "lbs-gps-plus-req", GPS_PLUS_RSP = "lbs-gps-plus-rsp", GPS_PLUS_FILE = "gpsPlus.dat";
    public static final int GPS = 1, WPS = 2, BATCH = 3;
    public static final int START = 1, STOP = 2, CHANGE_INTERVAL = 3, CHANGE_BATCHING = 4;
    public static final int R_DISABLED = 2, R_ENABLED = 3, R_NO_SERVICE = 4;
    public static final int SETTING_DISABLED = 1, SETTING_ENABLED = 2;
    /** GPS assistance (gps-plus): the watch's GNSS chip vendor, and the response reasons (SALbsServerModel). */
    public static final int GP_QCT = 1, GP_BRCM = 2, GP_LSI = 3;
    public static final int GP_OK = 0, GP_TIMEOUT = 1, GP_NO_NETWORK = 2, GP_UNAVAILABLE = 3;
    private LbsCodec() {}

    /** LocReq.fromJSON: interval defaults 5 s (GPS) / 20 s (WPS), batchingInterval 0. */
    public static final class Req { public int method, cmd, interval, batching; }
    public static Req parseReq(String json) {
        try {
            JSONObject o = new JSONObject(json); Req r = new Req();
            r.method = o.getInt("method");
            r.interval = o.has("interval") ? o.getInt("interval") : (r.method == GPS ? 5 : r.method == WPS ? 20 : 0);
            r.batching = o.has("batchingInterval") ? o.getInt("batchingInterval") : 0;
            r.cmd = o.getInt("cmd");
            return r;
        } catch (Exception e) { return null; }
    }

    /** One fix (platform Location getters; v_accuracy always -1 as Samsung). */
    public static final class Fix {
        public int method; public long time; public double lat, lon, alt, speed, bearing, hAcc;
        public Fix(int method, long time, double lat, double lon, double alt, double speed, double bearing, double hAcc) {
            this.method = method; this.time = time; this.lat = lat; this.lon = lon; this.alt = alt; this.speed = speed; this.bearing = bearing; this.hAcc = hAcc;
        }
    }
    private static String fields(Fix f) {
        return "\"method\":" + f.method + ",\"timestamp\":" + f.time + ",\"latitude\":" + d(f.lat) + ",\"longitude\":" + d(f.lon)
            + ",\"altitude\":" + d(f.alt) + ",\"speed\":" + d(f.speed) + ",\"bearing\":" + d(f.bearing) + ",\"h_accuracy\":" + d(f.hAcc) + ",\"v_accuracy\":-1.0";
    }
    public static byte[] fix(Fix f) { return u("{\"msgId\":\"" + LOC_RSP + "\",\"result\":1,\"reason\":0," + fields(f) + "}"); }
    /** checkPreCondition status: result 2 with reason 2 disabled / 3 enabled / 4 no provider, zeros. */
    public static byte[] status(int method, int reason) {
        return u("{\"msgId\":\"" + LOC_RSP + "\",\"result\":2,\"reason\":" + reason + ",\"method\":" + method
            + ",\"timestamp\":0,\"latitude\":0.0,\"longitude\":0.0,\"altitude\":0.0,\"speed\":0.0,\"bearing\":0.0,\"h_accuracy\":0.0,\"v_accuracy\":-1.0}");
    }
    /** Batch (method 3): result 1/reason 0 if enabled, else 2/2. */
    public static byte[] batch(List<Fix> fixes, boolean enabled) {
        StringBuilder b = new StringBuilder("{\"msgId\":\"" + LOC_RSP + "\",\"result\":" + (enabled ? 1 : 2) + ",\"reason\":" + (enabled ? 0 : 2) + ",\"method\":3,\"locationInfo\":[");
        for (int i = 0; i < fixes.size(); i++) { if (i > 0) b.append(','); b.append('{').append(fields(fixes.get(i))).append('}'); }
        return u(b.append("]}").toString());
    }
    public static byte[] settingCheck(boolean gps, boolean wps) {
        return u("{\"msgId\":\"" + SETTING_CHECK_RSP + "\",\"gpsSettings\":" + (gps ? 2 : 1) + ",\"wpsSettings\":" + (wps ? 2 : 1) + "}");
    }
    /** A third-party app can't write location_mode: NOTSUPPORTED (as Samsung's code on non-Samsung phones). */
    public static byte[] switchNotSupported() { return u("{\"msgId\":\"" + SWITCH_RSP + "\",\"result\":3}"); }
    public static byte[] ntp(long time, long uncertainty) {
        return time < 0 ? u("{\"msgId\":\"" + NTP_RSP + "\",\"result\":2,\"reason\":2,\"method\":1,\"ntptime\":-1,\"uncertainty\":-1}")
                        : u("{\"msgId\":\"" + NTP_RSP + "\",\"result\":1,\"reason\":1,\"method\":1,\"ntptime\":" + time + ",\"uncertainty\":" + uncertainty + "}");
    }
    /** GpsPlusReq.fromJSON: method required, timeout in seconds, default 60. */
    public static final class GpsPlusReq { public int method, timeout; }
    public static GpsPlusReq parseGpsPlus(String json) {
        try {
            JSONObject o = new JSONObject(json); GpsPlusReq r = new GpsPlusReq();
            r.method = o.getInt("method");
            r.timeout = o.has("timeout") ? o.getInt("timeout") : 60;
            return r;
        } catch (Exception e) { return null; }
    }
    /** SALbsServerGpsPlusDownloadService's servers, as the Galaxy Watch3 plugin (gearnplugin: Broadcom v5 LTO);
     *  null for a method Samsung doesn't know. Samsung starts at a random server and tries each once.
     *  Samsung uses http://; Watch Bridge uses https://. Samsung's xtraN.gpsonextra.net hosts are
     *  replaced by Qualcomm's xtrapathN.izatcloud.net, which serve the same files byte for byte over
     *  HTTPS (xtra1 had no HTTPS; checked 2026-12-10). REMOTE-SERVICES.md lists them. */
    public static String[] gpsPlusUrls(int method) {
        switch (method) {
            case GP_QCT: return new String[] { "https://xtrapath1.izatcloud.net/xtra2.bin", "https://xtrapath2.izatcloud.net/xtra2.bin", "https://xtrapath3.izatcloud.net/xtra2.bin" };
            case GP_BRCM: return new String[] { "https://gllto1.glpals.com/4day/v5/latest/lto2.dat", "https://gllto2.glpals.com/4day/v5/latest/lto2.dat" };
            case GP_LSI: return new String[] { "https://1.ssiloc.com/p2/22F3" };
            default: return null;
        }
    }
    /** GpsPlusRsp: result 1 with reason 0, else 2 with the reason; sent before the file. */
    public static byte[] gpsPlus(int reason, int method) {
        return u("{\"msgId\":\"" + GPS_PLUS_RSP + "\",\"method\":" + method + ",\"reason\":" + reason + ",\"result\":" + (reason == GP_OK ? 1 : 2) + "}");
    }
    private static String d(double v) { return (Double.isNaN(v) || Double.isInfinite(v)) ? "0.0" : (v == Math.rint(v) && Math.abs(v) < 1e15 ? String.format(Locale.ROOT, "%.1f", v) : Double.toString(v)); }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
