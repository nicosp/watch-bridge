package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The "feature exchange" on /system/bcmservice (channel 222): the phone is the consumer and
 * opens the connection; on connect it asks the watch's connection manager a few Bluetooth
 * questions and answers the watch's own. Samsung's phone side is DataExchanger / DataBuilder in
 * the Watch3 plugin (hostmanager/connectionmanager/sap); see BCMSERVICE.md.
 *
 * <p>Record: {@code [len u8, header included][main u8][sub u8][type u8][data]}; several records
 * may share one payload.
 */
public final class FeatureExchange {
    private FeatureExchange() {}

    public static final String PROFILE = "/system/bcmservice";
    public static final int CHANNEL_ID = 222;

    public static final int MAIN_GENERIC = 1, MAIN_BLUETOOTH = 2, MAIN_WIFIP2P = 6;
    public static final int TYPE_REQUEST = 1, TYPE_RESPONSE = 2, TYPE_RESPONSE_ERROR = 3, TYPE_NOTIFICATION = 4;
    // MAIN_GENERIC subs
    public static final int GEN_PLATFORM_NAME = 1, GEN_PLATFORM_VERSION = 2, GEN_MANUFACTURER = 3, GEN_PDU_VERSION = 4, GEN_NETWORK_TYPES = 5;
    // MAIN_BLUETOOTH subs
    public static final int BT_VERSION = 1, BT_MAC = 2, BT_COD = 4, BT_SUPPORTED_SERVICES = 5, BT_RANDOM_LE = 6, BT_RSSI = 7;
    // MAIN_WIFIP2P subs (docs/re/WIFI-DIRECT.md §1)
    public static final int P2P_MAC = 2, P2P_IP = 3, P2P_CONNECT = 17, P2P_DISCONNECT = 18, P2P_CANCEL = 19, P2P_IP_ASSIGNED = 20;

    public static final class Record {
        public final int main, sub, type; public final byte[] data;
        public Record(int main, int sub, int type, byte[] data) { this.main = main; this.sub = sub; this.type = type; this.data = data; }
        public String text() { return new String(data, StandardCharsets.UTF_8); }
        /** An address of the phone or the watch (Bluetooth, random LE, Wi-Fi P2P): kept out of logs. */
        public boolean isAddress() {
            return (main == MAIN_BLUETOOTH && (sub == BT_MAC || sub == BT_RANDOM_LE)) || (main == MAIN_WIFIP2P && (sub == P2P_MAC || sub == P2P_IP || sub == P2P_IP_ASSIGNED));
        }
        @Override public String toString() {
            if (data.length == 0) return main + "/" + sub + "/" + type;
            return main + "/" + sub + "/" + type + " " + (isAddress() ? "<address, " + data.length + " bytes>" : Hex.of(data));
        }
    }

    /** What the phone says about itself. */
    public static final class PhoneInfo {
        public String platformVersion = "0", manufacturer = "", btAddress = "";
        public int btVersion = 5;
        /** Answer the watch's Wi-Fi Direct request with "yes" (6/17/2) rather than "can't" (6/17/3). */
        public boolean wifiDirect;
        /** Whether nothing on the phone still uses the Wi-Fi Direct link: the answer to the watch's 6/18/1. */
        public boolean wifiDirectIdle = true;
        /** The phone's Wi-Fi Direct MAC as the watch should know it (see p2pMac). */
        public String p2pMac = P2P_MAC_PLACEHOLDER;
    }

    /**
     * The phone's maker for 1/3: the same on every phone, whatever the host manager tells the watch.
     * The watch's connection manager opens call audio (HFP) itself when the host manager connects, but
     * only to a phone whose maker isn't Samsung: Samsung's app opens it from the phone on those, which an
     * ordinary app can't. The name must not contain "SAMSUNG", or "LO" (an iPhone), in any case
     * (BCMSERVICE.md, "Call audio").
     */
    public static final String MAKER = "Generic";

    /** What the phone tells the watch as its Wi-Fi Direct MAC when Android won't say (it gives apps
     *  only this anonymised value). The watch needs some value: see p2pMac. */
    public static final String P2P_MAC_PLACEHOLDER = "02:00:00:00:00:00";

    /**
     * The phone's Wi-Fi Direct MAC (6/2/2), sent unasked before each Wi-Fi Direct connect. The watch
     * keeps it on the phone's device (mod_p2p `wc_device_set_mac_address`) and finds the phone by it
     * when the TCP link comes up: without it weconn can't tie the link to the phone ("can't found
     * device"), the watch's app never hears the link is up and falls back to Bluetooth after 60 s
     * (docs/re/WIFI-DIRECT.md §9). Otherwise only its cancel uses it, so a placeholder serves.
     */
    public static byte[] p2pMac(String mac) { return record(MAIN_WIFIP2P, P2P_MAC, TYPE_RESPONSE, utf8(mac.toLowerCase(Locale.ROOT))); }

