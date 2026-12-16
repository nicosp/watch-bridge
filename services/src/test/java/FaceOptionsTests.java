import io.github.nicosp.watchbridge.services.FaceOptions;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchRouter;
import io.github.nicosp.watchbridge.testing.Checks;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Base64;
import java.util.List;

/** Customising a built-in face: its option files (FaceOptions) and the messages (HostManagerSession; WATCHFACES.md). */
public class FaceOptionsTests extends Checks {
    static final String PKG = "com.example.face-one";

    /** A made-up face in the layout of the watch's settings files: a style, a colour, two complication slots, and items that are left alone. */
    static final String SETTINGS = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Application type=\"clock\">\n"
        + "<PackageName>" + PKG + "</PackageName><DisplayName>@WDS_CLOCK_OPT_FACE_ONE_ABB</DisplayName><ClockType>pre-watchface</ClockType>\n"
        + "<Settings>\n"
        + " <Item name=\"hand\" setting_type=\"layer_bigicon\"><Title>@WDS_CLOCK_BODY_HANDS_ABB</Title>\n"
        + "  <Selection id=\"hand_1\" default=\"true\"><DisplayContent type=\"icon_image_preload\">x</DisplayContent></Selection>\n"
        + "  <Selection id=\"hand_2\"><DisplayContent type=\"icon_image_preload\">y</DisplayContent></Selection>\n </Item>\n"
        + " <Item name=\"color\" setting_type=\"layer_coloricon\"><Title>@WDS_CLOCK_MBODY_COLOR</Title>\n"
        + "  <Selection id=\"color_1\"><DisplayContent type=\"icon_color\">#FFFF0000</DisplayContent></Selection>\n"
        + "  <Selection id=\"color_2\" default=\"true\"><DisplayContent type=\"icon_color\">#FF00FF00</DisplayContent></Selection>\n </Item>\n"
        + " <Item name=\"complication-top\" setting_type=\"layer_smallicon_text\"><Title>@WDS_CLOCK_MBODY_COMPLICATION</Title>\n"
        + "  <Selection id=\"none\"><DisplayContent type=\"name\">@WDS_CLOCK_OPT_NONE</DisplayContent></Selection>\n"
        + "  <Selection id=\"comp_steps\" default=\"true\"><DisplayContent type=\"name\">Steps</DisplayContent></Selection>\n"
        + "  <Selection id=\"comp_email\"><DisplayContent type=\"conditional\">emails</DisplayContent></Selection>\n"
        + "  <Selection id=\"comp_dday\"><DisplayContent type=\"editable\">d</DisplayContent></Selection>\n"
        + "  <Selection id=\"weekly\"><SubItem name=\"day\" setting_type=\"layer_horizontal_list\"><Selection id=\"mon\"/></SubItem></Selection>\n </Item>\n"
        + " <Item name=\"complication-bottom\" setting_type=\"layer_smallicon_text\"><Title>@WDS_CLOCK_MBODY_COMPLICATION</Title>\n"
        + "  <Selection id=\"none\"/><Selection id=\"comp_battery\" default=\"true\"/>\n </Item>\n"
        + " <Item name=\"bg\" setting_type=\"layer_background\"><Selection id=\"a\"/><Selection id=\"b\"/></Item>\n"
        + " <Item name=\"bad/../name\" setting_type=\"layer_bigicon\"><Selection id=\"a\"/><Selection id=\"b\"/></Item>\n"
        + "</Settings>\n</Application>\n";
    static final String RESULT = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Application type=\"clock\">\n<PackageName>" + PKG + "</PackageName>\n"
        + "<DisplayName>Face One</DisplayName>\n<Preview/>\n<Result version=\"2.0\">\n"
        + "    <Item name=\"hand\">\n        <Selection id=\"hand_2\"/>\n    </Item>\n"
        + "    <Item name=\"complication-top\">\n        <Selection id=\"weekly\">\n            <SubItem name=\"day\">mon</SubItem>\n        </Selection>\n    </Item>\n"
        + "    <Item name=\"bg\">\n        <Selection id=\"b\"/>\n    </Item>\n"
        + "</Result>\n</Application>\n";

