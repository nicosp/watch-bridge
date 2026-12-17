package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Notification service (/system/NotificationService, ch 104) as Samsung's plugin actually sends it
 * (spec: docs/services/notification/NOTIFICATION-WIRE.md). New notifications are binary TLV with version
 * nibble 2 ("B3"); version 4 JSON is only for msgId control messages; the watch opens with an INIT
 * (version 15). Plain send(), one SAP message per packet. Big-endian throughout.
 *
 * Packet: [ver<<4|type][src<<3|seq>>16][seq>>8][seq][appId:2][category][attrCount] + attrs
 * Attr:   [id:1][len:3][data]
 */
public final class NotificationCodec {
    // version nibbles
    public static final int V_B3 = 2, V_ADDITIONAL = 3, V_JSON = 4, V_INIT = 15;
    // NotificationType
    public static final int T_NEW_POPUP = 0, T_REMOVED = 1, T_READ = 2, T_ADDITIONAL_INFO = 3, T_SHOW_ON_DEVICE = 4,
        T_NEW_NO_POPUP = 5, T_APP_DATA = 6, T_LAUNCH_APP = 7, T_READ_ALL = 8, T_CLEAR_ALL = 9, T_ACTION_REQUEST = 10,
        T_MESSAGE = 12, T_ACTION_ACK = 13, T_BLOCK_APP = 14, T_SYNC_REQ = 15;
    // attribute ids (Constants.Attribute)
    public static final int A_PACKAGE = 0, A_TITLE = 2, A_TIME = 3, A_BODY = 5, A_THUMBNAIL = 6, A_APP_NAME = 7,
        A_LAUNCH_APP = 10, A_ID = 11, A_ACTIONS = 16, A_ACTION_REQUEST = 17, A_SMALL_ICON = 18, A_LARGE_ICON = 19,
        A_SUMMARY = 21, A_BIG_TEXT = 22, A_BIG_PICTURE = 23, A_BIG_TITLE = 24, A_ADD_LINE = 25, A_CONTENT_TITLE = 26,
        A_CONTENT_TEXT = 27, A_BIG_LARGE_ICON = 28, A_INFO_TEXT = 29, A_SUB_TEXT = 30, A_ALERT_TYPE = 31, A_WINDOW_ID = 32,
        A_GROUP_KEY = 33, A_ACK = 35, A_ALL_FLAG = 36, A_NACK = 37, A_EXTRA_EXTENDER = 38, A_IMAGE_LIST = 40,
        A_WEAR_EXTENDER = 41, A_WEAR_ACTION_REQUEST = 42, A_COLOR = 43, A_MESSAGING_STYLE = 44, A_CATEGORY = 45;
    /** DBMemory: seq numbers 229378..262145; we wrap before 0x40000 (the watch decodes only 2 high bits). */
    public static final int SEQ_FIRST = 229378, SEQ_LAST = 0x3FFFF;
    public static final int ALERT_VIBRATE = 1, ALERT_SOUND = 2, ALERT_MUTED = 4;
    public static final int TEXT_CAP = 2048, TITLE_BODY_BUDGET = 500;
    public static final String URI_PREFIX = "content://notification/";
    private NotificationCodec() {}

    public static int nextSeq(int seq) { return seq < SEQ_FIRST || seq >= SEQ_LAST ? SEQ_FIRST : seq + 1; }

