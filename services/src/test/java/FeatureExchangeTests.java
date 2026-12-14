import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.FeatureExchange;
import io.github.nicosp.watchbridge.services.FeatureExchange.Record;
import java.util.List;

public class FeatureExchangeTests extends Checks {
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }
    static byte[] h(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }

    @Test public void run() {
        // Spec: services/bcm/BCMSERVICE.md (Samsung DataBuilder.sendRequestData, getBluetoothVersion, getCOD, getSupportedServices).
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
        ok("addresses kept out of the log text",
            new Record(6, 2, 2, "02:00:00:00:00:01".getBytes()).toString().equals("6/2/2 <address, 17 bytes>")
            && new Record(2, 2, 2, "02:00:00:00:00:01".getBytes()).toString().equals("2/2/2 <address, 17 bytes>")
            && new Record(1, 3, 2, "samsung".getBytes()).toString().equals("1/3/2 73616d73756e67"));
        ok("Wi-Fi Direct connect request -> error response, so the watch uses Bluetooth at once",
            hex(FeatureExchange.replies(FeatureExchange.parse(h("04061101")), me)).equals("04061103"));
        ok("nothing to answer -> null", FeatureExchange.replies(FeatureExchange.parse(h("0502010206")), me) == null);
    }
}
