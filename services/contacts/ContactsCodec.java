package io.github.nicosp.watchbridge.services;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Contacts (/system/b2contacts, ch 109) as SAContactB2ContactProviderImpl (spec: services/contacts/
 * CONTACTS.md). The socket carries JSON {"msgId",...} and bare tokens; bulk data goes as files over
 * SAFT: Base64(AES-256/CBC/PKCS5, IV = 0) and zipped, when the watch's last message contained
 * "crypt" or "msgId"; otherwise plain .dat. The AES key goes first, secureSend "key :" + 32 bytes.
 */
public final class ContactsCodec {
    public static final String PROVIDER_VERSION = "1.35";
    public static final String INITIAL = "Request_Initial_Sync_Contact", INITIAL_RSP = "Response_Initial_Sync_Contact",
        RESUME = "Request_Resume_Sync_Contact", RESUME_RSP = "Response_Resume_Sync_Contact", INITIAL_REQUIRED = "Response_Initial_Sync_Required_Contact",
        RESET = "Request_Reset_Data", KEY_REQ = "Request_Encryption_Key", LOGS_INITIAL = "Initial_Sync_Logs", LOGS_INITIAL_RSP = "Response_Initial_Sync_Logs",
        LOG_IDS = "Request_get_all_log_ids", LOG_IDS_RSP = "Response_get_all_log_ids:", LOG_RECORDS = "Request_get_log_records_for_ids",
        GET_FEATURE = "contacts-getfeature-req", GET_PHOTO = "contacts-getphoto-req", GET_PROFILE_PHOTO = "contacts-getmyprofilephoto-req",
        ADD = "contacts-addcontacts-req", CREATE = "contacts-createcontact-req", MSG_LOGS = "contacts-getmessagelogssetting-req",
        LOGS_ACTIVATE = "logs-activatesync-req", MARK_READ = "calllog-markasread-req", EMERGENCY = "Request_Sync_Emergency_Contact",
        LAUNCH_LOG = "calllog-launchapplication-req",
        GET_BUDDY = "contacts-getbuddy-req", LAUNCH_BUDDY = "contacts-launchbuddy-req", BUDDY_RSP = "contacts-getbuddy-rsp", LAUNCH_BUDDY_RSP = "contacts-launchbuddy-rsp";
    /** Samsung's buddy list holds at most this many contacts (BuddyUpdateReceiver: 11 positions). */
    public static final int BUDDY_MAX = 11;
    /** Samsung's dispatch order (Impl†:475-1091), first substring match wins (legacy fetch paths left out). */
    static final String[] ORDER = { INITIAL, LOGS_INITIAL, RESET, LOG_IDS, LOG_RECORDS, RESUME, MARK_READ, EMERGENCY, KEY_REQ, LAUNCH_LOG,
        CREATE, GET_PHOTO, GET_PROFILE_PHOTO, GET_FEATURE, GET_BUDDY, LAUNCH_BUDDY, MSG_LOGS, ADD, LOGS_ACTIVATE };
    public static final int CHUNK = 1001, PHOTO_BATCH = 200;
    private ContactsCodec() {}

    public static String kind(String s) { for (String k : ORDER) if (s.contains(k)) return k; return null; }
    /** §1.2: files after this message are encrypted + zipped iff it contained "crypt" or "msgId". */
    public static boolean cryptFlag(String s) { return s.contains("crypt") || s.contains("msgId"); }

    public static byte[] keyMessage(byte[] key) {
        byte[] p = "key :".getBytes(StandardCharsets.US_ASCII), b = new byte[p.length + key.length];
        System.arraycopy(p, 0, b, 0, p.length); System.arraycopy(key, 0, b, p.length, key.length); return b;
    }
    public static byte[] bare(String token) { return token.getBytes(StandardCharsets.UTF_8); }
    public static byte[] featureRsp(String requestId) {
        return u("{\"msgId\":\"contacts-getfeature-rsp\",\"requestId\":" + q(requestId) + ",\"version\":\"" + PROVIDER_VERSION + "\",\"feature\":[{\"supportLog\":false}],\"result\":\"success\"}");
    }
    public static byte[] rsp(String msgId, String requestId, String result) {
        return u("{\"msgId\":\"" + msgId + "\",\"requestId\":" + q(requestId) + ",\"result\":\"" + result + "\"}");
    }
    public static byte[] photoRsp(long contactId, String requestId, boolean ok) {
        return u("{\"msgId\":\"contacts-getphoto-rsp\",\"contactId\":" + contactId + ",\"requestId\":" + q(requestId) + ",\"result\":\"" + (ok ? "success" : "failure") + "\"}");
    }