    // ------------------------------------------------------------------ appId (NotificationAppListUtil)
    /** NSConstants.PREDEFINED_APP_ID_MAP entries for real packages (names stored there as SHA-256). */
    static final Map<String, Integer> PREDEFINED = new HashMap<>();
    static {
        String[][] t = { {"com.google.android.gm", "202"}, {"com.facebook.katana", "203"}, {"com.twitter.android", "204"},
            {"com.google.android.apps.plus", "205"}, {"com.google.android.talk", "206"}, {"com.google.android.googlequicksearchbox", "207"},
            {"com.android.vending", "210"}, {"com.tencent.mm", "217"}, {"com.kakao.talk", "218"}, {"jp.naver.line.android", "219"},
            {"com.tencent.mobileqq", "220"}, {"com.whatsapp", "223"}, {"com.nhn.android.band", "224"}, {"com.facebook.orca", "225"},
            {"org.telegram.messenger", "226"}, {"com.instagram.android", "227"}, {"com.viber.voip", "228"}, {"com.snapchat.android", "229"} };
        for (String[] e : t) PREDEFINED.put(e[0], Integer.parseInt(e[1]));
    }
    /** (pkg.hashCode() % 32517) + 32767 + 250 (Java signed %), or the predefined id. Collisions: caller bumps by 1. */
    public static int appId(String pkg) {
        Integer p = PREDEFINED.get(pkg);
        return p != null ? p : (pkg.hashCode() % 32517) + 32767 + 250;
    }

    // ------------------------------------------------------------------ phone -> watch
    /** One action button (max 3, ids 0..2). */
    public static final class Action {
        public String title, remoteKey, remoteLabel; public boolean allowFreeInput = true; public final List<String> choices = new ArrayList<>();
        public Action(String title) { this.title = title; }
    }
    /** Everything the plugin's NotiConstructor puts in a NEW packet (null/empty = attribute omitted where Samsung omits it). */
    public static final class Noti {
        public int seq, appId; public boolean popup, hasContentIntent = true;
        public long when; public int id; public String key, pkg, appName;
        public byte[] thumbnail;                 // 144x144 PNG; sent with appName when includeAppData
        public boolean includeAppData;
        public String title = "", body = "";     // TITLE/BODY ("line1/line2": RemoteViews; usually tickerText/empty today)
        public String contentTitle, contentText, addLine, summary, bigText, bigTitle, infoText, subText, groupKey, category, messagingStyle;
        public Image smallIcon, largeIcon, bigLargeIcon; public byte[] bigPicture;
        public int alertType; public int flags; public Integer color;
        public final List<Action> actions = new ArrayList<>();
        public boolean hintHideIcon; public int priority, visibility; public String style;   // EXTRA_EXTENDER
    }
    /** Image pack: the URI is the watch's cache key; bytes only the first time (else "*_ONLY_URI"). */
    public static final class Image { public String uri; public byte[] png; public Image(String uri, byte[] png) { this.uri = uri; this.png = png; } }

