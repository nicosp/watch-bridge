import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.FeatureExchange;
import io.github.nicosp.watchbridge.services.FeatureExchange.Record;
import java.util.List;

public class FeatureExchangeTests extends Checks {
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] h(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }

    @Test public void run() {
        // Spec: docs/services/BCMSERVICE.md (Samsung DataBuilder.sendRequestData, getBluetoothVersion, getCOD, getSupportedServices).
        System.out.println("Feature exchange (/system/bcmservice):");
        ok("channel 222", FeatureExchange.CHANNEL_ID == 222);
        ok("opening requests, version 1: BT version, supported services", hex(FeatureExchange.openingRequests(false)).equals("0402010104020501"));
        ok("opening requests, version 2.0: six", hex(FeatureExchange.openingRequests(true)).equals("040201010402050104010501040206010406020104020701"));
        List<Record> rs = FeatureExchange.parse(h("05020102060502050207" + "0601050277" + "0403"));   // two, one, then a truncated tail
        ok("parse packed records, stop at a truncated one", rs.size() == 3 && rs.get(0).data[0] == 6 && rs.get(2).main == 1 && rs.get(2).sub == 5);
        ok("2 counted responses succeed for version 1", FeatureExchange.succeeded(rs.subList(0, 2), false));
        ok("not for version 2.0", !FeatureExchange.succeeded(rs.subList(0, 2), true));
        FeatureExchange.PhoneInfo me = new FeatureExchange.PhoneInfo();
        me.platformVersion = "37"; me.manufacturer = "Google"; me.btVersion = 6;
        byte[] rep = FeatureExchange.replies(FeatureExchange.parse(h("04010101" + "04020101" + "04020401" + "04020501" + "04020102")), me);
        ok("answers each request in one payload, ignores responses",
                hex(rep).equals("0b010102416e64726f6964" + "0502010206" + "070204" + "02ccbbaa" + "0502050207"));
        ok("the maker we name is neither Samsung nor an iPhone (\"LO\") to the watch",
            !FeatureExchange.MAKER.isEmpty() && !FeatureExchange.MAKER.toUpperCase(java.util.Locale.ROOT).matches(".*(SAMSUNG|LO).*"));
        ok("addresses kept out of the log text",
            new Record(6, 2, 2, "02:00:00:00:00:01".getBytes()).toString().equals("6/2/2 <address, 17 bytes>")
            && new Record(2, 2, 2, "02:00:00:00:00:01".getBytes()).toString().equals("2/2/2 <address, 17 bytes>")
            && new Record(1, 3, 2, "samsung".getBytes()).toString().equals("1/3/2 73616d73756e67"));
        ok("Wi-Fi Direct connect request -> error response, so the watch uses Bluetooth at once",
            hex(FeatureExchange.replies(FeatureExchange.parse(h("04061101")), me)).equals("04061103"));
        me.wifiDirect = true;
        ok("Wi-Fi Direct connect request -> accepted when the phone can",
            hex(FeatureExchange.replies(FeatureExchange.parse(h("04061101")), me)).equals("15060202" + "30323a30303a30303a30303a30303a3030" + "04061102"));
        ok("watch's disconnect request -> yes when idle, no while in use",
            hex(FeatureExchange.replies(FeatureExchange.parse(h("04061201")), me)).equals("04061202")
            && hex(FeatureExchange.replies(FeatureExchange.parse(h("04061201")), withBusy(me))).equals("04061203"));
        me.wifiDirect = false;
        List<Record> ip = FeatureExchange.parse(h("0e06140431302e302e302e313233"));   // 6/20/4 "10.0.0.123"
        ok("watch's IP notice found by sub and type", "10.0.0.123".equals(FeatureExchange.p2p(ip, FeatureExchange.P2P_IP_ASSIGNED, 4).text())
            && FeatureExchange.p2p(ip, FeatureExchange.P2P_IP, 2) == null);
        ok("the watch's IP is not logged", ip.get(0).toString().equals("6/20/4 <address, 10 bytes>"));
        ok("our Wi-Fi Direct MAC, lower case", hex(FeatureExchange.p2pMac("AA:BB:CC:00:00:01")).equals("15060202" + "61613a62623a63633a30303a30303a3031"));
        ok("our requests: connect, IP, disconnect, cancel", hex(FeatureExchange.p2pRequest(17)).equals("04061101")
            && hex(FeatureExchange.p2pRequest(3)).equals("04060301") && hex(FeatureExchange.p2pRequest(18)).equals("04061201")
            && hex(FeatureExchange.p2pRequest(19)).equals("04061301"));
        {
            List<String> ev = new java.util.ArrayList<>();
            FeatureExchange.P2pListener l = new FeatureExchange.P2pListener() {
                @Override public void watchMac(String m) { ev.add("mac " + m); }
                @Override public void watchIp(String i) { ev.add("ip " + i); }
                @Override public void watchWantsLink() { ev.add("wants"); }
                @Override public void connectAnswered(boolean a) { ev.add("answer " + a); }
                @Override public void watchEndsLink() { ev.add("ends"); }
            };
            FeatureExchange.PhoneInfo yes = new FeatureExchange.PhoneInfo(); yes.wifiDirect = true;
            // 6/2/2 "02:00:00:00:00:aa", 6/17/1, 6/20/4 "10.0.0.123", 6/17/3, 6/18/1
            FeatureExchange.dispatchP2p(FeatureExchange.parse(h("15060202" + "30323a30303a30303a30303a30303a6161" + "04061101" + "0e06140431302e302e302e313233" + "04061103" + "04061201")), yes, l);
            ok("Wi-Fi P2P records become events", ev.equals(List.of("mac 02:00:00:00:00:aa", "wants", "ip 10.0.0.123", "answer false", "ends")));
            ev.clear();
            FeatureExchange.dispatchP2p(FeatureExchange.parse(h("04061101" + "04061201")), withBusy(me), l);
            ok("no link wanted when we said no; no end while we use it", ev.isEmpty());
        }
        ok("nothing to answer -> null", FeatureExchange.replies(FeatureExchange.parse(h("0502010206")), me) == null);
    }

    private static FeatureExchange.PhoneInfo withBusy(FeatureExchange.PhoneInfo me) {
        FeatureExchange.PhoneInfo b = new FeatureExchange.PhoneInfo(); b.wifiDirectIdle = false; return b;
    }
}