    // ------------------------------------------------------------------ buddy list
    /** The watch's favourites ("buddies", CONTACTS.md §2.10): contact ids in order, and their raw contacts when asked for. */
    public static final class Buddies {
        public final List<Long> contactIds = new ArrayList<>();
        /** The buddies' raw contacts (only when the watch asked withRawContact); null = none. */
        public List<Raw> raws;
    }
    /** contacts-getbuddy-req asks for the raw contacts too ("withRawContact":"true"). */
    public static boolean buddyWithRawContacts(String json) {
        try { return "true".equals(String.valueOf(new JSONObject(json).opt("withRawContact"))); } catch (Exception e) { return false; }
    }
    /** contacts-getbuddy-rsp (Samsung's BuddyDataChange; sent secure): requestId as a number (0 for a change
     *  the phone pushes), buddyList [{contact_id}], and rawContacts {number_of_raw_contacts, raw_contact_list}
     *  when b.raws is set. */
    public static byte[] buddyRsp(String requestId, Buddies b) {
        long rid; try { rid = requestId == null ? 0 : Long.parseLong(requestId.trim()); } catch (NumberFormatException e) { rid = 0; }
        StringBuilder s = new StringBuilder("{\"msgId\":\"" + BUDDY_RSP + "\",\"requestId\":").append(rid).append(",\"buddyList\":[");
        for (int i = 0; i < b.contactIds.size(); i++) { if (i > 0) s.append(','); s.append("{\"contact_id\":").append(b.contactIds.get(i)).append('}'); }
        s.append(']');
        if (b.raws != null) s.append(",\"rawContacts\":{").append(section("x", b.raws).substring("\"x\":{".length()));
        return u(s.append('}').toString());
    }
    public static byte[] launchBuddyRsp() { return u("{\"msgId\":\"" + LAUNCH_BUDDY_RSP + "\"}"); }