    public static byte[] newNotification(Noti n) {
        List<byte[]> a = new ArrayList<>();
        a.add(attr(A_TIME, longBytes(n.when)));
        if (n.includeAppData) { a.add(attr(A_THUMBNAIL, n.thumbnail)); a.add(attr(A_APP_NAME, utf8(n.appName))); }
        a.add(attr(A_PACKAGE, utf8(n.pkg)));
        byte[][] tb = budget(cap(n.title), cap(n.body), TITLE_BODY_BUDGET);
        a.add(attr(A_TITLE, tb[0])); a.add(attr(A_BODY, tb[1]));
        a.add(attr(A_ID, intBytes(n.id)));
        a.add(attr(A_WINDOW_ID, utf8(n.key)));
        opt(a, A_CONTENT_TITLE, n.contentTitle); opt(a, A_CONTENT_TEXT, n.contentText);
        if (n.smallIcon != null) a.add(attr(A_SMALL_ICON, imagePack(n.smallIcon, A_SMALL_ICON)));
        if (n.largeIcon != null) a.add(attr(A_LARGE_ICON, imagePack(n.largeIcon, A_LARGE_ICON)));
        if (n.bigPicture != null) a.add(attr(A_BIG_PICTURE, n.bigPicture));
        if (n.addLine != null && !n.addLine.isEmpty() && !n.addLine.equals(n.contentText)) a.add(attr(A_ADD_LINE, utf8(capTo(n.addLine, 2047))));
        opt(a, A_SUMMARY, n.summary); opt(a, A_BIG_TEXT, n.bigText); opt(a, A_BIG_TITLE, n.bigTitle);
        if (n.bigLargeIcon != null) a.add(attr(A_BIG_LARGE_ICON, imagePack(n.bigLargeIcon, A_BIG_LARGE_ICON)));
        opt(a, A_INFO_TEXT, n.infoText); opt(a, A_SUB_TEXT, n.subText);
        a.add(attr(A_ALERT_TYPE, intBytes(n.alertType)));
        if (!n.actions.isEmpty()) a.add(attr(A_ACTIONS, utf8(actionsJson(n.actions))));
        a.add(attr(A_WEAR_EXTENDER, utf8("{\"hint_hide_icon\":" + n.hintHideIcon + "}")));
        opt(a, A_GROUP_KEY, n.groupKey);
        a.add(attr(A_ALL_FLAG, intBytes(n.flags)));
        a.add(attr(A_EXTRA_EXTENDER, utf8("{\"priority\":" + n.priority + ",\"visibility\":" + n.visibility
            + (n.style != null ? ",\"style\":" + q(n.style) : "") + ",\"version\":1}")));
        if (n.color != null && n.color != 0) a.add(attr(A_COLOR, intBytes(n.color)));
        if (n.messagingStyle != null && n.bigPicture == null) a.add(attr(A_MESSAGING_STYLE, utf8(n.messagingStyle)));
        if (n.category != null) a.add(attr(A_CATEGORY, utf8(n.category)));
        return packet(n.popup ? T_NEW_POPUP : T_NEW_NO_POPUP, n.hasContentIntent ? 0 : 1, n.seq, n.appId, a);
    }

