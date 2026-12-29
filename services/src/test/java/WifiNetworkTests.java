import io.github.nicosp.watchbridge.testing.Checks;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WifiNetwork;
import io.github.nicosp.watchbridge.services.WifiNetwork.Problem;
import io.github.nicosp.watchbridge.services.WifiNetwork.Security;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Wi-Fi networks for the watch: QR codes, checks and the message (WifiNetwork, HOSTMANAGER.md §5.6). */
public class WifiNetworkTests extends Checks {
    static WifiNetwork net(String n, String p, Security s) { return new WifiNetwork(n, p, s, false); }
    static boolean is(WifiNetwork w, String n, String p, Security s, boolean hidden) {
        return w != null && w.name.equals(n) && w.password.equals(p) && w.security == s && w.hidden == hidden;
    }
    static Element network(String data) throws Exception {
        return (Element) DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))).getElementsByTagName("network").item(0);
    }
    static String data(HostManagerSession hm, WifiNetwork n) throws Exception { return new JSONObject(hm.sendWifi(n).get(0).json).getString("WifiData"); }
    /** Each network's key_sec. */
    static List<String> kinds(String data) throws Exception {
        NodeList l = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))).getElementsByTagName("network");
        List<String> r = new ArrayList<>();
        for (int i = 0; i < l.getLength(); i++) r.add(child((Element) l.item(i), "key_sec"));
        return r;
    }
    static String child(Element e, String tag) { return e.getElementsByTagName(tag).getLength() == 0 ? null : e.getElementsByTagName(tag).item(0).getTextContent(); }

    @Test public void qrCodes() {
        ok("usual code", is(WifiNetwork.fromQr("WIFI:T:WPA;S:Home;P:secret123;;"), "Home", "secret123", Security.WPA, false));
        ok("any order, hidden", is(WifiNetwork.fromQr("WIFI:S:Home;H:true;P:secret123;T:WPA;;"), "Home", "secret123", Security.WPA, true));
        ok("escaped characters", is(WifiNetwork.fromQr("WIFI:T:WPA;S:a\\;b\\:c;P:p\\\\q\\,r\\\"s;;"), "a;b:c", "p\\q,r\"s", Security.WPA, false));
        ok("colon in the password", is(WifiNetwork.fromQr("WIFI:T:WPA;S:Home;P:a:b:c:d:e;;"), "Home", "a:b:c:d:e", Security.WPA, false));
        ok("quoted name", is(WifiNetwork.fromQr("WIFI:T:WPA;S:\"ABCD\";P:secret123;;"), "ABCD", "secret123", Security.WPA, false));
        ok("escaped quotes belong to the name", is(WifiNetwork.fromQr("WIFI:T:WPA;S:\\\"ABCD\\\";P:secret123;;"), "\"ABCD\"", "secret123", Security.WPA, false));
        ok("WPA3", is(WifiNetwork.fromQr("WIFI:T:SAE;S:Home;P:pw;R:1;;"), "Home", "pw", Security.WPA3, false));
        ok("open", is(WifiNetwork.fromQr("WIFI:T:nopass;S:Cafe;;"), "Cafe", "", Security.OPEN, false));
        ok("no type, no password: open", is(WifiNetwork.fromQr("WIFI:S:Cafe;;"), "Cafe", "", Security.OPEN, false));
        ok("not ASCII", is(WifiNetwork.fromQr("WIFI:T:WPA;S:Σπίτι;P:secret123;;"), "Σπίτι", "secret123", Security.WPA, false));
        ok("cut short", is(WifiNetwork.fromQr("WIFI:T:WPA;S:Home;P:secret123"), "Home", "secret123", Security.WPA, false));
        for (String s : new String[]{ null, "", "https://example.org", "WIFI:", "WIFI:;;", "WIFI:T:WPA;P:x;;", "WIFI:T:WEP;S:Old;P:12345;;", "WIFI:T:WPA2-EAP;S:Work;I:me;;", "WIFI:S:a\\" })
            ok("not one the watch can take: " + s, WifiNetwork.fromQr(s) == null || "WIFI:S:a\\".equals(s));
    }

    @Test public void checks() {
        ok("good", net("Home", "secret123", Security.WPA).problem() == null);
        ok("no name", net("", "secret123", Security.WPA).problem() == Problem.NAME_MISSING);
        ok("32 bytes", net("a".repeat(32), "secret123", Security.WPA).problem() == null);
        ok("33 bytes", net("Σ".repeat(16) + "a", "secret123", Security.WPA).problem() == Problem.NAME_TOO_LONG);
        ok("control character", net("a\u0001", "secret123", Security.WPA).problem() == Problem.NAME_INVALID);
        ok("7 characters", net("Home", "1234567", Security.WPA).problem() == Problem.PASSWORD_LENGTH);
        ok("63 characters", net("Home", "x".repeat(63), Security.WPA).problem() == null);
        ok("64 characters", net("Home", "x".repeat(64), Security.WPA).problem() == Problem.PASSWORD_LENGTH);
        ok("64 hexadecimal digits: the key itself", net("Home", "0aF".repeat(21) + "0", Security.WPA).problem() == null);
        ok("not ASCII", net("Home", "κωδικός123", Security.WPA).problem() == Problem.PASSWORD_INVALID);
        ok("WPA3: short is fine, none isn't", net("Home", "pw", Security.WPA3).problem() == null && net("Home", "", Security.WPA3).problem() == Problem.PASSWORD_LENGTH);
        ok("open: no password kept", net("Cafe", "left over", Security.OPEN).problem() == null && net("Cafe", "left over", Security.OPEN).password.isEmpty());
        ok("toString has neither name nor password", !net("Home", "secret123", Security.WPA).toString().matches(".*(Home|secret123).*"));
    }

    @Test public void message() throws Exception {
        HostManagerSession hm = WatchAppsTests.connected(true);
        List<HostManagerSession.Out> out = hm.sendWifi(new WifiNetwork("A&B \"<1>\"", "p<&>\"'123", Security.WPA, true));
        JSONObject o = new JSONObject(out.get(0).json);
        ok("one message, encrypted", out.size() == 1 && out.get(0).secure && "mgr_wifi_networks_info_ind".equals(o.getString("msgId")));
        Element n = network(o.getString("WifiData"));
        ok("name and password survive the XML", "A&B \"<1>\"".equals(n.getAttribute("ssid")) && "p<&>\"'123".equals(child(n, "psk")));
        ok("hidden, WPA, no channel", "true".equals(child(n, "hidden")) && "WPA_PSK".equals(child(n, "key_sec")) && child(n, "channel") == null);
        ok("one entry, of the chosen kind", kinds(o.getString("WifiData")).equals(List.of("WPA_PSK"))
            && kinds(data(hm, net("Home", "secret123", Security.WPA3))).equals(List.of("8")) && kinds(data(hm, net("Cafe", "", Security.OPEN))).equals(List.of("NONE")));
        Element open = network(new JSONObject(hm.sendWifi(net("Cafe", "", Security.OPEN)).get(0).json).getString("WifiData"));
        ok("open: empty password, NONE, not hidden", "".equals(child(open, "psk")) && "NONE".equals(child(open, "key_sec")) && child(open, "hidden") == null);
        ok("WPA3: Android's number", "8".equals(child(network(new JSONObject(hm.sendWifi(net("Home", "pw", Security.WPA3)).get(0).json).getString("WifiData")), "key_sec")));
        ok("a bad one isn't sent", hm.sendWifi(net("Home", "short", Security.WPA)).isEmpty());
        ok("not connected: nothing", new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host()).sendWifi(net("Home", "secret123", Security.WPA)).isEmpty());
    }
}