    // ------------------------------------------------------------------ file content
    /** One data row: type name/number/email/organization (+ photo for photo files). */
    public static final class Data {
        public final long rawId; public final String type; public Boolean isDefault; public final Map<String, Object> f = new LinkedHashMap<>();
        public Data(long rawId, String type) { this.rawId = rawId; this.type = type; }
        public Data put(String k, Object v) { if (v != null) f.put(k, v); return this; }   // org.json drops null values
    }
    /** One raw contact (RawContactRowModel). */
    public static final class Raw {
        public long id, contactId, nameRawId = -1; public Long imageRawId; public boolean favorite, hasPhoto; public String displayName;
        public final List<Data> data = new ArrayList<>();
    }
    static String raw(Raw r) {
        StringBuilder b = new StringBuilder("{\"raw_contact\":{\"id\":").append(r.id).append(",\"contact_id\":").append(r.contactId)
            .append(",\"display_name_raw_contact_id\":").append(r.nameRawId >= 0 ? r.nameRawId : r.id);
        if (r.imageRawId != null) b.append(",\"image_raw_contact_id\":").append(r.imageRawId);
        b.append(",\"is_favorite\":").append(r.favorite);
        if (r.displayName != null) b.append(",\"display_name\":").append(q(r.displayName));
        b.append(",\"is_emergency\":false,\"has_photo\":").append(r.hasPhoto).append("},\"data_list\":[");
        for (int i = 0; i < r.data.size(); i++) { if (i > 0) b.append(','); b.append(data(r.data.get(i))); }
        return b.append("]}").toString();
    }
    static String data(Data d) {
        StringBuilder b = new StringBuilder("{\"raw_contact_id\":").append(d.rawId).append(",\"type\":").append(q(d.type));
        if (d.isDefault != null) b.append(",\"is_default\":").append(d.isDefault);
        b.append(",\"data\":{"); int i = 0;
        for (Map.Entry<String, Object> e : d.f.entrySet()) { if (i++ > 0) b.append(','); b.append(q(e.getKey())).append(':').append(e.getValue() instanceof String ? q((String) e.getValue()) : String.valueOf(e.getValue())); }
        return b.append("}}").toString();
    }
    /** A contacts file: insert/update/delete (any subset, in that order) + meta_data. */
    public static String contactsFile(List<Raw> insert, List<Raw> update, List<Long> delete, int total, String fileIndex) {
        StringBuilder b = new StringBuilder("{"); boolean first = true;
        if (insert != null) { b.append(section("insert", insert)); first = false; }
        if (update != null && !update.isEmpty()) { if (!first) b.append(','); b.append(section("update", update)); first = false; }
        if (delete != null && !delete.isEmpty()) {
            if (!first) b.append(','); b.append("\"delete\":{\"number_of_raw_contacts\":").append(delete.size()).append(",\"raw_contact_list\":[");
            for (int i = 0; i < delete.size(); i++) { if (i > 0) b.append(','); b.append("{\"raw_contact\":{\"id\":").append(delete.get(i)).append("}}"); }
            b.append("]}"); first = false;
        }
        if (!first) b.append(',');
        return b.append("\"meta_data\":{\"total_number_of_contacts\":").append(total).append(",\"file_index\":\"").append(fileIndex).append("\"}}").toString();
    }
    private static String section(String k, List<Raw> l) {
        StringBuilder b = new StringBuilder("\"" + k + "\":{\"number_of_raw_contacts\":").append(l.size()).append(",\"raw_contact_list\":[");
        for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); b.append(raw(l.get(i))); }
        return b.append("]}").toString();
    }
    /** Photo file: update entries with only a photo data row (no raw_contact key). photos = {rawId, dataId, version, base64}. */
    public static String photoFile(List<Object[]> photos) { return photoFile(photos, true); }
    /** withIds = false for Gear S watches below platform 4.0: no data_id / version in photo rows
     *  (Gear S plugin SAContactB2Utils.isSupportCacheDB, SAContactB2PhotoGenerator). */
    public static String photoFile(List<Object[]> photos, boolean withIds) {
        StringBuilder b = new StringBuilder("{\"update\":{\"number_of_raw_contacts\":").append(photos.size()).append(",\"raw_contact_list\":[");
        for (int i = 0; i < photos.size(); i++) { Object[] p = photos.get(i); if (i > 0) b.append(',');
            b.append("{\"data_list\":[{\"type\":\"photo\",\"raw_contact_id\":").append(p[0]);
            if (withIds) b.append(",\"data_id\":\"").append(p[1]).append("\",\"version\":\"").append(p[2]).append('"');
            b.append(",\"data\":{\"photo\":").append(q((String) p[3])).append("}}]}"); }
        return b.append("]},\"meta_data\":{\"total_number_of_contacts\":1,\"file_index\":\"1:1\"}}").toString();
    }
    /** High-resolution photo reply file (no meta_data). */
    public static String hdPhotoFile(long rawId, String base64, int size) {
        return "{\"update\":{\"number_of_raw_contacts\":1,\"raw_contact_list\":[{\"data_list\":[{\"type\":\"photo\",\"raw_contact_id\":" + rawId
            + ",\"data\":{\"photo\":" + q(base64) + ",\"size\":" + size + "}}]}]}}";
    }

    /** Android Base64.DEFAULT: 76-char lines and a trailing newline. */
    public static String base64Default(byte[] b) { return Base64.getMimeEncoder(76, new byte[]{ '\n' }).encodeToString(b) + "\n"; }
    /** File bytes: Base64(AES/CBC/PKCS5, zero IV) when crypt, zipped (entry .dat) when crypt; else raw UTF-8. */
    public static byte[] encodeFile(String json, byte[] key, boolean crypt, String zipName) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (!crypt) return body;
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        byte[] enc = base64Default(c.doFinal(body)).getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) { z.putNextEntry(new ZipEntry(zipName.replace(".zip", ".dat"))); z.write(enc); z.closeEntry(); }
        return o.toByteArray();
    }
    /** SAContactJSONFile<ms>.zip / .dat */
    public static String fileName(String prefix, long ms, boolean crypt) { return prefix + ms + (crypt ? ".zip" : ".dat"); }

    // ------------------------------------------------------------------ call logs (§2.9, non-Samsung row)
    /** One CallLog.Calls row. date = start ms, duration in s. */
    public static final class LogRow {
        public long id, date, duration; public int type, presentation, isNew; public String number, name; public boolean emergency;
    }
    /** SAContactB2LogRowModel non-Samsung form: all values strings, logtype "100", date = start + duration*1000. */
    public static String logRow(LogRow r) {
        StringBuilder b = new StringBuilder("{\"_id\":\"").append(r.id).append("\",\"date\":\"").append(r.date + r.duration * 1000).append("\",\"type\":\"").append(r.type).append('"');
        if (r.number != null) b.append(",\"number\":").append(q(r.number));
        if (r.name != null) b.append(",\"name\":").append(q(r.name));
        return b.append(",\"duration\":\"").append(r.duration).append("\",\"logtype\":\"100\",\"is_emergency\":\"").append(r.emergency ? 1 : 0)
            .append("\",\"presentation\":\"").append(r.presentation).append("\",\"new\":\"").append(r.isNew).append("\"}").toString();
    }
    private static String logTable(List<LogRow> rows) {
        StringBuilder b = new StringBuilder("{\"table\":\"logs\",\"rows\":[");
        for (int i = 0; i < rows.size(); i++) { if (i > 0) b.append(','); b.append(logRow(rows.get(i))); }
        return b.append("]}").toString();
    }
    /** SALogsJSONFile: insert / update / delete (any subset) + meta_data. */
    public static String logsFile(List<LogRow> insert, List<LogRow> update, List<Long> delete, int total) {
        StringBuilder b = new StringBuilder("{");
        if (insert != null) b.append("\"insert\":").append(logTable(insert)).append(',');
        if (update != null && !update.isEmpty()) b.append("\"update\":").append(logTable(update)).append(',');
        if (delete != null && !delete.isEmpty()) {
            b.append("\"delete\":{\"table\":\"logs\",\"rows\":[");
            for (int i = 0; i < delete.size(); i++) { if (i > 0) b.append(','); b.append("{\"_id\":\"").append(delete.get(i)).append("\"}"); }
            b.append("]},");
        }
        return b.append("\"meta_data\":{\"total_number_of_contacts\":").append(total).append(",\"file_index\":\"1:1\"}}").toString();
    }
    /** Reply to Request_get_log_records_for_ids: top-level "REQUEST" (LogsModelLoader:687-693). */
    public static String logsRequestFile(List<LogRow> rows) {
        return "{\"REQUEST\":" + logTable(rows) + ",\"meta_data\":{\"total_number_of_contacts\":1,\"file_index\":\"1:1\"}}";
    }
    /** "Response_get_all_log_ids:" + "id," for each (trailing comma). */
    public static byte[] logIdsRsp(List<Long> ids) {
        StringBuilder b = new StringBuilder(LOG_IDS_RSP); for (long id : ids) b.append(id).append(',');
        return bare(b.toString());
    }
    /** "Request_get_log_records_for_ids:<id>,<id>" -> ids. */
    public static List<Long> logRecordIds(String s) {
        List<Long> out = new ArrayList<>(); int i = s.indexOf(':'); if (i < 0) return out;
        for (String t : s.substring(i + 1).split(",")) try { out.add(Long.parseLong(t.trim())); } catch (NumberFormatException ignored) {}
        return out;
    }
    /** callMaxCount from contacts-getfeature-req ("feature" is a string holding a JSON array); default 500. */
    public static int callMaxCount(String json) {
        try { String f = new JSONObject(json).optString("feature", null); if (f == null) return 500;
              JSONArray a = new JSONArray(f);
              for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null && o.has("callMaxCount")) return o.getInt("callMaxCount"); } }
        catch (Exception ignored) {}
        return 500;
    }
    /** A call-log file uploaded by the watch (plain JSON): kind -> rows as string maps. */
    public static Map<String, List<Map<String, String>>> parseLogUpload(String json) {
        Map<String, List<Map<String, String>>> out = new LinkedHashMap<>();
        try {
            JSONObject o = new JSONObject(json);
            for (String k : new String[]{ "insert", "update", "delete" }) {
                JSONObject t = o.optJSONObject(k); if (t == null) continue;
                JSONArray rows = t.optJSONArray("rows"); List<Map<String, String>> l = new ArrayList<>();
                if (rows != null) for (int i = 0; i < rows.length(); i++) { JSONObject r = rows.getJSONObject(i); Map<String, String> m = new LinkedHashMap<>();
                    for (Iterator<String> it = r.keys(); it.hasNext(); ) { String c = it.next(); m.put(c, String.valueOf(r.get(c))); } l.add(m); }
                out.put(k, l);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** contacts-addcontacts-req: [{first,middle,last}, {type,number}...] per contact. */
    public static List<List<Map<String, String>>> parseAdd(String json) {
        List<List<Map<String, String>>> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json), rc = o.optJSONObject("rawContacts");
            JSONArray l = rc == null ? null : rc.optJSONArray("raw_contact_list");
            if (l != null) for (int i = 0; i < l.length(); i++) {
                List<Map<String, String>> one = new ArrayList<>();
                JSONArray dl = l.getJSONObject(i).optJSONArray("data_list");
                if (dl != null) for (int j = 0; j < dl.length(); j++) {
                    JSONObject d = dl.getJSONObject(j).optJSONObject("data"); if (d == null) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    for (Iterator<String> it = d.keys(); it.hasNext(); ) { String k = it.next(); m.put(k, String.valueOf(d.get(k))); }
                    one.add(m);
                }
                out.add(one);
            }
        } catch (Exception ignored) {}
        return out;
    }
    /** requestId as a string (Samsung echoes it as a string); null if missing. */
    public static String requestId(String json) {
        try { JSONObject o = new JSONObject(json); return o.has("requestId") ? String.valueOf(o.get("requestId")) : null; } catch (Exception e) { return null; }
    }
    static String q(String s) { return AlarmCodec.quote(s == null ? "" : s); }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
