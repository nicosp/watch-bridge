import io.github.nicosp.watchbridge.services.NotificationCodec;
import io.github.nicosp.watchbridge.services.NotificationCodec.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Notification wire format (NOTIFICATION-WIRE.md): Samsung's v2 TLV, INIT, watch requests. */
public class NotiCodecTests {
    static int pass, fail;
    static void ok(String n, boolean c) { if (c) pass++; else { fail++; System.out.println("  FAIL " + n); } }
    static String hex(byte[] b, int off, int len) { StringBuilder s = new StringBuilder(); for (int i = off; i < off + len && i < b.length; i++) s.append(String.format("%02x", b[i] & 0xFF)); return s.toString(); }
    static byte[] h(String s) { s = s.replace(" ", ""); byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }
    /** Walk the TLVs after the 8-byte header. */
    static List<int[]> attrs(byte[] p) { List<int[]> l = new ArrayList<>(); int o = 8; while (o + 4 <= p.length) { int id = p[o] & 0xFF, n = ((p[o + 1] & 0xFF) << 16) | ((p[o + 2] & 0xFF) << 8) | (p[o + 3] & 0xFF); l.add(new int[]{ id, o + 4, n }); o += 4 + n; } return l; }
    static String s(byte[] p, int[] a) { return new String(p, a[1], a[2], StandardCharsets.UTF_8); }