    @Test public void options() {
        FaceOptions f = FaceOptions.parse(PKG, SETTINGS, RESULT);
        ok("parsed", f != null);
        List<FaceOptions.Option> o = f.options();
        ok("offered: style, colour, two complications; background and an unsafe name left out", o.size() == 4
            && o.get(0).name.equals("hand") && o.get(1).name.equals("color") && o.get(2).name.equals("complication-top") && o.get(3).name.equals("complication-bottom"));
        ok("titles from the watch's string ids; equal titles numbered", o.get(0).title.equals("Hands") && o.get(1).title.equals("Color")
            && o.get(2).title.equals("Complication 1") && o.get(3).title.equals("Complication 2"));
        ok("choices with sub-options, text to enter or a condition left out", o.get(2).choices.size() == 2
            && o.get(2).choice("none") != null && o.get(2).choice("comp_steps") != null && o.get(2).choice("weekly") == null);
        ok("labels: name, translated id, or the id", "Steps".equals(o.get(2).choice("comp_steps").label) && "None".equals(o.get(2).choice("none").label)
            && "Hand 2".equals(o.get(0).choice("hand_2").label));
        ok("colours as ARGB", o.get(1).choice("color_1").color == 0xFFFF0000 && o.get(0).choice("hand_1").color == null);
        ok("current: the result's, else the default", "hand_2".equals(f.current("hand")) && "color_2".equals(f.current("color")) && "weekly".equals(f.current("complication-top")));
        ok("the face's name from the result file", "Face One".equals(f.displayName));

        String c = f.changed("hand", "hand_1");
        ok("change: only that Selection replaced, the rest kept", c != null && c.contains("<Item name=\"hand\">\n        <Selection id=\"hand_1\"/>\n    </Item>")
            && c.contains("<Item name=\"bg\">\n        <Selection id=\"b\"/>") && c.startsWith("<?xml") && !c.contains("hand_2"));
        String c2 = f.changed("complication-top", "none");
        ok("the old choice's sub-options go with it", c2 != null && c2.contains("<Item name=\"complication-top\">\n        <Selection id=\"none\"/>\n    </Item>") && !c2.contains("SubItem"));
        String c3 = f.changed("color", "color_1");
        ok("an option the result doesn't list is added to Result", c3 != null && c3.contains("<Item name=\"color\">\n        <Selection id=\"color_1\"/>\n    </Item>\n</Result>"));
        ok("the change parses again with the new choice", "color_1".equals(FaceOptions.parse(PKG, SETTINGS, c3).current("color")));
        ok("a choice or option not offered is refused", f.changed("hand", "hand_9") == null && f.changed("bg", "a") == null
            && f.changed("complication-top", "weekly") == null && f.changed("x", "a") == null);
        ok("with(): the new choice kept", "hand_1".equals(f.with("hand", "hand_1").current("hand")));

        ok("refused: another package's files, an unsafe package, broken XML", FaceOptions.parse("com.other", SETTINGS, RESULT) == null
            && FaceOptions.parse("../x", SETTINGS, RESULT) == null && FaceOptions.parse(PKG, "<Application", RESULT) == null
            && FaceOptions.parse(PKG, SETTINGS, null) == null);
        ok("a doctype is refused", FaceOptions.parse(PKG, "<!DOCTYPE a [<!ENTITY e \"x\">]>" + SETTINGS.substring(SETTINGS.indexOf("<Application")), RESULT) == null);
    }

