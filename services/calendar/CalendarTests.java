import io.github.nicosp.watchbridge.services.CalendarCodec;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** CalendarCodec against services/calendar/CALENDAR.md (expected bytes come from the spec, not the code). */
public class CalendarTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    interface Body { void run() throws Exception; }
    static boolean noThrow(Body r) { try { r.run(); return true; } catch (Throwable t) { System.out.println("    threw " + t); return false; } }

    static final TimeZone UTC = TimeZone.getTimeZone("UTC"), ATH = TimeZone.getTimeZone("Europe/Athens"), NYC = TimeZone.getTimeZone("America/New_York");
    static final long NOV22 = 1795305600000L;           // 2026-11-22T00:00:00Z
    static final String HEAD = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n", TAIL = "END:VEVENT\r\nEND:VCALENDAR\r\n\r\n";

    static CalendarCodec.Instance inst(long id, long begin, long end) {
        CalendarCodec.Instance i = new CalendarCodec.Instance(); i.eventId = id; i.begin = begin; i.end = end; return i;
    }
    static List<CalendarCodec.Edit> gear(String json) { return CalendarCodec.parseGearChange(json, ATH); }

    public static void main(String[] a) throws Exception {
        System.out.println("Calendar constants (CALENDAR.md 2, 3.3, 4.3):");
        ok("channel 101", CalendarCodec.CHANNEL_ID == 101);
        ok("max text 101 (GearInfo MaxText default)", CalendarCodec.MAX_TEXT == 101);
        ok("default caps 1500 / 750", CalendarCodec.DEFAULT_MAX_EVENTS == 1500 && CalendarCodec.DEFAULT_MAX_ALLDAY == 750);
        ok("msgIds match the catalogue", CalendarCodec.CHANGE_REQ.equals("calendar-change-req") && CalendarCodec.CHANGE_RSP.equals("calendar-change-rsp")
            && CalendarCodec.LIST_REQ.equals("calendar-listwithoption-req") && CalendarCodec.LIST_RSP.equals("calendar-listwithoption-rsp")
            && CalendarCodec.UPDATE_IND.equals("calendar-update-ind") && CalendarCodec.UPDATE_ACK.equals("calendar-update-ack")
            && CalendarCodec.DATECHANGED_REQ.equals("calendar-datechanged-req") && CalendarCodec.DATECHANGED_RSP.equals("calendar-datechanged-rsp")
            && CalendarCodec.SEQUENCE_REQ.equals("calendar-sequence-req") && CalendarCodec.SEQUENCE_RSP.equals("calendar-sequence-rsp")
            && CalendarCodec.FDOW_REQ.equals("calendar-firstdayofweek-req") && CalendarCodec.FDOW_RSP.equals("calendar-firstdayofweek-rsp") && CalendarCodec.FDOW_ACK.equals("calendar-firstdayofweek-ack")
            && CalendarCodec.HOMETZ_REQ.equals("calendar-home-timezone-req") && CalendarCodec.HOMETZ_RSP.equals("calendar-home-timezone-rsp") && CalendarCodec.HOMETZ_ACK.equals("calendar-home-timezone-ack")
            && CalendarCodec.GEARCHANGE_REQ.equals("calendar-gearchange-req") && CalendarCodec.GEARCHANGE_RSP.equals("calendar-gearchange-rsp")
            && CalendarCodec.RECONNECT_GEARCHANGE_REQ.equals("calendar-reconnect-gearchange-req") && CalendarCodec.RECONNECT_GEARCHANGE_RSP.equals("calendar-reconnect-gearchange-rsp")
            && CalendarCodec.ACTION_REQ.equals("calendar-action-req") && CalendarCodec.ACTION_RSP.equals("calendar-action-rsp") && CalendarCodec.ACTION_ACK.equals("calendar-action-ack")
            && CalendarCodec.ACTION_IND.equals("calendar-action-ind") && CalendarCodec.ACTIONUPDATE_ACK.equals("calendar-actionupdate-ack")
            && CalendarCodec.INTENT_REQ.equals("calendar-intent-req") && CalendarCodec.INTENT_RSP.equals("calendar-intent-rsp"));

        System.out.println("Simple messages (CALENDAR.md 1, 2.7-2.9, 2.13):");
        ok("change-rsp success exact (spec 2.1)", s(CalendarCodec.common(CalendarCodec.CHANGE_RSP, true)).equals("{\"msgId\":\"calendar-change-rsp\",\"result\":\"success\",\"reason\":0}"));
        ok("failure is always reason 0 (CommonRsp, Impl:631)", s(CalendarCodec.common(CalendarCodec.DATECHANGED_RSP, false)).equals("{\"msgId\":\"calendar-datechanged-rsp\",\"result\":\"failure\",\"reason\":0}"));
        ok("gearchange / reconnect / action / intent rsp", s(CalendarCodec.common(CalendarCodec.RECONNECT_GEARCHANGE_RSP, true)).equals("{\"msgId\":\"calendar-reconnect-gearchange-rsp\",\"result\":\"success\",\"reason\":0}")
            && s(CalendarCodec.common(CalendarCodec.INTENT_RSP, true)).equals("{\"msgId\":\"calendar-intent-rsp\",\"result\":\"success\",\"reason\":0}"));
        ok("sequence-rsp (spec 2.7)", s(CalendarCodec.sequence(17)).equals("{\"msgId\":\"calendar-sequence-rsp\",\"sequence\":17}"));
        ok("sequence-rsp -1 before change-req", s(CalendarCodec.sequence(-1)).equals("{\"msgId\":\"calendar-sequence-rsp\",\"sequence\":-1}"));
        ok("sequence-rsp large long", s(CalendarCodec.sequence(Long.MAX_VALUE)).equals("{\"msgId\":\"calendar-sequence-rsp\",\"sequence\":9223372036854775807}"));
        ok("firstdayofweek-rsp: data is a STRING (spec 2.8 example)", s(CalendarCodec.firstDayOfWeek(2)).equals("{\"msgId\":\"calendar-firstdayofweek-rsp\",\"data\":\"2\"}"));
        ok("firstdayofweek-rsp: Sunday = 1", s(CalendarCodec.firstDayOfWeek(Calendar.SUNDAY)).equals("{\"msgId\":\"calendar-firstdayofweek-rsp\",\"data\":\"1\"}"));
        ok("home-timezone-rsp disabled (spec 2.9 example)", s(CalendarCodec.homeTimezone()).equals("{\"msgId\":\"calendar-home-timezone-rsp\",\"preferences_home_tz_enabled\":false}"));
        ok("actionupdate-ind exact (spec 2.13)", s(CalendarCodec.actionUpdateInd()).equals("{\"msgId\":\"calendar-actionupdate-ind\",\"result\":\"success\",\"reason\":100}"));
        ok("all messages are valid JSON", noThrow(() -> {
            for (byte[] b : new byte[][]{ CalendarCodec.common("x", true), CalendarCodec.sequence(1), CalendarCodec.firstDayOfWeek(7), CalendarCodec.homeTimezone(), CalendarCodec.actionUpdateInd() })
                new org.json.JSONObject(s(b));
        }));

        System.out.println("Date-times (CALENDAR.md 4.2):");
        ok("14:00 local in Athens -> 20261122T140000Z (local wall clock + literal Z)", CalendarCodec.dateTime(NOV22 + 12 * 3600000L, ATH).equals("20261122T140000Z"));
        ok("same instant in UTC -> 20261122T120000Z", CalendarCodec.dateTime(NOV22 + 12 * 3600000L, UTC).equals("20261122T120000Z"));
        ok("all-day UTC midnight in UTC+2 reads T020000Z", CalendarCodec.dateTime(NOV22, ATH).equals("20261122T020000Z"));
        ok("all-day UTC midnight in UTC-5 lands on the previous day T190000Z", CalendarCodec.dateTime(NOV22, NYC).equals("20261121T190000Z"));
        ok("summer (EEST, UTC+3): 09:00Z -> 120000Z", CalendarCodec.dateTime(1784106000000L, ATH).equals("20260715T120000Z"));
        ok("DST switch 2026-03-29: 00:30Z -> 023000, 01:30Z -> 043000", CalendarCodec.dateTime(1774744200000L, ATH).equals("20260329T023000Z") && CalendarCodec.dateTime(1774747800000L, ATH).equals("20260329T043000Z"));
        ok("epoch 0 in UTC", CalendarCodec.dateTime(0, UTC).equals("19700101T000000Z"));
        ok("seconds kept, millis dropped", CalendarCodec.dateTime(NOV22 + 59999, UTC).equals("20261122T000059Z"));

        System.out.println("Watch time strings (android.text.format.Time.parse, CALENDAR.md 4.2 / 2.10):");
        ok("trailing Z is UTC regardless of phone zone", CalendarCodec.parseTime("20261122T120000Z", ATH) == NOV22 + 12 * 3600000L && CalendarCodec.parseTime("20261122T120000Z", NYC) == NOV22 + 12 * 3600000L);
        ok("no Z = local (Athens winter UTC+2)", CalendarCodec.parseTime("20261122T140000", ATH) == NOV22 + 12 * 3600000L);
        ok("no Z = local (Athens summer UTC+3)", CalendarCodec.parseTime("20260715T120000", ATH) == 1784106000000L);
        ok("no Z = local (New York UTC-5)", CalendarCodec.parseTime("20261121T190000", NYC) == NOV22);
        ok("date-only = all-day, UTC midnight in any zone", CalendarCodec.parseTime("20261122", NYC) == NOV22 && CalendarCodec.parseTime("20261122", ATH) == NOV22);
        ok("round trip: UTC dateTime -> parseTime", CalendarCodec.parseTime(CalendarCodec.dateTime(1795000000000L, UTC), ATH) == 1795000000000L);
        String loc = CalendarCodec.dateTime(1795000000000L, ATH);
        ok("round trip: local dateTime without the fake Z -> same instant", CalendarCodec.parseTime(loc.substring(0, loc.length() - 1), ATH) == 1795000000000L);
        ok("the fake Z read back as UTC is off by the zone offset (spec 4.2 quirk)", CalendarCodec.parseTime(loc, ATH) == 1795000000000L + 2 * 3600000L);
        ok("surrounding whitespace ignored", CalendarCodec.parseTime(" 20261122 ", ATH) == NOV22);
        ok("null -> -1", CalendarCodec.parseTime(null, ATH) == -1);
        ok("empty -> -1", CalendarCodec.parseTime("", ATH) == -1);
        ok("ISO dashes -> -1", CalendarCodec.parseTime("2026-11-22", ATH) == -1 && CalendarCodec.parseTime("2026-11-22T10:00:00Z", ATH) == -1);
        ok("garbage / truncated -> -1", CalendarCodec.parseTime("tomorrow", ATH) == -1 && CalendarCodec.parseTime("2026112", ATH) == -1 && CalendarCodec.parseTime("20261122T", ATH) == -1 && CalendarCodec.parseTime("Z", ATH) == -1);

        System.out.println("vcs body (CALENDAR.md 4.1, 4.3-4.7):");
        CalendarCodec.Instance bare = inst(-1, NOV22, NOV22 + 3600000L);
        ok("minimal instance: optional properties omitted, ALLDAY/REPEAT/EDITABLE/DELETABLE/ORGANIZER always", CalendarCodec.vcs(bare, true, UTC).equals(HEAD
            + "DTEND:20261122T010000Z\r\nDTSTART:20261122T000000Z\r\nALLDAY:0\r\nORIGINALSTART:1795305600000\r\nREPEAT:0\r\nEDITABLE:0\r\nDELETABLE:0\r\nORGANIZER:null\r\n" + TAIL));
        CalendarCodec.Instance empt = inst(5, NOV22, NOV22); empt.title = ""; empt.description = ""; empt.location = ""; empt.timezone = ""; empt.watchUid = ""; empt.organizer = "o";
        ok("empty strings omitted like null", CalendarCodec.vcs(empt, false, UTC).equals(HEAD
            + "UID:5\r\nDTEND:20261122T000000Z\r\nDTSTART:20261122T000000Z\r\nALLDAY:0\r\nORIGINALSTART:1795305600000\r\nREPEAT:0\r\nEDITABLE:0\r\nDELETABLE:0\r\nORGANIZER:o\r\n" + TAIL));
        // All-day recurring instance, tentative, no reminders: spec 4.1 order, 4.2 all-day bytes, 4.6 REPEAT
        CalendarCodec.Instance ad = inst(7, NOV22, NOV22 + 86400000L); ad.allDay = true; ad.repeat = true; ad.title = "Name day"; ad.timezone = "UTC";
        ad.selfAttendeeStatus = 4; ad.color = 0xFF3F51B5; ad.deletable = true; ad.organizer = "me@example.com";
        ok("all-day recurring instance, exact bytes in Athens", CalendarCodec.vcs(ad, true, ATH).equals(HEAD
            + "UID:7\r\nDTEND:20261123T020000Z\r\nDTSTART:20261122T020000Z\r\nSUMMARY:Name day\r\nCOLOR:-12627531\r\nALLDAY:1\r\nTIMEZONE:UTC\r\nSTATUS:TENTATIVE\r\n"
            + "ORIGINALSTART:1795305600000\r\nREPEAT:1\r\nEDITABLE:0\r\nDELETABLE:1\r\nORGANIZER:me@example.com\r\n" + TAIL));
        ok("all-day in New York shows the previous day (spec 4.2, reproduce the bytes)", CalendarCodec.vcs(ad, false, NYC).contains("\r\nDTSTART:20261121T190000Z\r\n"));
        ok("ORIGINALSTART is the raw instance begin, the same in every zone", CalendarCodec.vcs(ad, false, NYC).contains("\r\nORIGINALSTART:1795305600000\r\n"));
        CalendarCodec.Instance st = inst(1, 0, 0);
        int[] stIn = {0, 1, 2, 3, 4}; String[] stOut = {null, "CONFIRMED", "CANCELLED", "TENTATIVE", "TENTATIVE"};
        boolean stOk = true;
        for (int k = 0; k < stIn.length; k++) { st.selfAttendeeStatus = stIn[k]; String v = CalendarCodec.vcs(st, false, UTC);
            stOk &= stOut[k] == null ? !v.contains("STATUS:") : v.contains("\r\nSTATUS:" + stOut[k] + "\r\n"); }
        ok("STATUS: 0 omitted, 1 CONFIRMED, 2 CANCELLED, 3/4 TENTATIVE (spec 4.6)", stOk);
        CalendarCodec.Instance col = inst(1, 0, 0); col.color = 0x00009688;
        ok("COLOR positive int printed as decimal", CalendarCodec.vcs(col, false, UTC).contains("\r\nCOLOR:38536\r\n"));
        col.color = 0xFF009688;
        ok("COLOR signed: 0xFF009688 -> -16738680 (spec 4.5)", CalendarCodec.vcs(col, false, UTC).contains("\r\nCOLOR:-16738680\r\n"));

        // Reminders (spec 4.7)
        CalendarCodec.Instance rem = inst(3, 0, 0); rem.reminders.add(new int[]{1, 5}); rem.reminders.add(new int[]{2, 1440}); rem.reminders.add(new int[]{4, 30});
        String rv = CalendarCodec.vcs(rem, true, UTC);
        ok("one VALARM, pairs sorted minutes descending, methods kept", rv.contains("\r\nORIGINALSTART:0\r\nBEGIN:VALARM\r\nACTION:2\r\nTRIGGER:-PT1440M\r\nACTION:4\r\nTRIGGER:-PT30M\r\nACTION:1\r\nTRIGGER:-PT5M\r\nEND:VALARM\r\nREPEAT:0\r\n"));
        ok("exactly one BEGIN:VALARM", rv.indexOf("BEGIN:VALARM") == rv.lastIndexOf("BEGIN:VALARM"));
        ok("input reminder order not mutated", rem.reminders.get(0)[1] == 5 && rem.reminders.get(1)[1] == 1440);
        ok("reminder:on but no reminders -> no VALARM", !CalendarCodec.vcs(inst(3, 0, 0), true, UTC).contains("VALARM"));
        CalendarCodec.Instance r0 = inst(3, 0, 0); r0.reminders.add(new int[]{0, 0});
        ok("reminder at start: TRIGGER:-PT0M, ACTION:0 (DEFAULT)", CalendarCodec.vcs(r0, true, UTC).contains("BEGIN:VALARM\r\nACTION:0\r\nTRIGGER:-PT0M\r\nEND:VALARM\r\n"));

        // Text (spec 4.3)
        String x100 = "x".repeat(100), x101 = "x".repeat(101);
        CalendarCodec.Instance tx = inst(1, 0, 0);
        tx.title = x100; ok("100 chars kept", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:" + x100 + "\r\n"));
        tx.title = x101; ok("101 chars kept (cut to max)", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:" + x101 + "\r\n"));
        tx.title = x101 + "yz"; ok("103 chars -> 101", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:" + x101 + "\r\n"));
        tx.title = x100 + "😀tail"; ok("surrogate pair at the cut -> max-1, no lone surrogate", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:" + x100 + "\r\n"));
        tx.title = "x".repeat(99) + "😀tail"; ok("pair ending exactly at 101 kept whole", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:" + "x".repeat(99) + "😀\r\n"));
        tx.title = null; tx.location = "L".repeat(500); ok("LOCATION truncated too", CalendarCodec.vcs(tx, false, UTC).contains("\r\nLOCATION:" + "L".repeat(101) + "\r\n"));
        tx.location = null; tx.description = "d".repeat(300); ok("DESCRIPTION truncated too", CalendarCodec.vcs(tx, false, UTC).contains("\r\nDESCRIPTION:" + "d".repeat(101) + "\r\n"));
        tx.description = "a\r\nb\nc"; ok("DESCRIPTION folding: CRLF and LF -> CRLF+space", CalendarCodec.vcs(tx, false, UTC).contains("\r\nDESCRIPTION:a\r\n b\r\n c\r\nDTEND:"));
        tx.description = "a\n\nb"; ok("blank line in DESCRIPTION folds to CRLF space CRLF space", CalendarCodec.vcs(tx, false, UTC).contains("\r\nDESCRIPTION:a\r\n \r\n b\r\nDTEND:"));
        tx.description = "d".repeat(99) + "\nZZZZ"; ok("truncate before folding (101 units, then fold)", CalendarCodec.vcs(tx, false, UTC).contains("\r\nDESCRIPTION:" + "d".repeat(99) + "\r\n Z\r\nDTEND:"));
        tx.description = null; tx.title = "x\ny"; tx.location = "p\r\nq";
        String nf = CalendarCodec.vcs(tx, false, UTC);
        ok("SUMMARY / LOCATION not folded (spec 4.3)", nf.contains("\r\nSUMMARY:x\ny\r\n") && nf.contains("\r\nLOCATION:p\r\nq\r\n"));
        tx.title = "a,b;c\\d:e"; tx.location = null; ok("no escaping of , ; \\ (spec 4.1)", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:a,b;c\\d:e\r\n"));
        tx.title = "Γιορτή 🎉"; ok("non-ASCII text passes through", CalendarCodec.vcs(tx, false, UTC).contains("\r\nSUMMARY:Γιορτή 🎉\r\n"));
        CalendarCodec.Instance wu = inst(-1, 0, 0); wu.watchUid = "w-1";
        ok("WATCHUID without a phone UID still emitted, right after BEGIN", CalendarCodec.vcs(wu, false, UTC).startsWith(HEAD + "WATCHUID:w-1\r\nDTEND:"));
        ok("trailer is END:VCALENDAR + CRLF CRLF", CalendarCodec.vcs(ad, false, ATH).endsWith("END:VCALENDAR\r\n\r\n"));
        ok("no VERSION/PRODID/RRULE", !CalendarCodec.vcs(ad, true, ATH).contains("VERSION") && !CalendarCodec.vcs(ad, true, ATH).contains("PRODID") && !CalendarCodec.vcs(ad, true, ATH).contains("RRULE"));

        System.out.println("list-rsp / update-ind / action-ind (CALENDAR.md 2.3, 2.4, 2.11):");
        ok("list-rsp empty, exact", s(CalendarCodec.list(new ArrayList<>())).equals("{\"msgId\":\"calendar-listwithoption-rsp\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":0,\"list\":[]}"));
        ok("list-rsp two, exact (CRLF escaped as \\r\\n)", s(CalendarCodec.list(Arrays.asList("A\r\n", "B"))).equals(
            "{\"msgId\":\"calendar-listwithoption-rsp\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":2,\"list\":[{\"vcs\":\"A\\r\\n\"},{\"vcs\":\"B\"}]}"));
        String v1 = CalendarCodec.vcs(ad, true, ATH), v2 = CalendarCodec.vcs(rem, true, UTC);
        tx.title = "q\"uote\\ back/slash\ttab\u0001ctl Γ"; String v3 = CalendarCodec.vcs(tx, false, UTC);
        org.json.JSONObject lj = new org.json.JSONObject(s(CalendarCodec.list(Arrays.asList(v1, v2, v3))));
        ok("list-rsp round trip: count + every vcs string identical after JSON parse", lj.getInt("count") == 3 && lj.getJSONArray("list").length() == 3
            && lj.getJSONArray("list").getJSONObject(0).getString("vcs").equals(v1) && lj.getJSONArray("list").getJSONObject(1).getString("vcs").equals(v2)
            && lj.getJSONArray("list").getJSONObject(2).getString("vcs").equals(v3));
        ok("list-rsp has no sequence (spec 2.3)", !lj.has("sequence"));
        ok("list-rsp is UTF-8", Arrays.equals(CalendarCodec.list(Arrays.asList("Γ")), ("{\"msgId\":\"calendar-listwithoption-rsp\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":1,\"list\":[{\"vcs\":\"Γ\"}]}").getBytes(StandardCharsets.UTF_8)));
        ok("update-ind exact: added first, then deleted (spec 2.4)", s(CalendarCodec.update(Arrays.asList("N1", "N2"), Arrays.asList("O1"), 5)).equals(
            "{\"msgId\":\"calendar-update-ind\",\"specVersion\":1,\"reason\":0,\"result\":\"success\",\"count\":2,\"deleted_count\":1,\"sequence\":5,\"list\":[{\"vcs\":\"N1\"},{\"vcs\":\"N2\"},{\"deleted_vcs\":\"O1\"}]}"));
        ok("update-ind deletions only", s(CalendarCodec.update(new ArrayList<>(), Arrays.asList("O1"), 1)).endsWith("\"count\":0,\"deleted_count\":1,\"sequence\":1,\"list\":[{\"deleted_vcs\":\"O1\"}]}"));
        org.json.JSONObject uj = new org.json.JSONObject(s(CalendarCodec.update(Arrays.asList(v1), Arrays.asList(v3), 9)));
        ok("update-ind round trip", uj.getInt("count") == 1 && uj.getInt("deleted_count") == 1 && uj.getLong("sequence") == 9
            && uj.getJSONArray("list").getJSONObject(0).getString("vcs").equals(v1) && uj.getJSONArray("list").getJSONObject(1).getString("deleted_vcs").equals(v3));
        org.json.JSONObject aj = new org.json.JSONObject(s(CalendarCodec.actionInd(1795000000000L, 77, v3)));
        ok("action-ind keys in spec order, long id, vcs round trip", s(CalendarCodec.actionInd(1795000000000L, 77, "V")).equals("{\"msgId\":\"calendar-action-ind\",\"id\":1795000000000,\"notifyId\":77,\"vcs\":\"V\"}")
            && aj.getString("vcs").equals(v3) && aj.getInt("notifyId") == 77);
        ok("action-ind negative notifyId stays valid JSON", noThrow(() -> new org.json.JSONObject(s(CalendarCodec.actionInd(-1, -5, "")))));

        System.out.println("Event selection caps (CALENDAR.md 3.3):");
        List<CalendarCodec.Instance> pool = new ArrayList<>();
        for (int i = 0; i < 4; i++) { CalendarCodec.Instance c = inst(i, 1000 * i, 1000 * i + 1); c.allDay = true; pool.add(c); }
        for (int i = 0; i < 4; i++) pool.add(inst(100 + i, 10 * i, 10 * i + 1));
        List<CalendarCodec.Instance> sel = CalendarCodec.select(pool, 0, 0);
        ok("caps <= 0 -> defaults 1500/750 (everything fits)", sel.size() == 8);
        ok("all-day ordered by event_id DESC, then timed by begin DESC", sel.get(0).eventId == 3 && sel.get(3).eventId == 0 && sel.get(4).begin == 30 && sel.get(7).begin == 0);
        sel = CalendarCodec.select(pool, 3, 10);
        ok("total < all-day cap: all-day limited by total", sel.size() == 3 && sel.get(2).allDay && sel.get(2).eventId == 1);
        sel = CalendarCodec.select(pool, 5, 1);
        ok("cap bites: earliest timed instances lost", sel.size() == 5 && sel.get(0).eventId == 3 && sel.get(1).begin == 30 && sel.get(4).begin == 0);
        ok("empty input", CalendarCodec.select(new ArrayList<>(), 10, 5).isEmpty());

        System.out.println("Sync state (CALENDAR.md 2.1, 2.2, 2.6, 3.2, 3.4):");
        CalendarCodec.Sync sy = new CalendarCodec.Sync();
        ok("fresh: sequence -1, no window", sy.sequence == -1 && !sy.hasWindow());
        ok("diff before any change-req -> null (ignored while sequence < 0)", sy.diff(Arrays.asList("A")) == null);
        sy.reset(true);
        ok("change-req reset: window empty (start MAX, end 0), sequence 0, supportSync", sy.start == Long.MAX_VALUE && sy.end == 0 && sy.sequence == 0 && sy.supportSync && !sy.hasWindow());
        sy.list(100, 200, Arrays.asList("A", "B"));
        sy.list(50, 150, Arrays.asList("C"));
        sy.list(120, 300, new ArrayList<>());
        ok("listwithoption widens the window to the union", sy.start == 50 && sy.end == 300 && sy.hasWindow());
        ok("same contents -> no update-ind", sy.diff(Arrays.asList("A", "B", "C")) == null && sy.sequence == 0);
        byte[] d1 = sy.diff(Arrays.asList("A", "B2", "C", "D"));
        org.json.JSONObject dj = new org.json.JSONObject(s(d1));
        ok("edit = deleted old + added new; sequence incremented before sending", sy.sequence == 1 && dj.getInt("count") == 2 && dj.getInt("deleted_count") == 1 && dj.getLong("sequence") == 1
            && dj.getJSONArray("list").getJSONObject(0).getString("vcs").equals("B2") && dj.getJSONArray("list").getJSONObject(1).getString("vcs").equals("D")
            && dj.getJSONArray("list").getJSONObject(2).getString("deleted_vcs").equals("B"));
        ok("snapshot := current after a diff", sy.diff(Arrays.asList("A", "B2", "C", "D")) == null);
        ok("duplicates in current are collapsed", sy.diff(Arrays.asList("A", "A", "B2", "C", "D")) == null);
        byte[] d2 = sy.diff(new ArrayList<>());
        ok("everything gone -> only deleted_vcs, sequence 2", d2 != null && new org.json.JSONObject(s(d2)).getInt("deleted_count") == 4 && new org.json.JSONObject(s(d2)).getInt("count") == 0 && sy.sequence == 2);
        sy.replaceWindow(1000, 2000);
        ok("datechanged replaces (no union)", sy.start == 1000 && sy.end == 2000);
        sy.reset(false);
        ok("reset wipes the snapshot: everything is new again", !sy.supportSync && new org.json.JSONObject(s(sy.diff(Arrays.asList("A")))).getInt("count") == 1);
        String ev42 = HEAD + "UID:42\r\nSUMMARY:A\r\n";
        CalendarCodec.Sync cf = new CalendarCodec.Sync(); cf.reset(true); cf.list(0, 10, Arrays.asList(ev42));
        ok("conflict: deleted on the phone since sync -> changed", cf.phoneChanged(42, new ArrayList<>()));
        ok("conflict: event never sent and not present -> unchanged", !cf.phoneChanged(7, Arrays.asList(ev42)));
        ok("conflict: new instance added on the phone -> changed", cf.phoneChanged(42, Arrays.asList(ev42, ev42 + "X")));

        System.out.println("gearchange-req parse (CALENDAR.md 2.10, 4.7):");
        List<CalendarCodec.Edit> g = gear("{\"msgId\":\"calendar-gearchange-req\",\"count\":1,\"list\":[{\"ISDELETED\":\"0\",\"UID\":42,\"WATCHUID\":\"w-9\",\"REPEAT\":1,\"ORIGINALSTART\":1795305600000,"
            + "\"ORGANIZER\":\"me@example.com\",\"TIMEZONE\":\"Europe/Athens\",\"ALLDAY\":1,\"DTSTART\":\"20261122\",\"DTEND\":\"20261123\",\"SUMMARY\":\"Name day\",\"LOCATION\":\"Home\","
            + "\"DESCRIPTION\":\"l1\\nl2\",\"ALARM_LIST\":[{\"TRIGGER\":1440,\"ACTION\":1},{\"TRIGGER\":0,\"ACTION\":4}]}]}");
        CalendarCodec.Edit e = g == null || g.isEmpty() ? null : g.get(0);
        ok("every key of the spec table parsed", e != null && g.size() == 1 && !e.deleted && e.uid == 42 && "w-9".equals(e.watchUid) && e.repeat && e.originalStart == 1795305600000L
            && "me@example.com".equals(e.organizer) && "Europe/Athens".equals(e.timezone) && e.allDay && e.start == NOV22 && e.end == NOV22 + 86400000L
            && "Name day".equals(e.summary) && "Home".equals(e.location) && "l1\nl2".equals(e.description));
        ok("ALARM_LIST -> {ACTION method, TRIGGER minutes} in order", e != null && e.alarms.size() == 2 && e.alarms.get(0)[0] == 1 && e.alarms.get(0)[1] == 1440 && e.alarms.get(1)[0] == 4 && e.alarms.get(1)[1] == 0);
        g = gear("{\"count\":1,\"list\":[{\"WATCHUID\":\"n1\"}]}"); e = g.get(0);
        ok("absent keys: new event (uid -1), TIMEZONE default UTC, times -1, not deleted/repeat/all-day, no texts/alarms",
            e.uid == -1 && "UTC".equals(e.timezone) && e.start == -1 && e.end == -1 && !e.deleted && !e.repeat && !e.allDay && e.originalStart == 0
            && e.summary == null && e.location == null && e.description == null && e.organizer == null && e.alarms.isEmpty());
        g = gear("{\"count\":1,\"list\":[{\"UID\":-5,\"TIMEZONE\":null,\"SUMMARY\":null,\"WATCHUID\":null}]}"); e = g.get(0);
        ok("negative UID = new event; JSON null -> defaults", e.uid < 0 && "UTC".equals(e.timezone) && e.summary == null && e.watchUid == null);
        g = gear("{\"count\":1,\"list\":[{\"WATCHUID\":12345}]}");
        ok("numeric WATCHUID kept as string", "12345".equals(g.get(0).watchUid));
        g = gear("{\"count\":6,\"list\":[{\"ISDELETED\":\"0\"},{\"ISDELETED\":0},{\"ISDELETED\":\"1\"},{\"ISDELETED\":\"true\"},{\"ISDELETED\":\"\"},{\"ISDELETED\":null}]}");
        ok("ISDELETED: anything except \"0\" means deleted (spec 2.10)", g.size() == 6 && !g.get(0).deleted && !g.get(1).deleted && g.get(2).deleted && g.get(3).deleted && g.get(4).deleted && !g.get(5).deleted);
        g = gear("{\"count\":1,\"list\":[{\"UID\":7,\"ISDELETED\":\"1\",\"REPEAT\":1,\"ORIGINALSTART\":1795305600000}]}");
        ok("single-instance delete of a recurring event", g.get(0).deleted && g.get(0).repeat && g.get(0).uid == 7 && g.get(0).originalStart == 1795305600000L);
        g = gear("{\"count\":2,\"list\":[{\"DTSTART\":\"20261122T140000\",\"DTEND\":\"20261122T150000\"},{\"DTSTART\":\"20261122T120000Z\"}]}");
        ok("timed DTSTART: no Z in phone zone, Z = UTC", g.get(0).start == NOV22 + 12 * 3600000L && g.get(0).end == NOV22 + 13 * 3600000L && g.get(1).start == NOV22 + 12 * 3600000L);
        ok("ALLDAY only when == 1", gear("{\"count\":1,\"list\":[{\"ALLDAY\":2}]}").get(0).allDay == false && gear("{\"count\":1,\"list\":[{\"ALLDAY\":0}]}").get(0).allDay == false);
        ok("REPEAT any non-zero int = recurring", gear("{\"count\":1,\"list\":[{\"REPEAT\":3}]}").get(0).repeat && !gear("{\"count\":1,\"list\":[{\"REPEAT\":0}]}").get(0).repeat);
        ok("count 0 -> list not read (spec: only if > 0)", gear("{\"count\":0,\"list\":[{\"UID\":1}]}").isEmpty());
        ok("count negative -> list not read", gear("{\"count\":-1,\"list\":[{\"UID\":1}]}").isEmpty());
        ok("empty list -> no edits", gear("{\"count\":0,\"list\":[]}").isEmpty());
        ok("reconnect-gearchange body parses the same", gear("{\"msgId\":\"calendar-reconnect-gearchange-req\",\"count\":1,\"list\":[{\"UID\":3,\"SUMMARY\":\"s\"}]}").get(0).uid == 3);

        System.out.println("gearchange-req malformed input:");
        ok("non-JSON -> null (failure reply)", gear("not json") == null);
        ok("empty string -> null", gear("") == null);
        ok("null -> null, no throw", noThrow(() -> { if (gear(null) != null) throw new AssertionError("non-null"); }));
        ok("truncated JSON -> null", gear("{\"count\":1,\"list\":[{\"UID\":4") == null);
        ok("top-level array -> null", gear("[{\"UID\":1}]") == null);
        ok("{} -> no edits, no throw", gear("{}") != null && gear("{}").isEmpty());
        ok("list is not an array -> no edits", gear("{\"count\":1,\"list\":\"x\"}").isEmpty() && gear("{\"count\":1,\"list\":{\"UID\":1}}").isEmpty());
        g = gear("{\"count\":4,\"list\":[1,\"s\",null,{\"UID\":8}]}");
        ok("non-object list items skipped, the rest kept", g.size() == 1 && g.get(0).uid == 8);
        g = gear("{\"count\":1,\"list\":[{\"DTSTART\":\"soon\",\"DTEND\":\"\"}]}");
        ok("unparseable DTSTART/DTEND -> -1, no throw", g.get(0).start == -1 && g.get(0).end == -1);
        g = gear("{\"count\":1,\"list\":[{\"DTSTART\":true,\"DTEND\":{}}]}");
        ok("DTSTART of the wrong JSON type -> -1", g.get(0).start == -1 && g.get(0).end == -1);
        g = gear("{\"count\":1,\"list\":[{\"ALARM_LIST\":\"15\"}]}");
        ok("ALARM_LIST not an array -> no alarms", g.get(0).alarms.isEmpty());
        g = gear("{\"count\":1,\"list\":[{\"ALARM_LIST\":[15,null,{\"TRIGGER\":30,\"ACTION\":1}]}]}");
        ok("non-object alarm items skipped", g.get(0).alarms.size() == 1 && g.get(0).alarms.get(0)[1] == 30);
        g = gear("{\"count\":1,\"list\":[{\"ORIGINALSTART\":\"x\",\"REPEAT\":\"x\",\"ALLDAY\":\"x\"}]}");
        ok("non-numeric ints -> defaults (0 / false)", g.get(0).originalStart == 0 && !g.get(0).repeat && !g.get(0).allDay);
        String big = "s".repeat(1 << 20);
        g = gear("{\"count\":1,\"list\":[{\"SUMMARY\":\"" + big + "\"}]}");
        ok("1 MB SUMMARY passed through (truncation is the phone's vcs job)", g.get(0).summary.length() == 1 << 20);
        StringBuilder many = new StringBuilder("{\"count\":20000,\"list\":[");
        for (int i = 0; i < 20000; i++) { if (i > 0) many.append(','); many.append("{\"UID\":").append(i).append('}'); }
        g = gear(many.append("]}").toString());
        ok("20000 entries parsed", g.size() == 20000 && g.get(19999).uid == 19999);
        ok("ORIGINALSTART at Long.MAX_VALUE", gear("{\"count\":1,\"list\":[{\"ORIGINALSTART\":9223372036854775807}]}").get(0).originalStart == Long.MAX_VALUE);

                // A UID that isn't a number: Samsung's getLong throws, so the message fails (failure reply)
        // rather than the edit becoming an insert (a duplicate event on the phone).
        { java.util.TimeZone tz = java.util.TimeZone.getTimeZone("UTC");
          ok("non-numeric UID fails the message (no insert)", CalendarCodec.parseGearChange(
              "{\"count\":1,\"list\":[{\"UID\":\"abc\",\"SUMMARY\":\"x\",\"DTSTART\":\"20261122T100000Z\",\"DTEND\":\"20261122T110000Z\"}]}", tz) == null);
          java.util.List<CalendarCodec.Edit> ed = CalendarCodec.parseGearChange("{\"count\":1,\"list\":[{\"UID\":\"42\",\"SUMMARY\":\"x\"}]}", tz);
          ok("numeric-string UID still accepted", ed != null && ed.size() == 1 && ed.get(0).uid == 42); }
        // Strict like android.text.format.Time.parse: no trailing junk, no rolled-over fields.
        { java.util.TimeZone utc = java.util.TimeZone.getTimeZone("UTC");
          ok("parseTime: trailing junk rejected", CalendarCodec.parseTime("20261122T100000junk", utc) == -1 && CalendarCodec.parseTime("20261122T100000Zx", utc) == -1);
          ok("parseTime: month 13 / day 40 / hour 25 rejected", CalendarCodec.parseTime("20261340T100000Z", utc) == -1
              && CalendarCodec.parseTime("20261140T100000Z", utc) == -1 && CalendarCodec.parseTime("20261122T250000Z", utc) == -1 && CalendarCodec.parseTime("20261340", utc) == -1);
          ok("parseTime: valid forms still parse", CalendarCodec.parseTime("20261122T100000Z", utc) == 1795341600000L && CalendarCodec.parseTime("20261122", utc) == 1795305600000L); }
System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