    public static void main(String[] x) {
        // ---- §2.3 example
        ok("appId formula (Java signed %): org.example.chat = 11930", NotificationCodec.appId("org.example.chat") == 11930);
        ok("predefined appId: WhatsApp 223, Gmail 202", NotificationCodec.appId("com.whatsapp") == 223 && NotificationCodec.appId("com.google.android.gm") == 202);
        Noti n = new Noti(); n.seq = 229378; n.appId = 11930; n.popup = true; n.when = 1700000000000L; n.id = 42;
        n.key = "0|org.example.chat|42|null|10123"; n.pkg = "org.example.chat"; n.appName = "Example Chat"; n.includeAppData = true;
        n.contentTitle = "Alice"; n.contentText = "Hi there"; n.alertType = 3; n.flags = 16;
        byte[] p = NotificationCodec.newNotification(n);
        ok("header 20 03 80 02 2e 9a 00 + count", hex(p, 0, 7).equals("200380022e9a00") && (p[7] & 0xFF) == 14);
        List<int[]> a = attrs(p);
        int[] order = { 3, 6, 7, 0, 2, 5, 11, 32, 26, 27, 31, 41, 36, 38 };
        boolean same = a.size() == order.length; for (int i = 0; same && i < order.length; i++) same = a.get(i)[0] == order[i];
        ok("attribute order = Samsung's (TIME, THUMB, NAME, PKG, TITLE, BODY, ID, WINDOW, CTITLE, CTEXT, ALERT, WEAR, FLAGS, EXTRA)", same);
        ok("TIME 8-byte BE", hex(p, 8, 12).equals("030000080000018bcfe56800"));
        ok("THUMBNAIL empty, APP_NAME, PACKAGE", hex(p, 20, 4).equals("06000000") && s(p, a.get(2)).equals("Example Chat") && s(p, a.get(3)).equals("org.example.chat"));
        ok("TITLE/BODY empty (len 0)", a.get(4)[2] == 0 && a.get(5)[2] == 0);
        ok("ID int 42", hex(p, a.get(6)[1] - 4, 8).equals("0b0000040000002a"));
        ok("WINDOW_ID = sbn key", s(p, a.get(7)).equals("0|org.example.chat|42|null|10123"));
        ok("CONTENT_TITLE/TEXT", s(p, a.get(8)).equals("Alice") && s(p, a.get(9)).equals("Hi there"));
        ok("ALERT_TYPE 3, ALL_FLAG 16", hex(p, a.get(10)[1] - 4, 8).equals("1f00000400000003") && hex(p, a.get(12)[1] - 4, 8).equals("2400000400000010"));
        ok("WEAR_EXTENDER / EXTRA_EXTENDER json", s(p, a.get(11)).equals("{\"hint_hide_icon\":false}") && s(p, a.get(13)).equals("{\"priority\":0,\"visibility\":0,\"version\":1}"));

        n.popup = false; n.hasContentIntent = false; n.includeAppData = false; n.seq = 0x3FFFF;
        p = NotificationCodec.newNotification(n);
        ok("silent = 0x25; no contentIntent = source 1; seq high bits", (p[0] & 0xFF) == 0x25 && (p[1] & 0xFF) == 0x0B && (p[2] & 0xFF) == 0xFF && (p[3] & 0xFF) == 0xFF);
        ok("no app data -> no THUMBNAIL/APP_NAME", attrs(p).stream().noneMatch(t -> t[0] == 6 || t[0] == 7));
        ok("seq wraps before 0x40000", NotificationCodec.nextSeq(0x3FFFF) == 229378 && NotificationCodec.nextSeq(229378) == 229379 && NotificationCodec.nextSeq(0) == 229378);

        // ---- optional attrs, icons, actions, messaging style
        Noti m = new Noti(); m.seq = 229400; m.appId = 223; m.pkg = "com.whatsapp"; m.key = "k"; m.when = 1;
        m.contentTitle = "Bob"; m.contentText = "x"; m.subText = "sub"; m.bigText = "big"; m.category = "msg"; m.color = 0xFF00AA00; m.groupKey = "g";
        m.smallIcon = new Image("content://notification/7", new byte[]{ 1, 2, 3 }); m.largeIcon = new Image("content://notification/8", null);
        Action r = new Action("Reply"); r.remoteKey = "key_text_reply"; r.remoteLabel = "Reply"; r.choices.add("OK"); r.choices.add("Later"); m.actions.add(r); m.actions.add(new Action("Mark as read"));
        m.messagingStyle = NotificationCodec.messagingStyleJson("Me", null, Arrays.asList(new Object[]{ "Bob", 5L, "Hi \"you\"" }, new Object[]{ null, 6L, "mine" }));
        m.style = "MessagingStyle";
        p = NotificationCodec.newNotification(m);
        Map<Integer, int[]> byId = new LinkedHashMap<>(); for (int[] t : attrs(p)) byId.put(t[0], t);
        ok("small icon image pack: 00 len uri 12 len4 png", hex(p, byId.get(18)[1], byId.get(18)[2]).equals("0018" + hex("content://notification/7".getBytes(), 0, 24) + "12" + "00000003" + "010203"));
        ok("large icon by URI only (cached on watch): len 0", hex(p, byId.get(19)[1] + 2 + 24, 5).equals("1300000000"));
        ok("ACTIONS json", s(p, byId.get(16)).equals("{\"action_count\":2,\"action_item1\":{\"TITLE\":\"Reply\",\"ID\":0,\"ICON_URI\":\"\",\"remote_inputs\":[{\"label\":\"Reply\",\"key\":\"key_text_reply\",\"allow_free_input\":1,\"choices\":[\"OK\",\"Later\"]}]},\"action_item2\":{\"TITLE\":\"Mark as read\",\"ID\":1,\"ICON_URI\":\"\"}}"));
        ok("MESSAGING_STYLE json, own message = {}", s(p, byId.get(44)).equals("{\"user_display_name\":\"Me\",\"messages\":[{\"mSender\":\"Bob\",\"mTimestamp\":5,\"mText\":\"Hi \\\"you\\\"\"},{}]}"));
        ok("EXTRA_EXTENDER carries style", s(p, byId.get(38)).equals("{\"priority\":0,\"visibility\":0,\"style\":\"MessagingStyle\",\"version\":1}"));
        ok("COLOR, CATEGORY, GROUP_KEY, SUB_TEXT, BIG_TEXT present", byId.containsKey(43) && s(p, byId.get(45)).equals("msg") && s(p, byId.get(33)).equals("g") && s(p, byId.get(30)).equals("sub") && s(p, byId.get(22)).equals("big"));
        List<Integer> ids = new ArrayList<>(byId.keySet());
        ok("flag attrs in Samsung enum order", ids.indexOf(18) < ids.indexOf(19) && ids.indexOf(19) < ids.indexOf(22) && ids.indexOf(22) < ids.indexOf(30)
            && ids.indexOf(30) < ids.indexOf(31) && ids.indexOf(31) < ids.indexOf(16) && ids.indexOf(16) < ids.indexOf(41) && ids.indexOf(41) < ids.indexOf(33)
            && ids.indexOf(33) < ids.indexOf(36) && ids.indexOf(36) < ids.indexOf(38) && ids.indexOf(38) < ids.indexOf(43) && ids.indexOf(43) < ids.indexOf(44) && ids.indexOf(44) < ids.indexOf(45));
        ok("attr count byte = attrs emitted", (p[7] & 0x3F) == byId.size());
        m.bigPicture = new byte[]{ 9 }; p = NotificationCodec.newNotification(m);
        ok("MESSAGING_STYLE skipped when a BIG_PICTURE exists; picture raw", attrs(p).stream().noneMatch(t -> t[0] == 44) && attrs(p).stream().anyMatch(t -> t[0] == 23 && t[2] == 1));

        // ---- text limits
        StringBuilder big = new StringBuilder(); for (int i = 0; i < 3000; i++) big.append('a');
        ok("text cap 2048 = 2047 + ...", NotificationCodec.cap(big.toString()).length() == 2050 && NotificationCodec.cap(big.toString()).endsWith("a..."));
        Noti t = new Noti(); t.seq = 229378; t.pkg = "p"; t.key = "k"; t.title = big.substring(0, 300); t.body = "é" + big.substring(0, 400);
        p = NotificationCodec.newNotification(t); int[] ti = attrs(p).get(2), bo = attrs(p).get(3);
        ok("TITLE+BODY share the 500-byte budget", ti[0] == 2 && bo[0] == 5 && ti[2] + bo[2] <= 500 && ti[2] == 300);
        t.body = "€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€€";   // 3-byte chars
        p = NotificationCodec.newNotification(t); bo = attrs(p).get(3);
        ok("truncated at a UTF-8 character boundary", bo[2] % 3 == 0 && new String(p, bo[1], bo[2], StandardCharsets.UTF_8).chars().allMatch(c -> c == '€'));

        // ---- other phone -> watch packets
        ok("READ (phone dismissed) = 22 F8|seq + len4 + key", hex(NotificationCodec.read(229378, "ab"), 0, 10).equals("22fb8002000000026162"));
        ok("READ without key (forced sync) = 8-byte header", hex(NotificationCodec.read(229378, null), 0, 8).equals("22fb800200000000"));
        ok("ACTION_ACK = 2D seq 0000 00 01 + ACK(35) int id", hex(NotificationCodec.actionAck(229378, 1, true), 0, 16).equals("2dfb8002000000012300000400000001"));
        ok("NACK uses attr 37", (NotificationCodec.actionAck(229378, 1, false)[8] & 0xFF) == 37);
        ok("MESSAGE after INIT", hex(NotificationCodec.messageAfterInit(), 0, 12).equals("2cf80000000000010000" + "0000"));
        ok("Gear S MESSAGE after INIT carries the 8-byte create time", hex(NotificationCodec.messageAfterInit(0x0102030405060708L), 0, 20).equals("2cf80000000000010000" + "0008" + "0102030405060708"));
        ok("Gear S models", NotificationCodec.isGearSModel("SM-R720") && NotificationCodec.isGearSModel("SM-R770") && NotificationCodec.isGearSModel("sm-r600")
            && !NotificationCodec.isGearSModel("SM-R840") && !NotificationCodec.isGearSModel("SM-R800") && !NotificationCodec.isGearSModel("SM-R500") && !NotificationCodec.isGearSModel(null));
        ok("v4 JSON control = 0x40 + json", hex(NotificationCodec.jsonControl("{}"), 0, 3).equals("407b7d"));

        // ---- watch -> phone
        ByteArrayOutputStream ib = new ByteArrayOutputStream();
        ib.write(0xF6); ib.writeBytes(h("038010"));                               // features 6, last seq 0x38010
        ib.writeBytes(h("00000002 038005 038006"));                               // 2 unread
        ib.writeBytes(h("00000002"));                                             // 2 clear types
        ib.write(2); ib.writeBytes(h("00000001 00000003")); ib.writeBytes("a.b".getBytes());
        ib.write(3); ib.writeBytes(h("00000001 00038007"));
        ib.writeBytes(h("0010"));                                                 // quick panel seq
        ib.writeBytes(h("00000001 00df"));                                        // blocked appId 223
        In in = NotificationCodec.parse(ib.toByteArray());
        Init ini = in.init;
        ok("INIT parsed: features, last seq, unread, cleared pkg + seq, blocked", in.version == 15 && ini != null && ini.features == 6 && ini.lastSeq == 0x38010
            && ini.unread.equals(Arrays.asList(0x38005, 0x38006)) && ini.clearedPackages.equals(Collections.singletonList("a.b"))
            && ini.clearedSeqs.equals(Collections.singletonList(0x38007)) && ini.lastQuickPanelSeq == 0x10 + 229376 && ini.blockedAppIds.equals(Collections.singletonList(223)));
        in = NotificationCodec.parse(h("21 038002"));
        ok("watch REMOVED: seq only", in.version == 2 && in.type == 1 && in.seq == 229378);
        in = NotificationCodec.parse(h("22 038003"));
        ok("watch READ", in.type == 2 && in.seq == 229379);
        in = NotificationCodec.parse(h("23 038004"));
        ok("ADDITIONAL_INFO", in.type == 3 && in.seq == 229380);
        byte[] js = "{\"action_id\":0,\"results\":[{\"key\":\"key_text_reply\",\"value\":\"On my way\"}]}".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream ar = new ByteArrayOutputStream(); ar.writeBytes(h("2a 038002 00df 00 01 11")); ar.write(0); ar.write(0); ar.write(js.length); ar.writeBytes(js);
        in = NotificationCodec.parse(ar.toByteArray());
        String aj = in.attrString(17);
        ok("ACTION_REQUEST: seq, appId, attr 17 json", in.type == 10 && in.seq == 229378 && in.appId == 223 && aj != null
            && NotificationCodec.actionId(aj) == 0 && "On my way".equals(NotificationCodec.actionResults(aj).get("key_text_reply")));
        in = NotificationCodec.parse(h("29 038002 0000 00 00"));
        ok("CLEAR_ALL with header", in.type == 9 && in.appId == 0);
        in = NotificationCodec.parse(h("2e 038002 00df 00 00"));
        ok("BLOCK_APP appId", in.type == 14 && in.appId == 223);
        in = NotificationCodec.parse("@{\"msgId\":\"mgr_notification_gear_app_block_req\",\"package_name\":\"x\"}".getBytes(StandardCharsets.UTF_8));
        ok("v4 JSON control parsed", in.version == 4 && in.json.contains("gear_app_block_req"));
        in = NotificationCodec.parse("{\"msgId\":\"m\"}".getBytes(StandardCharsets.UTF_8));
        ok("headerless msgId JSON tolerated", in.version == 4 && in.json.startsWith("{"));
        in = NotificationCodec.parse(h("2a 038002 00df 00 01 11 0000ff 01"));
        ok("truncated attribute reported, no crash", in.error != null);

        // ---- review regressions
        ok("null text in actions/messaging never throws", NotificationCodec.messagingStyleJson(null, null, Collections.<Object[]>singletonList(new Object[]{ "Bob", 1L, null })).contains("\"mText\":\"\""));
        Action na = new Action(null); na.remoteKey = "k"; na.choices.add(null); Noti nn = new Noti(); nn.pkg = "p"; nn.key = "k"; nn.actions.add(na);
        boolean built; try { NotificationCodec.newNotification(nn); built = true; } catch (Exception e) { built = false; }
        ok("notification with null action title/choice still builds", built);
        In shortInit = NotificationCodec.parse(h("f0 038010 00000005 038005"));
        ok("truncated INIT still recognised (partial)", shortInit.version == 15 && shortInit.init != null && shortInit.init.partial && shortInit.init.unread.contains(0x38005));
        System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