    /** Phone dismissed: type READ (not REMOVED) with the sbn key; key null = forced sync for an unknown seq. */
    public static byte[] read(int seq, String key) {
        byte[] k = utf8(key);
        if (k == null) return new byte[]{ (byte) 0x22, (byte) (0xF8 | (seq >> 16)), (byte) (seq >> 8), (byte) seq, 0, 0, 0, 0 };
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x22); seqBytes(b, -1, seq); b.write(intBytes(k.length), 0, 4); b.write(k, 0, k.length);
        return b.toByteArray();
    }
    /** ACTION_ACK (or NACK) for the watch's ACTION_REQUEST. */
    public static byte[] actionAck(int seq, int actionId, boolean ok) {
        List<byte[]> a = new ArrayList<>(); a.add(attr(ok ? A_ACK : A_NACK, intBytes(actionId)));
        return packet(T_ACTION_ACK, -1, seq, 0, a);
    }
    /** BLOCK_APP reply (ACK with int 0). INFERRED layout: same header as ACTION_ACK, with the appId. */
    public static byte[] blockAck(int seq, int appId) {
        List<byte[]> a = new ArrayList<>(); a.add(attr(A_ACK, intBytes(0)));
        return packet(T_BLOCK_APP, -1, seq, appId, a);
    }
    /** MESSAGE (type 12) answered to INIT; Samsung's create-time attribute is lost to an id clash (attr 0 empty). */
    public static byte[] messageAfterInit() { return new byte[]{ 0x2C, (byte) 0xF8, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0 }; }
    /** The Gear S plugin's form: attribute 0 carries the 8-byte big-endian time its notification state was
     *  created, sent once after that state is created and never again (PacketParser / NotiConstructor). */
    public static byte[] messageAfterInit(long createdMs) {
        byte[] b = new byte[20];
        System.arraycopy(new byte[]{ 0x2C, (byte) 0xF8, 0, 0, 0, 0, 0, 1, 0, 0, 0, 8 }, 0, b, 0, 12);
        for (int i = 0; i < 8; i++) b[12 + i] = (byte) (createdMs >>> (56 - 8 * i));
        return b;
    }
    /** Gear S2 (SM-R72x/R73x), Gear S3 (SM-R76x/R77x) and Gear Sport (SM-R600): Samsung's Gear S plugin. */
    public static boolean isGearSModel(String model) {
        if (model == null) return false;
        String m = model.trim().toUpperCase(Locale.ROOT);
        return m.startsWith("SM-R72") || m.startsWith("SM-R73") || m.startsWith("SM-R76") || m.startsWith("SM-R77") || m.startsWith("SM-R600");
    }
    /** v4 JSON control message: 0x40 + {"msgId":...}. */
    public static byte[] jsonControl(String json) {
        byte[] j = json.getBytes(StandardCharsets.UTF_8), b = new byte[j.length + 1];
        b[0] = (byte) (V_JSON << 4); System.arraycopy(j, 0, b, 1, j.length); return b;
    }

    static String actionsJson(List<Action> acts) {
        StringBuilder b = new StringBuilder("{\"action_count\":").append(Math.min(3, acts.size()));
        for (int i = 0; i < acts.size() && i < 3; i++) {
            Action x = acts.get(i);
            b.append(",\"action_item").append(i + 1).append("\":{\"TITLE\":").append(q(x.title)).append(",\"ID\":").append(i).append(",\"ICON_URI\":\"\"");
            if (x.remoteKey != null) {
                b.append(",\"remote_inputs\":[{\"label\":").append(q(x.remoteLabel == null ? "" : x.remoteLabel)).append(",\"key\":").append(q(x.remoteKey))
                 .append(",\"allow_free_input\":").append(x.allowFreeInput ? 1 : 0).append(",\"choices\":[");
                for (int c = 0; c < x.choices.size(); c++) { if (c > 0) b.append(','); b.append(q(x.choices.get(c))); }
                b.append("]}]");
            }
            b.append('}');
        }
        return b.append('}').toString();
    }
    /** One MessagingStyle message; sender null = sent by the user (Samsung serialises it as {}). */
    public static String messagingStyleJson(String userName, String conversationTitle, List<Object[]> messages) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        if (userName != null) { b.append("\"user_display_name\":").append(q(userName)); first = false; }
        if (conversationTitle != null) { if (!first) b.append(','); b.append("\"conversation_title\":").append(q(conversationTitle)); first = false; }
        if (!first) b.append(',');
        b.append("\"messages\":[");
        for (int i = 0; i < messages.size(); i++) {
            Object[] m = messages.get(i); if (i > 0) b.append(',');
            if (m[0] == null) { b.append("{}"); continue; }
            b.append("{\"mSender\":").append(q((String) m[0])).append(",\"mTimestamp\":").append((long) (Long) m[1]).append(",\"mText\":").append(q(cap((String) m[2]))).append('}');
        }
        return b.append("]}").toString();
    }

    static byte[] imagePack(Image im, int type) {
        byte[] u = utf8(im.uri); if (u == null) u = new byte[0];
        int n = im.png == null ? 0 : im.png.length;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0); b.write(u.length & 0xFF);                     // Samsung bug: high byte always 0
        b.write(u, 0, u.length); b.write(type); b.write(intBytes(n), 0, 4);
        if (n > 0) b.write(im.png, 0, n);
        return b.toByteArray();
    }

    // ------------------------------------------------------------------ watch -> phone
    public static final class Init {
        public int features, lastSeq, lastQuickPanelSeq; public boolean clearAll, partial;
        public final List<Integer> unread = new ArrayList<>(), clearedSeqs = new ArrayList<>(), blockedAppIds = new ArrayList<>();
        public final List<String> clearedPackages = new ArrayList<>();
    }
    /** A packet from the watch. */
    public static final class In {
        public int version, type, seq = -1, appId = -1, category; public Init init; public String json;
        public final Map<Integer, byte[]> attrs = new LinkedHashMap<>();
        public String error;
        public String attrString(int id) { byte[] b = attrs.get(id); return b == null ? null : new String(b, StandardCharsets.UTF_8); }
    }
    public static In parse(byte[] p) {
        In r = new In();
        if (p == null || p.length == 0) { r.error = "empty"; return r; }
        r.version = (p[0] >> 4) & 0x0F; r.type = p[0] & 0x0F;
        try {
            if (r.version == V_JSON) { r.json = new String(p, 1, p.length - 1, StandardCharsets.UTF_8); return r; }
            if (p[0] == '{') { r.version = V_JSON; r.json = new String(p, StandardCharsets.UTF_8); return r; }   // headerless msgId JSON
            if (r.version == V_INIT) { r.init = parseInit(p); return r; }
            if (p.length < 4) { r.error = "short"; return r; }
            r.seq = ((p[1] & 3) << 16) | ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
            if (r.version != V_B3) return r;                         // v3 (0x30): subtype only
            switch (r.type) {
                case T_SHOW_ON_DEVICE: case T_LAUNCH_APP: case T_READ_ALL: case T_CLEAR_ALL: case T_BLOCK_APP:
                case T_ACTION_REQUEST: case T_NEW_NO_POPUP: case T_NEW_POPUP: {
                    if (p.length < 8) return r;
                    r.appId = ((p[4] & 0xFF) << 8) | (p[5] & 0xFF); r.category = p[6] & 0xFF;
                    int n = p[7] & 0x3F, o = 8;
                    for (int i = 0; i < n && o + 4 <= p.length; i++) {
                        int id = p[o] & 0xFF, len = ((p[o + 1] & 0xFF) << 16) | ((p[o + 2] & 0xFF) << 8) | (p[o + 3] & 0xFF);
                        o += 4; if (o + len > p.length) { r.error = "truncated attribute " + id; break; }
                        r.attrs.put(id, Arrays.copyOfRange(p, o, o + len)); o += len;
                    }
                    return r;
                }
                default: return r;                                   // REMOVED/READ/ADDITIONAL_INFO/SYNC_REQ: seq only
            }
        } catch (Exception e) { r.error = e.toString(); return r; }
    }
    /** Lenient: a truncated INIT still counts (what parsed is kept; partial = true). */
    static Init parseInit(byte[] p) {
        Init in = new Init();
        try { parseInitInto(p, in); } catch (RuntimeException e) { in.partial = true; }
        return in;
    }
    private static void parseInitInto(byte[] p, Init in) {
        int[] o = { 4 };
        in.features = p[0] & 0x0F;
        in.lastSeq = ((p[1] & 3) << 16) | ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
        int n = i32(p, o); for (int i = 0; i < n; i++) in.unread.add(i24(p, o));
        int types = i32(p, o);
        for (int t = 0; t < types; t++) {
            int type = p[o[0]++] & 0xFF;
            if (type == 1) in.clearAll = true;
            else if (type == 2) { int k = i32(p, o); for (int i = 0; i < k; i++) { int len = i32(p, o); in.clearedPackages.add(new String(p, o[0], len, StandardCharsets.UTF_8)); o[0] += len; } }
            else if (type == 3) { int k = i32(p, o); for (int i = 0; i < k; i++) in.clearedSeqs.add(i32(p, o)); }
        }
        if (o[0] + 2 <= p.length) { in.lastQuickPanelSeq = (((p[o[0]] & 0xFF) << 8) | (p[o[0] + 1] & 0xFF)) + 229376; o[0] += 2; }
        if (o[0] + 4 <= p.length) { int k = i32(p, o); for (int i = 0; i < k; i++) { in.blockedAppIds.add(((p[o[0]] & 0xFF) << 8) | (p[o[0] + 1] & 0xFF)); o[0] += 2; } }
    }
    /** ACTION_REQUEST JSON: {"action_id":N,"results":[{"key","value"}]} -> id and key->value. */
    public static int actionId(String json) { try { return new JSONObject(json).optInt("action_id", -1); } catch (Exception e) { return -1; } }
    public static Map<String, String> actionResults(String json) {
        Map<String, String> m = new LinkedHashMap<>();
        try {
            JSONArray a = new JSONObject(json).optJSONArray("results");
            if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject r = a.optJSONObject(i); if (r != null) m.put(r.optString("key"), r.optString("value")); }
        } catch (Exception ignored) {}
        return m;
    }

    // ------------------------------------------------------------------ primitives
    static byte[] packet(int type, int source, int seq, int appId, List<byte[]> attrs) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write((V_B3 << 4) | type); seqBytes(b, source, seq);
        b.write(appId >> 8); b.write(appId); b.write(0); b.write(attrs.size() & 0x3F);
        for (byte[] a : attrs) b.write(a, 0, a.length);
        return b.toByteArray();
    }
    private static void seqBytes(ByteArrayOutputStream b, int source, int seq) {
        b.write(((source << 3) & 0xF8) | ((seq >> 16) & 0x07)); b.write(seq >> 8); b.write(seq);
    }
    static byte[] attr(int id, byte[] data) {
        int n = data == null ? 0 : data.length; byte[] b = new byte[4 + n];
        b[0] = (byte) id; b[1] = (byte) (n >> 16); b[2] = (byte) (n >> 8); b[3] = (byte) n;
        if (n > 0) System.arraycopy(data, 0, b, 4, n);
        return b;
    }
    private static void opt(List<byte[]> a, int id, String v) { if (v != null && !v.isEmpty()) a.add(attr(id, utf8(cap(v)))); }
    /** CommonUtil: > 2048 chars -> first 2047 + "...". */
    public static String cap(String s) { return s == null ? null : s.length() > TEXT_CAP ? s.substring(0, TEXT_CAP - 1) + "..." : s; }
    private static String capTo(String s, int n) { return s.length() > n ? s.substring(0, n) : s; }
    /** TITLE+BODY share a byte budget (NotificationApp.maxByte = 500), truncated at UTF-8 boundaries. */
    static byte[][] budget(String title, String body, int max) {
        byte[] t = utf8(title), d = utf8(body);
        if (t == null) t = new byte[0]; if (d == null) d = new byte[0];
        if (t.length > max) t = truncUtf8(t, max);
        if (t.length + d.length > max) d = truncUtf8(d, max - t.length);
        return new byte[][]{ t.length == 0 ? null : t, d.length == 0 ? null : d };
    }
    static byte[] truncUtf8(byte[] b, int max) {
        if (b.length <= max) return b; int n = Math.max(0, max);
        while (n > 0 && (b[n] & 0xC0) == 0x80) n--;               // don't cut inside a character
        return Arrays.copyOf(b, n);
    }
    /** Samsung: empty string -> no bytes. */
    static byte[] utf8(String s) { return s == null || s.isEmpty() ? null : s.getBytes(StandardCharsets.UTF_8); }
    static byte[] intBytes(int v) { return new byte[]{ (byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v }; }
    static byte[] longBytes(long v) { byte[] b = new byte[8]; for (int i = 0; i < 8; i++) b[i] = (byte) (v >> (56 - 8 * i)); return b; }
    private static int i32(byte[] p, int[] o) { int v = ((p[o[0]] & 0xFF) << 24) | ((p[o[0] + 1] & 0xFF) << 16) | ((p[o[0] + 2] & 0xFF) << 8) | (p[o[0] + 3] & 0xFF); o[0] += 4; return v; }
    private static int i24(byte[] p, int[] o) { int v = ((p[o[0]] & 0xFF) << 16) | ((p[o[0] + 1] & 0xFF) << 8) | (p[o[0] + 2] & 0xFF); o[0] += 3; return v; }
    static String q(String s) {
        if (s == null) s = "";                                                // never let one null drop a notification
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) { case '"': b.append("\\\""); break; case '\\': b.append("\\\\"); break; case '\n': b.append("\\n"); break; case '\r': b.append("\\r"); break; case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
        }
        return b.append('"').toString();
    }
}