    @Test public void messages() throws Exception {
        HostManagerTests.Rec r = new HostManagerTests.Rec(); WatchRouter w = new WatchRouter(r, r); w.onServiceConnected(WatchRouter.P_HOSTMANAGER);
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm("{\"msgId\":\"mgr_watch_info_res\",\"sync_required\":0,\"watchface\":\"" + PKG + "\"}"));
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm("{\"msgId\":\"mgr_status_exchange_done\",\"result\":\"connect\"}"));
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm("{\"msgId\":\"mgr_wearable_ready_for_restore_res\"}"));
        ok("no options before the watch sends its files", r.hm.faceOptions(PKG) == null && !r.hm.faceFilesKnown());
        String list = "<ClockList><item><AppName>Face One</AppName><PackageName>" + PKG + "</PackageName><ImageFileName>one.png</ImageFileName>"
            + "<PreLoad>true</PreLoad><ClockType>pre-watchface</ClockType></item>"
            + "<item><AppName>Other</AppName><PackageName>org.example.third</PackageName><ImageFileName>t.png</ImageFileName><PreLoad>false</PreLoad><ClockType>3rd</ClockType></item></ClockList>";
        JSONObject info = new JSONObject().put("msgId", "mgr_apps_info_res").put("clocklist", list)
            .put("settingnamearray", new JSONArray().put(PKG + "_settings.xml").put("org.example.third_settings.xml"))
            .put("settingdataarray", new JSONArray().put(SETTINGS).put(SETTINGS))
            .put("resultnamearray", new JSONArray().put(PKG + "_result.xml")).put("resultdataarray", new JSONArray().put(RESULT));
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm(info.toString()));
        FaceOptions f = r.hm.faceOptions(PKG);
        ok("mgr_apps_info_res: the built-in face's options", f != null && r.hm.faceFilesKnown() && "hand_2".equals(f.current("hand")));
        ok("a third-party face (ClockType 3rd) offers none", r.hm.faceOptions("org.example.third") == null);

        String changed = f.changed("hand", "hand_1");
        List<HostManagerSession.Out> pv = r.hm.facePreview(PKG, changed);
        JSONObject outer = new JSONObject(pv.get(0).json), inner = new JSONObject(outer.getString("data"));
        ok("preview: mgr_watchface_screenshot_req tunnelled with the package, the changed file and the name", pv.size() == 1 && !pv.get(0).secure
            && outer.getString("msgId").equals("mgr_host_message_delivery_req") && !outer.has("to")
            && inner.getString("msgId").equals("mgr_watchface_screenshot_req") && inner.getString("PackageName").equals(PKG)
            && inner.getString("data").equals(changed) && inner.getString("label").equals("Face One"));
        ok("preview refuses a file that isn't this face's", r.hm.facePreview(PKG, RESULT.replace(PKG, "com.other")).isEmpty() && r.hm.facePreview("org.example.third", changed).isEmpty());

        final String[] got = { null }; final byte[][] img = { null };
        r.hm.facePreviewed = (p, b) -> { got[0] = p; img[0] = b; };
        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, 1, 2 };
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm(new JSONObject().put("msgId", "mgr_app_message_delivery_req").put("from", "com.samsung.watchface-service")
            .put("data", new JSONObject().put("msgId", "mgr_watchface_screenshot_res").put("PackageName", PKG).put("imagedata", Base64.getEncoder().encodeToString(jpeg)).toString()).toString()));
        ok("the watch's picture reaches facePreviewed", PKG.equals(got[0]) && java.util.Arrays.equals(jpeg, img[0]));

        byte[] png = { (byte) 0x89, 'P', 'N', 'G' };
        ok("modify refuses a missing picture or a file that isn't this face's", r.hm.modifyFace(PKG, changed, null).isEmpty()
            && r.hm.modifyFace(PKG, "<Application/>", png).isEmpty() && r.hm.modifyFace("org.example.third", changed, png).isEmpty());
        List<HostManagerSession.Out> md = r.hm.modifyFace(PKG, changed, png);
        JSONObject m = new JSONObject(md.get(0).json);
        ok("modify: plain mgr_watchface_modify_req with package, file, name and the PNG", !md.get(0).secure && m.getString("msgId").equals("mgr_watchface_modify_req")
            && m.getString("PackageName").equals(PKG) && m.getString("data").equals(changed) && m.getString("label").equals("Face One")
            && java.util.Arrays.equals(Base64.getDecoder().decode(m.getString("imagedata")), png) && m.has("deviceid"));
        ok("then the app list again (its result files show what the watch kept)", md.stream().anyMatch(x -> x.json.contains("\"msgId\":\"mgr_apps_info_req\"")));
        ok("the phone's copy has the new choice", "hand_1".equals(r.hm.faceOptions(PKG).current("hand")));

        final String[] mod = { null }; r.hm.faceModified = p -> mod[0] = p;
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm("{\"msgId\":\"mgr_watchface_modify_res\",\"result\":\"" + PKG + "\",\"reason\":0}"));
        ok("mgr_watchface_modify_res -> faceModified", PKG.equals(mod[0]));

        int n0 = r.sent.size();
        String onWatch = f.changed("color", "color_1");
        w.route(WatchRouter.P_HOSTMANAGER, HostManagerTests.hm(new JSONObject().put("msgId", "mgr_watchface_modify_req").put("PackageName", PKG)
            .put("label", "Face One").put("data", onWatch).put("imagedata", Base64.getEncoder().encodeToString(png)).toString()));
        ok("changed on the watch: kept, the new icon taken, answered as Samsung (secure, reason 1)", "color_1".equals(r.hm.faceOptions(PKG).current("color"))
            && java.util.Arrays.equals(png, r.hm.faces.icon(r.hm.faces.list().get(0)))
            && r.sent.size() == n0 + 1 && r.last().contains("\"msgId\":\"mgr_watchface_modify_res\"") && r.last().contains("\"result\":\"" + PKG + "\"")
            && r.last().contains("\"reason\":\"1\"") && r.secure.get(r.secure.size() - 1));
    }
}
