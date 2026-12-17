// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The phone's side of reminder sync with a Tizen watch (/system/reminder, channel 103), playing
 * Samsung Reminder (docs/services/reminder/REMINDER-APP.md). Pure Java: the reminders themselves live
 * behind {@link Store}, which keeps each one in the watch's own item format ("wire item", §3).
 *
 * The phone starts it once: {@link #onConnected()} sends mobile-sync-supported-ind until the first
 * sync is done (Samsung's plugin opens the service itself, REMINDER.md). Only once, as Samsung's
 * phone does: a watch that already syncs deletes all its reminders when it gets that message again,
 * and takes the phone's list afresh (w-reminder-consumer, R850XXU1DWK2). Then the watch asks for changes (list-req), sends its own
 * (gear-update-ind), and the phone pushes its changes ({@link #mobileUpdateInd}).
 */
public final class ReminderSync {
    public static final int SPEC_VERSION = 3;
    public static final String SUPPORTED_REQ = "reminder-sync-supported-req", SUPPORTED_RSP = "reminder-sync-supported-rsp",
        MOBILE_SUPPORTED_IND = "reminder-mobile-sync-supported-ind", MOBILE_SUPPORTED_ACK = "reminder-mobile-sync-supported-ack",
        SYNCTIME_REQ = "reminder-synctime-req", SYNCTIME_RSP = "reminder-synctime-rsp",
        LIST_REQ = "reminder-list-req", LIST_RSP = "reminder-list-rsp", LIST_ACK = "reminder-list-ack",
        GEAR_UPDATE_IND = "reminder-gear-update-ind", GEAR_UPDATE_ACK = "reminder-gear-update-ack",
        MOBILE_UPDATE_IND = "reminder-mobile-update-ind", MOBILE_UPDATE_ACK = "reminder-mobile-update-ack",
        GEAR_NOTIACTION_IND = "reminder-gear-notiaction-ind", GEAR_NOTIACTION_ACK = "reminder-gear-notiaction-ack",
        IMAGE_REQ = "reminder-image-req", IMAGE_RSP = "reminder-image-rsp",
        SPACE_REQ = "reminder-space-category-req", SPACE_RSP = "reminder-space-category-rsp";
    /** Samsung's phone default sort (forced to 4 when unknown, REMINDER-APP.md §2.3). */
    static final int SORT = 4;

    /** Where the reminders are kept. Items are wire items (REMINDER-APP.md §3.1). */
    public interface Store {
        /** Items changed (including deletions, is_deleted:true) after this time; all of them for 0. */
        List<JSONObject> changedSince(long syncTime);
        /** Stores an item from the watch (new when its uuid is ""), returns its uuid, or null if refused. */
        String apply(JSONObject item);
        /** Deletes an item the watch deleted. */
        void delete(String uuid, long modifiedTime);
        /** The last time both sides agreed. */
        long lastSyncTime();
        void setLastSyncTime(long t);
        /** The uuid already given to a resent new item (temp_repeat_id), or null. */
        String uuidForTemp(int tempId);
        void rememberTemp(int tempId, String uuid);
        void clearTemps();
    }

    /** One message for the watch, and a note for the log. */
    public static final class Out {
        public final byte[] payload; public final String note;
        Out(String json, String note) { this.payload = json.getBytes(StandardCharsets.UTF_8); this.note = note; }
    }

    private final Store store;
    private long pendingSyncTime = -1;          // list-rsp sent: becomes lastSyncTime on list-ack
    private long pushedSyncTime = -1;           // mobile-update-ind sent: becomes lastSyncTime on its ack

    public ReminderSync(Store store) { this.store = store; }

    /** The watch connected: mobile-sync-supported-ind until the first sync is done, then nothing
     *  (from then on the watch starts each sync itself). */
    public synchronized Out onConnected() { return store.lastSyncTime() > 0 ? null : mobileSyncSupportedInd(); }

    /** Tells the watch the phone can sync. */
    public static Out mobileSyncSupportedInd() {
        return new Out(ordered("msgId", MOBILE_SUPPORTED_IND, "support", true, "specVersion", SPEC_VERSION), "sync supported");
    }

    /** The phone's changes since the last sync, or null if there are none. */
    public synchronized Out mobileUpdateInd(long now) {
        // never 0 here: 0 asks for everything (the watch's full resync), and a push only sends changes,
        // or before the first sync it would send the watch back its own reminders
        List<JSONObject> items = store.changedSince(Math.max(1, store.lastSyncTime()));
        if (items.isEmpty()) return null;
        pushedSyncTime = now;
        return new Out(ordered("msgId", MOBILE_UPDATE_IND, "sync_time", now, "list", array(items), "specVersion", SPEC_VERSION), items.size() + " changed reminders");
    }

    /** A message from the watch: the replies, in order (maybe none). Throws on a message it can't read. */
    public synchronized List<Out> onMessage(String json, long now) throws JSONException {
        JSONObject in = new JSONObject(json);
        String id = in.optString("msgId", "");
        List<Out> out = new ArrayList<>();
        switch (id) {
            case SUPPORTED_REQ:
                out.add(new Out(ordered("msgId", SUPPORTED_RSP, "support", true, "reason", 0, "specVersion", SPEC_VERSION), "sync supported"));
                break;
            case SYNCTIME_REQ:
                out.add(new Out(ordered("msgId", SYNCTIME_RSP, "sync_time", store.lastSyncTime(), "specVersion", SPEC_VERSION), "last sync"));
                break;
            case LIST_REQ: {
                long since = in.optLong("sync_time", 0);
                List<JSONObject> echoed = applyAll(in.optJSONArray("list"));   // the watch's own changes, if it sends any
                List<JSONObject> items = new ArrayList<>(store.changedSince(since));
                for (JSONObject e : echoed) if (!containsUuid(items, e.optString("uuid"))) items.add(e);
                pendingSyncTime = now;
                out.add(new Out(items.isEmpty()
                    ? ordered("msgId", LIST_RSP, "sort", SORT, "prev_sort", 0, "sync_time", now, "hasUnsyncedItem", false, "specVersion", SPEC_VERSION)
                    : ordered("msgId", LIST_RSP, "sort", SORT, "prev_sort", 0, "sync_time", now, "hasUnsyncedItem", false, "list", array(items), "specVersion", SPEC_VERSION),
                    items.size() + " reminders since " + since));
                break;
            }
            case LIST_ACK:
                if (pendingSyncTime >= 0) { store.setLastSyncTime(pendingSyncTime); pendingSyncTime = -1; }
                store.clearTemps();
                break;
            case GEAR_UPDATE_IND: {
                List<JSONObject> accepted = applyAll(in.optJSONArray("list"));
                out.add(new Out(ordered("msgId", GEAR_UPDATE_ACK, "sync_time", now, "list", array(accepted), "specVersion", SPEC_VERSION),
                    accepted.size() + " reminders from the watch"));
                break;
            }
            case MOBILE_UPDATE_ACK:
                if (pushedSyncTime >= 0) { store.setLastSyncTime(pushedSyncTime); pushedSyncTime = -1; }
                break;
            case MOBILE_SUPPORTED_ACK:
                break;
            case GEAR_NOTIACTION_IND:                                   // dismiss/snooze on the watch: its alarm, nothing to keep
                out.add(new Out(ordered("msgId", GEAR_NOTIACTION_ACK, "specVersion", SPEC_VERSION), "alert action"));
                break;
            case IMAGE_REQ:                                             // no pictures are sent
                out.add(new Out(ordered("msgId", IMAGE_RSP, "specVersion", SPEC_VERSION), "no images"));
                break;
            case SPACE_REQ:                                             // local reminders only: no shared spaces
                out.add(new Out(ordered("msgId", SPACE_RSP, "specVersion", SPEC_VERSION), "no shared spaces"));
                break;
            default:
                throw new JSONException("unknown reminder message " + id);
        }
        return out;
    }

    /** Applies the watch's items; returns them as stored, with the phone's uuid and the watch's watch_uid. */
    private List<JSONObject> applyAll(JSONArray list) throws JSONException {
        List<JSONObject> done = new ArrayList<>();
        if (list == null) return done;
        for (int i = 0; i < list.length(); i++) {
            JSONObject it = list.getJSONObject(i);
            String uuid = it.optString("uuid", "");
            if (it.optBoolean("is_deleted", false)) {
                if (uuid.isEmpty()) continue;                          // Samsung ignores a delete without a uuid
                store.delete(uuid, it.optLong("modified_time", 0));
                done.add(new JSONObject().put("uuid", uuid).put("is_deleted", true).put("modified_time", it.optLong("modified_time", 0)));
                continue;
            }
            if (uuid.isEmpty() && it.has("temp_repeat_id")) {          // a resent new item: same uuid as before
                String known = store.uuidForTemp(it.getInt("temp_repeat_id"));
                if (known != null) it.put("uuid", known);
            }
            String stored = store.apply(it);
            if (stored == null) continue;
            if (it.has("temp_repeat_id")) store.rememberTemp(it.getInt("temp_repeat_id"), stored);
            JSONObject back = new JSONObject(it.toString()).put("uuid", stored);
            back.remove("temp_repeat_id");                             // not echoed (REMINDER-APP.md §3.6)
            done.add(back);
        }
        return done;
    }

    private static boolean containsUuid(List<JSONObject> l, String uuid) {
        for (JSONObject o : l) if (uuid.equals(o.optString("uuid"))) return true;
        return false;
    }
    /** A JSON object with its keys in this order (Samsung's order; desktop org.json doesn't keep it). */
    static String ordered(Object... kv) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < kv.length; i += 2) {
            if (i > 0) b.append(',');
            b.append(JSONObject.quote((String) kv[i])).append(':');
            Object v = kv[i + 1];                                       // Android's org.json has no valueToString
            b.append(v instanceof String ? JSONObject.quote((String) v) : String.valueOf(v));   // numbers, booleans, JSONArray
        }
        return b.append('}').toString();
    }
    private static JSONArray array(List<JSONObject> l) { JSONArray a = new JSONArray(); for (JSONObject o : l) a.put(o); return a; }
}
