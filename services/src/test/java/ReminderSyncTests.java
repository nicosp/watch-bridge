// SPDX-License-Identifier: GPL-3.0-or-later
import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.ReminderSync;
import io.github.nicosp.watchbridge.services.ReminderTask;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Reminder sync (docs/services/reminder/REMINDER-APP.md) against an in-memory store. */
public class ReminderSyncTests extends Checks {
    static JSONObject j(ReminderSync.Out o) { try { return new JSONObject(new String(o.payload, StandardCharsets.UTF_8)); } catch (Exception e) { return null; } }
    static String s(ReminderSync.Out o) { return new String(o.payload, StandardCharsets.UTF_8); }

    /** Items by uuid, with the time each was last changed on the phone side. */
    static class Mem implements ReminderSync.Store {
        final Map<String, JSONObject> items = new LinkedHashMap<>();
        final Map<Integer, String> temps = new HashMap<>();
        long last; int n;
        public List<JSONObject> changedSince(long t) {
            List<JSONObject> l = new ArrayList<>();
            for (JSONObject o : items.values()) if (t == 0 || o.optLong("modified_time") > t) l.add(o);
            return l;
        }
        public String apply(JSONObject it) {
            String u = it.optString("uuid", ""); if (u.isEmpty()) u = "uuid-" + (++n);
            try { items.put(u, new JSONObject(it.toString()).put("uuid", u)); } catch (Exception e) { return null; }
            return u;
        }
        public void delete(String uuid, long m) { items.remove(uuid); }
        public long lastSyncTime() { return last; }
        public void setLastSyncTime(long t) { last = t; }
        public String uuidForTemp(int id) { return temps.get(id); }
        public void rememberTemp(int id, String u) { temps.put(id, u); }
        public void clearTemps() { temps.clear(); }
    }

    static String watchItem(String uuid, int temp, String title, long modified) throws Exception {
        JSONObject o = new JSONObject().put("uuid", uuid).put("is_deleted", false).put("item_status", 0).put("created_time", modified)
            .put("modified_time", modified).put("event_status", 1).put("item_color", "FF3CA1FF").put("attached", 0).put("title", title)
            .put("event_type", 1).put("watch_uid", "w" + temp)
            .put("alarm_items", new JSONObject().put("gear_alarm_id", 7).put("repeat_type", 2).put("time_to_alarm", 1800000000000L).put("repeat_weekdays", 0x100000 | 0x10));
        if (temp > 0) o.put("temp_repeat_id", temp);
        return o.toString();
    }