    /** A Wi-Fi P2P record of ours (docs/re/WIFI-DIRECT.md §1): connect 6/17/1, IP 6/3/1, disconnect 6/18/1, cancel 6/19/1. */
    public static byte[] p2pRequest(int sub) { return record(MAIN_WIFIP2P, sub, TYPE_REQUEST, new byte[0]); }

    /** The watch's Wi-Fi P2P records (docs/re/WIFI-DIRECT.md §1) as events, after replies() has answered them. */
    public interface P2pListener {
        /** 6/2/2: the watch's Wi-Fi Direct MAC, the address to connect to. */
        default void watchMac(String mac) {}
        /** 6/20/4 or 6/3/2: the watch's Wi-Fi Direct IP; it listens there on TCP. */
        default void watchIp(String ip) {}
        /** 6/17/1, answered "yes": the watch wants the link (to send pictures). */
        default void watchWantsLink() {}
        /** 6/17/2 or 6/17/3: the watch's answer to our connect request. */
        default void connectAnswered(boolean accepted) {}
        /** 6/18/1, answered "yes": the watch is done with the link. */
        default void watchEndsLink() {}
    }

    /** Tell the listener what the watch's Wi-Fi P2P records in this payload mean. */
    public static void dispatchP2p(List<Record> in, PhoneInfo me, P2pListener l) {
        for (Record r : in) {
            if (r.main != MAIN_WIFIP2P) continue;
            switch (r.sub) {
                case P2P_MAC:
                    if (r.type == TYPE_RESPONSE && r.data.length > 0) l.watchMac(r.text().trim());
                    break;
                case P2P_IP:
                case P2P_IP_ASSIGNED:
                    if ((r.type == TYPE_RESPONSE || r.type == TYPE_NOTIFICATION) && r.data.length > 0) l.watchIp(r.text().trim());
                    break;
                case P2P_CONNECT:
                    if (r.type == TYPE_REQUEST) { if (me.wifiDirect) l.watchWantsLink(); }
                    else if (r.type == TYPE_RESPONSE || r.type == TYPE_RESPONSE_ERROR) l.connectAnswered(r.type == TYPE_RESPONSE);
                    break;
                case P2P_DISCONNECT:
                    if (r.type == TYPE_REQUEST && me.wifiDirectIdle) l.watchEndsLink();
                    break;
                default:
                    break;
            }
        }
    }

    /** The watch's Wi-Fi P2P record of this sub-command and type in a payload, or null. */
    public static Record p2p(List<Record> in, int sub, int type) {
        for (Record r : in) if (r.main == MAIN_WIFIP2P && r.sub == sub && r.type == type) return r;
        return null;
    }

    static byte[] record(int main, int sub, int type, byte[] data) {
        byte[] r = new byte[4 + data.length];
        r[0] = (byte) r.length; r[1] = (byte) main; r[2] = (byte) sub; r[3] = (byte) type;
        System.arraycopy(data, 0, r, 4, data.length);
        return r;
    }

