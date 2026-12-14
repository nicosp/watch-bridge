import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.ContactsCodec;
import io.github.nicosp.watchbridge.services.ContactsCodec.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class ContactsTests extends Checks {
    @Test public void run() throws Exception {
        ok("dispatch order: initial before others", ContactsCodec.kind("Request_Initial_Sync_Contact").equals(ContactsCodec.INITIAL)
            && ContactsCodec.kind("Request_Resume_Sync_Contact crypt").equals(ContactsCodec.RESUME) && ContactsCodec.kind("{\"msgId\":\"contacts-getfeature-req\"}").equals(ContactsCodec.GET_FEATURE)
            && ContactsCodec.kind("nothing") == null);
        ok("dispatch: buddy list and its editor", ContactsCodec.GET_BUDDY.equals(ContactsCodec.kind("{\"msgId\":\"contacts-getbuddy-req\",\"requestId\":1}"))
            && ContactsCodec.LAUNCH_BUDDY.equals(ContactsCodec.kind("{\"msgId\":\"contacts-launchbuddy-req\"}")));
        ok("buddy list: withRawContact read as Samsung (string \"true\"; true too)", ContactsCodec.buddyWithRawContacts("{\"withRawContact\":\"true\"}")
            && ContactsCodec.buddyWithRawContacts("{\"withRawContact\":true}") && !ContactsCodec.buddyWithRawContacts("{\"withRawContact\":\"false\"}") && !ContactsCodec.buddyWithRawContacts("{}"));
        Buddies none = new Buddies();
        ok("buddy list: empty, a requestId that isn't a number becomes 0", new String(ContactsCodec.buddyRsp("x", none), StandardCharsets.UTF_8)
            .equals("{\"msgId\":\"contacts-getbuddy-rsp\",\"requestId\":0,\"buddyList\":[]}"));
        Buddies bud = new Buddies(); bud.contactIds.add(12L); bud.raws = new ArrayList<>();
        Raw br = new Raw(); br.id = 40; br.contactId = 12; br.displayName = "Ann"; br.favorite = true;
        br.data.add(new Data(40, "number").put("number", "+357 99").put("type", 2)); bud.raws.add(br);
        String bj = new String(ContactsCodec.buddyRsp("3", bud), StandardCharsets.UTF_8);
        org.json.JSONObject bo = new org.json.JSONObject(bj);
        ok("buddy list with raw contacts: the contacts file's raw contact layout", bo.getInt("requestId") == 3 && bo.getJSONArray("buddyList").getJSONObject(0).getLong("contact_id") == 12
            && bo.getJSONObject("rawContacts").getInt("number_of_raw_contacts") == 1
            && bo.getJSONObject("rawContacts").getJSONArray("raw_contact_list").getJSONObject(0).getJSONObject("raw_contact").getBoolean("is_favorite")
            && "+357 99".equals(bo.getJSONObject("rawContacts").getJSONArray("raw_contact_list").getJSONObject(0).getJSONArray("data_list").getJSONObject(0).getJSONObject("data").getString("number")));
        ok("launch buddy rsp", new String(ContactsCodec.launchBuddyRsp(), StandardCharsets.UTF_8).equals("{\"msgId\":\"contacts-launchbuddy-rsp\"}"));
        ok("crypt rule: 'crypt' or 'msgId'", ContactsCodec.cryptFlag("{\"msgId\":\"x\"}") && ContactsCodec.cryptFlag("Request_Initial_Sync_Contact_crypt") && !ContactsCodec.cryptFlag("Request_Initial_Sync_Contact"));
        byte[] key = new byte[32]; new Random(3).nextBytes(key);
        byte[] km = ContactsCodec.keyMessage(key);
        ok("key message = 'key :' + 32 raw bytes", km.length == 37 && new String(km, 0, 5, StandardCharsets.US_ASCII).equals("key :") && km[5] == key[0]);
        ok("getfeature-rsp", new String(ContactsCodec.featureRsp("7"), StandardCharsets.UTF_8).equals("{\"msgId\":\"contacts-getfeature-rsp\",\"requestId\":\"7\",\"version\":\"1.35\",\"feature\":[{\"supportLog\":false}],\"result\":\"success\"}"));

        Raw r = new Raw(); r.id = 11; r.contactId = 5; r.nameRawId = 11; r.favorite = true; r.displayName = "Ann Lee"; r.hasPhoto = true; r.imageRawId = 11L;
        r.data.add(new Data(11, "name").put("first", "Ann").put("last", "Lee").put("middle", null));
        Data n = new Data(11, "number").put("number", "+30 210 1234567").put("normalized_number", "+302101234567").put("type", 2); n.isDefault = true; r.data.add(n);
        String f = ContactsCodec.contactsFile(Collections.singletonList(r), null, Arrays.asList(4L), 1, "1:1");
        ok("contacts file: RAW key order, null dropped, delete, meta", f.equals("{\"insert\":{\"number_of_raw_contacts\":1,\"raw_contact_list\":[{\"raw_contact\":{\"id\":11,\"contact_id\":5,\"display_name_raw_contact_id\":11,\"image_raw_contact_id\":11,\"is_favorite\":true,\"display_name\":\"Ann Lee\",\"is_emergency\":false,\"has_photo\":true},"
            + "\"data_list\":[{\"raw_contact_id\":11,\"type\":\"name\",\"data\":{\"first\":\"Ann\",\"last\":\"Lee\"}},{\"raw_contact_id\":11,\"type\":\"number\",\"is_default\":true,\"data\":{\"number\":\"+30 210 1234567\",\"normalized_number\":\"+302101234567\",\"type\":2}}]}]},"
            + "\"delete\":{\"number_of_raw_contacts\":1,\"raw_contact_list\":[{\"raw_contact\":{\"id\":4}}]},\"meta_data\":{\"total_number_of_contacts\":1,\"file_index\":\"1:1\"}}"));
        ok("empty initial sync still has insert with 0", ContactsCodec.contactsFile(new ArrayList<>(), null, null, 0, "1:1").equals("{\"insert\":{\"number_of_raw_contacts\":0,\"raw_contact_list\":[]},\"meta_data\":{\"total_number_of_contacts\":0,\"file_index\":\"1:1\"}}"));
        ok("photo file", ContactsCodec.photoFile(Collections.singletonList(new Object[]{ 11L, 99L, 3, "QUJD" })).equals("{\"update\":{\"number_of_raw_contacts\":1,\"raw_contact_list\":[{\"data_list\":[{\"type\":\"photo\",\"raw_contact_id\":11,\"data_id\":\"99\",\"version\":\"3\",\"data\":{\"photo\":\"QUJD\"}}]}]},\"meta_data\":{\"total_number_of_contacts\":1,\"file_index\":\"1:1\"}}"));

        byte[] big = new byte[200]; Arrays.fill(big, (byte) 'x');
        String b64 = ContactsCodec.base64Default(big);
        ok("Base64.DEFAULT: 76-char lines + trailing newline", b64.endsWith("\n") && b64.split("\n")[0].length() == 76 && !b64.contains("\r"));
        String name = ContactsCodec.fileName("SAContactJSONFile", 1700000000000L, true);
        byte[] file = ContactsCodec.encodeFile(f, key, true, name);
        ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(file)); ZipEntry e = z.getNextEntry();
        byte[] inner = z.readAllBytes();
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        String back = new String(c.doFinal(Base64.getMimeDecoder().decode(new String(inner, StandardCharsets.US_ASCII).trim())), StandardCharsets.UTF_8);
        ok("zip with one .dat entry; Base64(AES-CBC zero IV) decrypts back", name.equals("SAContactJSONFile1700000000000.zip") && e.getName().equals("SAContactJSONFile1700000000000.dat") && back.equals(f) && z.getNextEntry() == null);
        ok("crypt off: plain .dat", ContactsCodec.fileName("SAContactJSONFile", 5, false).endsWith(".dat") && new String(ContactsCodec.encodeFile(f, key, false, "x.dat"), StandardCharsets.UTF_8).equals(f));
        List<List<Map<String, String>>> add = ContactsCodec.parseAdd("{\"msgId\":\"contacts-addcontacts-req\",\"requestId\":\"r\",\"rawContacts\":{\"raw_contact_list\":[{\"data_list\":[{\"data\":{\"first\":\"A\",\"last\":\"C\"}},{\"data\":{\"type\":2,\"number\":\"+30\"}}]}]}}");
        ok("addcontacts parsed", add.size() == 1 && add.get(0).get(0).get("first").equals("A") && add.get(0).get(1).get("number").equals("+30") && add.get(0).get(1).get("type").equals("2"));
        ok("requestId kept as string", "12".equals(ContactsCodec.requestId("{\"requestId\":12}")) && ContactsCodec.requestId("{}") == null);
        // ---- call logs
        LogRow lr = new LogRow(); lr.id = 7; lr.date = 1700000000000L; lr.duration = 65; lr.type = 3; lr.number = "+30210"; lr.name = null; lr.presentation = 1; lr.isNew = 1;
        ok("log row: strings, end time, logtype 100, null name dropped", ContactsCodec.logRow(lr).equals(
            "{\"_id\":\"7\",\"date\":\"1700000065000\",\"type\":\"3\",\"number\":\"+30210\",\"duration\":\"65\",\"logtype\":\"100\",\"is_emergency\":\"0\",\"presentation\":\"1\",\"new\":\"1\"}"));
        ok("logs file: insert + delete + meta", ContactsCodec.logsFile(Collections.singletonList(lr), null, Arrays.asList(3L), 1).equals(
            "{\"insert\":{\"table\":\"logs\",\"rows\":[" + ContactsCodec.logRow(lr) + "]},\"delete\":{\"table\":\"logs\",\"rows\":[{\"_id\":\"3\"}]},\"meta_data\":{\"total_number_of_contacts\":1,\"file_index\":\"1:1\"}}"));
        ok("REQUEST file", ContactsCodec.logsRequestFile(Collections.singletonList(lr)).startsWith("{\"REQUEST\":{\"table\":\"logs\",\"rows\":[{\"_id\":\"7\""));
        ok("all ids response, trailing comma", new String(ContactsCodec.logIdsRsp(Arrays.asList(5L, 9L)), StandardCharsets.UTF_8).equals("Response_get_all_log_ids:5,9,")
            && new String(ContactsCodec.logIdsRsp(new ArrayList<>()), StandardCharsets.UTF_8).equals("Response_get_all_log_ids:"));
        ok("record ids parsed", ContactsCodec.logRecordIds("Request_get_log_records_for_ids:5,9").equals(Arrays.asList(5L, 9L)));
        ok("callMaxCount from the feature string", ContactsCodec.callMaxCount("{\"feature\":\"[{\\\"callMaxCount\\\":120},{\\\"msgMaxCount\\\":5}]\"}") == 120 && ContactsCodec.callMaxCount("{}") == 500);
        Map<String, List<Map<String, String>>> up = ContactsCodec.parseLogUpload("{\"delete\":{\"rows\":[{\"_id\":\"x\"}],\"table\":\"logs\"},\"insert\":{\"rows\":[{\"date\":\"1\",\"type\":\"2\",\"number\":\"+1\",\"duration\":\"3\",\"presentation\":\"1\"}],\"table\":\"logs\"}}");
        ok("watch upload parsed", up.get("delete").get(0).get("_id").equals("x") && up.get("insert").get(0).get("number").equals("+1"));
                { List<Object[]> ph = new ArrayList<>(); ph.add(new Object[]{ 7L, 70L, 3, "QUJD" });
          String with = ContactsCodec.photoFile(ph), without = ContactsCodec.photoFile(ph, false);
          ok("photo rows: data_id/version by default, without them for Gear S below 4.0",
             with.contains("\"data_id\":\"70\",\"version\":\"3\"") && !without.contains("data_id") && !without.contains("\"version\"")
             && without.contains("\"raw_contact_id\":7,\"data\":{\"photo\":\"QUJD\"}")); }
    }
}