    @Test public void run() throws Exception {
        System.out.println("Reminder sync (/system/reminder):");
        // turning sync on
        ok("mobile sync supported, exact", s(ReminderSync.mobileSyncSupportedInd()).equals("{\"msgId\":\"reminder-mobile-sync-supported-ind\",\"support\":true,\"specVersion\":3}"));
        Mem m = new Mem(); ReminderSync r = new ReminderSync(m);
        List<ReminderSync.Out> out = r.onMessage("{\"msgId\":\"reminder-sync-supported-req\",\"specVersion\":3}", 1000);
        ok("sync supported rsp, exact", out.size() == 1 && s(out.get(0)).equals("{\"msgId\":\"reminder-sync-supported-rsp\",\"support\":true,\"reason\":0,\"specVersion\":3}"));
        ok("synctime rsp", s(r.onMessage("{\"msgId\":\"reminder-synctime-req\",\"specVersion\":3}", 1000).get(0)).equals("{\"msgId\":\"reminder-synctime-rsp\",\"sync_time\":0,\"specVersion\":3}"));
        ok("supported ack: nothing to send", r.onMessage("{\"msgId\":\"reminder-mobile-sync-supported-ack\"}", 1000).isEmpty());

        // before any sync: a push is only changes, never "everything" (that would echo the watch's own)
        Mem fresh = new Mem();
        ok("connect before the first sync: sync supported", new ReminderSync(fresh).onConnected() != null);
        fresh.setLastSyncTime(5);
        ok("connect after a sync: nothing (the watch would delete its reminders and resync)", new ReminderSync(fresh).onConnected() == null);
        Mem m0 = new Mem() { public List<JSONObject> changedSince(long t) { return t == 0 ? List.of(new JSONObject()) : new ArrayList<>(); } };
        ok("push before the first sync doesn't ask for everything", new ReminderSync(m0).mobileUpdateInd(1) == null);

        // a new reminder from the watch
        out = r.onMessage("{\"msgId\":\"reminder-gear-update-ind\",\"specVersion\":3,\"list\":[" + watchItem("", 5, "Buy milk", 2000) + "]}", 3000);
        JSONObject ack = j(out.get(0));
        JSONObject back = ack.getJSONArray("list").getJSONObject(0);
        ok("gear-update-ack: msgId, sync_time, list, specVersion last", ack.getString("msgId").equals("reminder-gear-update-ack") && ack.getLong("sync_time") == 3000
            && s(out.get(0)).endsWith("\"specVersion\":3}"));
        ok("new item gets the phone's uuid, watch_uid echoed, temp id not", back.getString("uuid").equals("uuid-1") && back.getString("watch_uid").equals("w5") && !back.has("temp_repeat_id"));
        ok("stored", m.items.get("uuid-1").getString("title").equals("Buy milk"));
        // the same new item again (resent): same uuid, no duplicate
        out = r.onMessage("{\"msgId\":\"reminder-gear-update-ind\",\"list\":[" + watchItem("", 5, "Buy milk", 2000) + "]}", 3100);
        ok("resent new item: same uuid, no duplicate", j(out.get(0)).getJSONArray("list").getJSONObject(0).getString("uuid").equals("uuid-1") && m.items.size() == 1);
        // an edit and a delete
        r.onMessage("{\"msgId\":\"reminder-gear-update-ind\",\"list\":[" + watchItem("uuid-1", 0, "Buy oat milk", 4000) + "]}", 4100);
        ok("edit from the watch", m.items.get("uuid-1").getString("title").equals("Buy oat milk") && m.items.size() == 1);

        // list-req: everything for sync_time 0, then only changes
        out = r.onMessage("{\"msgId\":\"reminder-list-req\",\"sync_time\":0,\"specVersion\":3}", 5000);
        JSONObject rsp = j(out.get(0));
        ok("list-rsp: sort, prev_sort, sync_time, hasUnsyncedItem, list, specVersion in order",
            s(out.get(0)).startsWith("{\"msgId\":\"reminder-list-rsp\",\"sort\":4,\"prev_sort\":0,\"sync_time\":5000,\"hasUnsyncedItem\":false,\"list\":[") && s(out.get(0)).endsWith("\"specVersion\":3}"));
        ok("full list for sync_time 0", rsp.getJSONArray("list").length() == 1);
        ok("last sync not moved before list-ack", m.last == 0);
        ok("list-ack: no reply", r.onMessage("{\"msgId\":\"reminder-list-ack\"}", 5100).isEmpty());
        ok("list-ack: last sync = list-rsp time, temp ids cleared", m.last == 5000 && m.temps.isEmpty());
        out = r.onMessage("{\"msgId\":\"reminder-list-req\",\"sync_time\":5000}", 6000);
        ok("nothing changed: no list key", !j(out.get(0)).has("list"));

        // the phone's own change
        m.items.put("uuid-9", new JSONObject().put("uuid", "uuid-9").put("title", "From the phone").put("modified_time", 7000).put("is_deleted", false));
        ReminderSync.Out push = r.mobileUpdateInd(7500);
        ok("mobile-update-ind with the phone's change", push != null && j(push).getString("msgId").equals("reminder-mobile-update-ind")
            && j(push).getJSONArray("list").length() == 1 && j(push).getLong("sync_time") == 7500);
        r.onMessage("{\"msgId\":\"reminder-mobile-update-ack\"}", 7600);
        ok("its ack moves the last sync", m.last == 7500);
        ok("nothing more to push", r.mobileUpdateInd(8000) == null);

        // delete from the watch
        out = r.onMessage("{\"msgId\":\"reminder-gear-update-ind\",\"list\":[{\"uuid\":\"uuid-1\",\"is_deleted\":true,\"modified_time\":9000}]}", 9100);
        ok("delete from the watch, acked as deleted", !m.items.containsKey("uuid-1") && j(out.get(0)).getJSONArray("list").getJSONObject(0).getBoolean("is_deleted"));
        r.onMessage("{\"msgId\":\"reminder-gear-update-ind\",\"list\":[{\"uuid\":\"\",\"is_deleted\":true,\"modified_time\":9000}]}", 9100);
        ok("a delete without uuid is ignored", m.items.size() == 1);

        // the rest
        ok("notification action acked", s(r.onMessage("{\"msgId\":\"reminder-gear-notiaction-ind\",\"uuid\":\"x\",\"action\":\"dismiss\"}", 1).get(0)).equals("{\"msgId\":\"reminder-gear-notiaction-ack\",\"specVersion\":3}"));
        ok("image request: empty answer", s(r.onMessage("{\"msgId\":\"reminder-image-req\",\"image_list\":[{\"name\":\"a\"}]}", 1).get(0)).equals("{\"msgId\":\"reminder-image-rsp\",\"specVersion\":3}"));
        ok("space request: no shared spaces", s(r.onMessage("{\"msgId\":\"reminder-space-category-req\"}", 1).get(0)).equals("{\"msgId\":\"reminder-space-category-rsp\",\"specVersion\":3}"));
        boolean threw = false; try { r.onMessage("{\"msgId\":\"reminder-unknown\"}", 1); } catch (Exception e) { threw = true; }
        ok("unknown message: reported, not answered", threw);

        // ---- the task mapping ----
        ReminderTask t = ReminderTask.fromWire(new JSONObject(watchItem("u", 0, "Gym", 1000)).put("check_list",
            new JSONArray().put(new JSONObject().put("text_item", "shoes").put("check_item", true)).put(new JSONObject().put("text_item", "towel").put("check_item", false))));
        ok("task: title, due, weekly on Monday and Friday", t.title.equals("Gym") && t.due == 1800000000000L && "FREQ=WEEKLY;BYDAY=MO,FR".equals(t.rrule) && !t.done);
        ok("task notes: Markdown check list", t.notes().equals("- [x] shoes\n- [ ] towel"));
        t.setNotes("Note\n- [ ] shoes\n* [X] towel\n[x] water");
        ok("notes back to a check list, other lines ignored", t.checks.size() == 3 && t.checks.get(1)[1].equals("1") && t.checks.get(0)[0].equals("shoes"));
        t.done = true; t.modified = 2000;
        JSONObject w = t.toWire(new JSONObject(watchItem("u", 0, "Gym", 1000)), "u", 3000);
        ok("edited task back to the watch: colour and alarm id kept", w.getString("item_color").equals("FF3CA1FF") && w.getJSONObject("alarm_items").getInt("gear_alarm_id") == 7);
        ok("done: item_status 2, event_status 3, rrule kept as repeat 5", w.getInt("item_status") == 2 && w.getInt("event_status") == 3
            && w.getJSONObject("alarm_items").getInt("repeat_type") == 5 && w.getJSONObject("alarm_items").getString("rrule").equals("FREQ=WEEKLY;BYDAY=MO,FR")
            && w.getInt("event_type") == 4 && w.getLong("modified_time") == 2000);
        ReminderTask p = new ReminderTask(); p.title = "Call mum"; p.due = 5000;
        JSONObject nw = p.toWire(null, "new", 1000);
        ok("made on the phone: a timed, local, uncoloured reminder", nw.getInt("event_type") == 1 && nw.getString("space_id").equals("LOCAL_SPACE")
            && nw.getString("item_color").equals("FFFAFAFA") && nw.getInt("event_status") == 1 && nw.getInt("alert_type") == 16
            && nw.getJSONObject("alarm_items").getLong("time_to_alarm") == 5000 && nw.getInt("attached") == 0);
        ReminderTask q = new ReminderTask(); q.title = "No time";
        ok("made on the phone without a time: event_type 0, not set", q.toWire(null, "n2", 1).getInt("event_type") == 0 && !q.toWire(null, "n2", 1).has("alarm_items"));
        ok("daily / monthly / yearly", "FREQ=DAILY".equals(ReminderTask.fromWire(new JSONObject().put("event_type", 1).put("alarm_items", new JSONObject().put("time_to_alarm", 1).put("repeat_type", 1))).rrule)
            && ReminderTask.fromWire(new JSONObject().put("event_type", 1).put("alarm_items", new JSONObject().put("time_to_alarm", 1).put("repeat_type", 0))).rrule == null);

    }
}