    /** The phone's opening requests (DataBuilder.sendRequestData): two, or six when the watch's
     *  bcmservice is version 2.0. */
    public static byte[] openingRequests(boolean v2) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(record(MAIN_BLUETOOTH, BT_VERSION, TYPE_REQUEST, new byte[0]));
        o.writeBytes(record(MAIN_BLUETOOTH, BT_SUPPORTED_SERVICES, TYPE_REQUEST, new byte[0]));
        if (v2) {
            o.writeBytes(record(MAIN_GENERIC, GEN_NETWORK_TYPES, TYPE_REQUEST, new byte[0]));
            o.writeBytes(record(MAIN_BLUETOOTH, BT_RANDOM_LE, TYPE_REQUEST, new byte[0]));
            o.writeBytes(record(MAIN_WIFIP2P, P2P_MAC, TYPE_REQUEST, new byte[0]));
            o.writeBytes(record(MAIN_BLUETOOTH, BT_RSSI, TYPE_REQUEST, new byte[0]));
        }
        return o.toByteArray();
    }

    /** Records in one payload. Stops at a malformed one, unlike Samsung's loop, which spins. */
    public static List<Record> parse(byte[] p) {
        List<Record> out = new ArrayList<>();
        int i = 0;
        while (i + 4 <= p.length) {
            int len = p[i] & 0xFF;
            if (len < 4 || i + len > p.length) break;
            byte[] d = new byte[len - 4];
            System.arraycopy(p, i + 4, d, 0, d.length);
            out.add(new Record(p[i + 1] & 0xFF, p[i + 2] & 0xFF, p[i + 3] & 0xFF, d));
            i += len;
        }
        return out;
    }

    /** One payload answering every REQUEST record, as DataBuilder does; null if nothing to answer. */
    public static byte[] replies(List<Record> in, PhoneInfo me) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (Record r : in) {
            if (r.type != TYPE_REQUEST) continue;
            byte[] a = answer(r, me);
            if (a != null) o.writeBytes(a);
        }
        return o.size() == 0 ? null : o.toByteArray();
    }

    static byte[] answer(Record r, PhoneInfo me) {
        if (r.main == MAIN_GENERIC) switch (r.sub) {
            case GEN_PLATFORM_NAME:    return record(MAIN_GENERIC, r.sub, TYPE_RESPONSE, utf8("Android"));
            case GEN_PLATFORM_VERSION: return record(MAIN_GENERIC, r.sub, TYPE_RESPONSE, utf8(me.platformVersion));
            case GEN_MANUFACTURER:     return record(MAIN_GENERIC, r.sub, TYPE_RESPONSE, utf8(me.manufacturer));
            case GEN_PDU_VERSION:      return record(MAIN_GENERIC, r.sub, TYPE_RESPONSE, utf8("1.5"));
            default: return null;
        }
        if (r.main == MAIN_BLUETOOTH) switch (r.sub) {
            case BT_VERSION:            return record(MAIN_BLUETOOTH, r.sub, TYPE_RESPONSE, new byte[]{ (byte) me.btVersion });
            case BT_MAC:                return record(MAIN_BLUETOOTH, r.sub, TYPE_RESPONSE, utf8(me.btAddress));
            case BT_COD:                return record(MAIN_BLUETOOTH, r.sub, TYPE_RESPONSE, new byte[]{ (byte) 0xCC, (byte) 0xBB, (byte) 0xAA });   // Samsung's fixed value
            case BT_SUPPORTED_SERVICES: return record(MAIN_BLUETOOTH, r.sub, TYPE_RESPONSE, new byte[]{ 7 });   // BLE autoconnect, auto-lock, power save; no random LE address
            default: return null;
        }
        // The watch asks for Wi-Fi Direct before sending pictures (docs/re/WIFI-DIRECT.md §3). "Yes" only
        // when the phone can do it now; otherwise "can't", as Samsung does without the watch's P2P
        // address (WifiP2pHandler.onConnectRequested). Unanswered, the watch waits 60 s before using
        // Bluetooth; on the error it switches Wi-Fi Direct off at once (weconn mod_p2p, FINDINGS §74).
        if (r.main == MAIN_WIFIP2P && r.sub == P2P_CONNECT) {
            if (!me.wifiDirect) return record(MAIN_WIFIP2P, r.sub, TYPE_RESPONSE_ERROR, new byte[0]);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.writeBytes(p2pMac(me.p2pMac));                                   // first: the watch needs it to find the link
            o.writeBytes(record(MAIN_WIFIP2P, r.sub, TYPE_RESPONSE, new byte[0]));
            return o.toByteArray();
        }
        // The watch wants to tear the link down: yes unless a transfer of ours still uses it (WPH:283-291).
        if (r.main == MAIN_WIFIP2P && r.sub == P2P_DISCONNECT) return record(MAIN_WIFIP2P, r.sub, me.wifiDirectIdle ? TYPE_RESPONSE : TYPE_RESPONSE_ERROR, new byte[0]);
        return null;
    }

    /** Samsung's success rule: the watch's counted responses in one payload, 4 for 2.0, else 2. */
    public static boolean succeeded(List<Record> in, boolean v2) {
        int n = 0;
        for (Record r : in) {
            if (r.main == MAIN_GENERIC && r.sub == GEN_NETWORK_TYPES && r.type == TYPE_RESPONSE) n++;
            else if (r.main == MAIN_BLUETOOTH && r.sub == BT_VERSION && r.type == TYPE_RESPONSE && r.data.length > 0 && r.data[0] != 0) n++;
            else if (r.main == MAIN_BLUETOOTH && r.sub == BT_SUPPORTED_SERVICES && r.type == TYPE_RESPONSE) n++;
            else if (r.main == MAIN_WIFIP2P && r.sub == P2P_MAC && (r.type == TYPE_RESPONSE || r.type == TYPE_RESPONSE_ERROR)) n++;
        }
        return n == (v2 ? 4 : 2);
    }

    private static byte[] utf8(String s) { return (s == null ? "" : s).getBytes(StandardCharsets.UTF_8); }
}
