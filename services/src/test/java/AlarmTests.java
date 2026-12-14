import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.AlarmCodec;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import org.json.JSONObject;

public class AlarmTests extends Checks {
    static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static boolean inOrder(String json, String... keys) {
        int last = -1;
        for (String k : keys) { int i = json.indexOf("\"" + k + "\":"); if (i <= last) return false; last = i; }
        return true;
    }
    static long at(int h, int m) {
        Calendar c = Calendar.getInstance(); c.set(2026, Calendar.NOVEMBER, 23, h, m, 30); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
    static String kindSafe(byte[] p) { try { return AlarmCodec.kind(p); } catch (Exception e) { return "THREW " + e; } }

    @Test public void run() {
        System.out.println("Alarm (/system/alarm, ALARM.md):");
        // ALARM.md:3 channel 100; msgId table (Model:7-14, ALARM.md:43-54)
        ok("channel 100", AlarmCodec.CHANNEL_ID == 100);
        ok("msgId constants (Model:7-14)", AlarmCodec.ACTION_REQ.equals("alarm-action-req") && AlarmCodec.ACTION_RSP.equals("alarm-action-rsp")
            && AlarmCodec.ALERT_IND.equals("alarm-alert-ind") && AlarmCodec.NOTI_REQ.equals("alarm-notification-req")
            && AlarmCodec.NOTI_RSP.equals("alarm-notification-rsp") && AlarmCodec.MUTE_REQ.equals("mute-alarm-req")
            && AlarmCodec.WATCH_MUTE_REQ.equals("watch-mute-alarm-req"));
        // ALARM.md:145-152
        ok("action strings (Impl:818-864)", AlarmCodec.A_ENABLE.equals("enable") && AlarmCodec.A_DISABLE.equals("disable")
            && AlarmCodec.A_SNOOZE.equals("snooze-alarm") && AlarmCodec.A_DISMISS.equals("dismiss-alarm")
            && AlarmCodec.A_SNOOZE_SMART.equals("snooze-smart") && AlarmCodec.A_DISMISS_SMART.equals("dismiss-smart"));

        // 2.2 / 6.2: {"msgId":"alarm-notification-rsp","result":"success","version":100}
        ok("notification-rsp exact (ALARM.md:89)", s(AlarmCodec.notificationResponse())
            .equals("{\"msgId\":\"alarm-notification-rsp\",\"result\":\"success\",\"version\":100}"));
        JSONObject nr = j(AlarmCodec.notificationResponse());
        ok("notification-rsp: version is int 100, result string", nr != null && nr.opt("version") instanceof Integer && nr.optInt("version") == 100
            && "success".equals(nr.opt("result")));

        // 2.3: alert on, spec example (ALARM.md:101-104), alarmSoundType 0 per ALARM.md:260
        AlarmCodec.Ringing r = new AlarmCodec.Ringing();
        r.id = 12; r.name = "Wake up"; r.hhmm = 730; r.snoozeAllowed = true; r.alertTimeMs = 1763795400000L; r.nowMs = 1763795401234L;
        r.snzDurationIdx = 1; r.snzRepeatIdx = 2;
        String on = s(AlarmCodec.alertOn(r));
        ok("alert-ind on exact (ALARM.md:102-104, sound 0; snzCount = snoozes left)", on.equals("{\"msgId\":\"alarm-alert-ind\",\"value\":\"on\",\"id\":12,\"alarmName\":\"Wake up\",\"alarmTime\":730,"
            + "\"active\":1,\"snz\":1,\"alertTime\":1763795400000,\"snzDuration\":1,\"snzRepeat\":2,\"snzCount\":3,"
            + "\"currentTime\":1763795401234,\"alarmSoundType\":0,\"unlimitedSnooze\":-1}"));
        AlarmCodec.Ringing last = new AlarmCodec.Ringing(); last.snoozesLeft = 1;
        ok("snoozes left is sent as snzCount", s(AlarmCodec.alertOn(last)).contains("\"snzCount\":1,"));
        AlarmCodec.Ringing ten = new AlarmCodec.Ringing(); ten.snzRepeatIdx = 4;
        ok("default snoozes left follow snzRepeat (index 4 -> 10)", s(AlarmCodec.alertOn(ten)).contains("\"snzCount\":10,"));
        JSONObject jo = j(u(on));
        ok("alert-ind on parses, 14 keys (ALARM.md:286)", jo != null && jo.length() == 14);
        ok("alert-ind on Samsung field order (Json:274-290)", inOrder(on, "msgId", "value", "id", "alarmName", "alarmTime", "active", "snz",
            "alertTime", "snzDuration", "snzRepeat", "snzCount", "currentTime", "alarmSoundType", "unlimitedSnooze"));
        ok("alert-ind on types: alertTime/currentTime long, value string", jo != null && jo.optLong("alertTime") == 1763795400000L
            && jo.optLong("currentTime") == 1763795401234L && "on".equals(jo.opt("value")) && jo.opt("id") instanceof Integer);

        AlarmCodec.Ringing noName = new AlarmCodec.Ringing(); noName.id = 3;
        JSONObject nn = j(AlarmCodec.alertOn(noName));
        ok("alert-ind on, null name: no alarmName key (ALARM.md:125,217)", nn != null && !nn.has("alarmName") && nn.length() == 13);
        ok("defaults: active 1, sound 0, unlimitedSnooze -1 (ALARM.md:259-260)", nn != null && nn.optInt("active") == 1
            && nn.optInt("alarmSoundType", 99) == 0 && nn.optInt("unlimitedSnooze") == -1);

        AlarmCodec.Ringing noSnz = new AlarmCodec.Ringing(); noSnz.id = 4; noSnz.name = "x"; noSnz.snoozeAllowed = false;
        JSONObject ns = j(AlarmCodec.alertOn(noSnz));
        ok("snooze off: snz 0, unlimitedSnooze -1 (ALARM.md:123)", ns != null && ns.optInt("snz") == 0 && ns.optInt("unlimitedSnooze") == -1);
        ok("snooze off: snzCount 0 (the watch hides Snooze)", ns != null && ns.optInt("snzCount", 99) == 0);

        AlarmCodec.Ringing weird = new AlarmCodec.Ringing();
        weird.id = Integer.MIN_VALUE; weird.alertTimeMs = Long.MAX_VALUE; weird.nowMs = Long.MIN_VALUE;
        weird.name = "q\"uo\\te\nnew\tline\r\u0001 é中 😀";
        JSONObject wj = j(AlarmCodec.alertOn(weird));
        ok("label with quotes/control/unicode round-trips as JSON", wj != null && weird.name.equals(wj.optString("alarmName")));
        ok("extreme ints/longs survive", wj != null && wj.optInt("id") == Integer.MIN_VALUE && wj.optLong("alertTime") == Long.MAX_VALUE
            && wj.optLong("currentTime") == Long.MIN_VALUE);
        AlarmCodec.Ringing empty = new AlarmCodec.Ringing(); empty.name = "";
        JSONObject ej = j(AlarmCodec.alertOn(empty));
        ok("empty label kept as \"\"", ej != null && ej.has("alarmName") && ej.optString("alarmName", "x").isEmpty());

        // 2.4 / 2.6 / 2.8
        ok("alert-ind off exact (ALARM.md:132)", s(AlarmCodec.alertOff(12)).equals("{\"msgId\":\"alarm-alert-ind\",\"value\":\"off\",\"id\":12}"));
        ok("alert-ind off replay id 0 (ALARM.md:285)", s(AlarmCodec.alertOff(0)).equals("{\"msgId\":\"alarm-alert-ind\",\"value\":\"off\",\"id\":0}"));
        ok("action-rsp exact (ALARM.md:161)", s(AlarmCodec.actionResponse(12)).equals("{\"msgId\":\"alarm-action-rsp\",\"id\":12}"));
        ok("action-rsp unknown action id 0 (ALARM.md:166)", s(AlarmCodec.actionResponse(0)).equals("{\"msgId\":\"alarm-action-rsp\",\"id\":0}"));
        ok("action-rsp negative id is valid JSON", j(AlarmCodec.actionResponse(-7)) != null && j(AlarmCodec.actionResponse(-7)).optInt("id") == -7);
        ok("mute-alarm-req exact (ALARM.md:174)", s(AlarmCodec.muteRequest()).equals("{\"msgId\":\"mute-alarm-req\"}"));

        // Inbound dispatch: substring on raw text (ALARM.md:35-41)
        ok("kind: notification-req (ALARM.md:62-72)", AlarmCodec.NOTI_REQ.equals(kindSafe(u("{\"msgId\":\"alarm-notification-req\",\"notiState\":\"on\",\"version\":2}"))));
        ok("kind: notification-req without version", AlarmCodec.NOTI_REQ.equals(kindSafe(u("{\"msgId\":\"alarm-notification-req\",\"notiState\":\"off\"}"))));
        ok("kind: action-req (ALARM.md:142)", AlarmCodec.ACTION_REQ.equals(kindSafe(u("{\"msgId\":\"alarm-action-req\",\"id\":12,\"action\":\"dismiss-alarm\"}"))));
        ok("kind: watch-mute-alarm-req (ALARM.md:170)", AlarmCodec.WATCH_MUTE_REQ.equals(kindSafe(u("{\"msgId\":\"watch-mute-alarm-req\"}"))));
        ok("kind: whitespace around msgId still matches (substring)", AlarmCodec.ACTION_REQ.equals(kindSafe(u("{ \"msgId\" : \"alarm-action-req\" }"))));
        ok("kind: non-JSON text with the id matches (Samsung substring)", AlarmCodec.WATCH_MUTE_REQ.equals(kindSafe(u("watch-mute-alarm-req"))));
        ok("kind: phone->watch mute-alarm-req is not watch-mute", kindSafe(u("{\"msgId\":\"mute-alarm-req\"}")) == null);
        ok("kind: phone->watch rsp/ind ids ignored", kindSafe(u("{\"msgId\":\"alarm-action-rsp\",\"id\":1}")) == null
            && kindSafe(u("{\"msgId\":\"alarm-notification-rsp\"}")) == null && kindSafe(u("{\"msgId\":\"alarm-alert-ind\",\"value\":\"on\"}")) == null);
        ok("kind: unused alarm-data-rsp ignored (ALARM.md:50)", kindSafe(u("{\"msgId\":\"alarm-data-rsp\"}")) == null);
        ok("kind: empty payload -> null", kindSafe(new byte[0]) == null);
        ok("kind: {} -> null", kindSafe(u("{}")) == null);
        ok("kind: truncated JSON with id still matches", AlarmCodec.ACTION_REQ.equals(kindSafe(u("{\"msgId\":\"alarm-action-req\",\"id\":"))));
        ok("kind: invalid UTF-8 -> null, no throw", kindSafe(new byte[]{ (byte) 0xff, (byte) 0xfe, (byte) 0xc3, 0x28, 0 }) == null);
        ok("kind: case-sensitive (ALARM-ACTION-REQ -> null)", kindSafe(u("{\"msgId\":\"ALARM-ACTION-REQ\"}")) == null);
        StringBuilder big = new StringBuilder("{\"msgId\":\"alarm-action-req\",\"pad\":\"");
        for (int i = 0; i < 1 << 20; i++) big.append('x');
        ok("kind: 1 MiB payload", AlarmCodec.ACTION_REQ.equals(kindSafe(u(big.append("\"}").toString()))));

        // Time of day HHMM (ALARM.md:114, 208)
        ok("hhmm 07:30 -> 730", AlarmCodec.hhmm(at(7, 30)) == 730);
        ok("hhmm 22:15 -> 2215", AlarmCodec.hhmm(at(22, 15)) == 2215);
        ok("hhmm 00:00 -> 0", AlarmCodec.hhmm(at(0, 0)) == 0);
        ok("hhmm 23:59 -> 2359", AlarmCodec.hhmm(at(23, 59)) == 2359);
        int hm = AlarmCodec.hhmm(at(9, 5));
        ok("hhmm decodes like ClkItem:126-127 (/100, %100)", hm / 100 == 9 && hm % 100 == 5);

        // quote(): JSON string escaping shared by other codecs
        ok("quote plain", AlarmCodec.quote("abc").equals("\"abc\""));
        ok("quote escapes \" \\ \\n \\r \\t", AlarmCodec.quote("a\"b\\c\nd\re\tf").equals("\"a\\\"b\\\\c\\nd\\re\\tf\""));
        ok("quote escapes control chars as \\u00XX", AlarmCodec.quote("\u0001\u001f").equals("\"\\u0001\\u001f\""));
        ok("quote empty", AlarmCodec.quote("").equals("\"\""));

                // ALARM.md:35-41: Samsung checks action-req before notification-req.
        ok("kind: action-req wins when the text also contains notification-req (Samsung's order)",
            AlarmCodec.ACTION_REQ.equals(AlarmCodec.kind("{\"msgId\":\"alarm-action-req\",\"id\":1,\"action\":\"alarm-notification-req\"}".getBytes(StandardCharsets.UTF_8))));
    }
}
