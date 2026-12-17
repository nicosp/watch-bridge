import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.MusicTransferCodec;
import io.github.nicosp.watchbridge.services.MusicTransferCodec.Track;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class MusicTransferTests extends Checks {
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static Object fn(String p) { try { return MusicTransferCodec.filenames(p); } catch (Exception e) { return e; } }
    static boolean empty(String p) { Object o = fn(p); return o instanceof List && ((List<?>) o).isEmpty(); }

    @Test public void run() {
        System.out.println("Music transfer (/system/musictransfer, MUSIC-TRANSFER.md):");
        ok("msgIds (MessageId.java:5-20, MUSIC-TRANSFER.md:54-70)", MusicTransferCodec.CAPABILITY.equals("capability-feature-ind")
            && MusicTransferCodec.SETTING_IND.equals("musictransfer-setting-ind") && MusicTransferCodec.SETTING_REQ.equals("musictransfer-setting-req")
            && MusicTransferCodec.SETTING_RSP.equals("musictransfer-setting-rsp") && MusicTransferCodec.SPACE_REQ.equals("musictransfer-available-space-req")
            && MusicTransferCodec.SPACE_RSP.equals("musictransfer-available-space-rsp") && MusicTransferCodec.MANUAL_START_IND.equals("musictransfer-manual-start-ind")
            && MusicTransferCodec.MANUAL_START_RSP.equals("musictransfer-manual-start-rsp") && MusicTransferCodec.START_REQ.equals("musictransfer-start-req")
            && MusicTransferCodec.START_RSP.equals("musictransfer-start-rsp") && MusicTransferCodec.SEND_REQ.equals("musictransfer-send-req")
            && MusicTransferCodec.SEND_STOP_IND.equals("musictransfer-send-stop-ind") && MusicTransferCodec.CANCEL_REQ.equals("musictransfer-cancel-req")
            && MusicTransferCodec.LAUNCH_SETTING_REQ.equals("musictransfer-launch-setting-req"));

        // setting-ind / setting-rsp {auto:"on"|"off"} (MUSIC-TRANSFER.md:57,59,196)
        ok("setting-ind off exact (MUSIC-TRANSFER.md:196)", s(MusicTransferCodec.settingInd(false)).equals("{\"msgId\":\"musictransfer-setting-ind\",\"auto\":\"off\"}"));
        ok("setting-ind on exact", s(MusicTransferCodec.settingInd(true)).equals("{\"msgId\":\"musictransfer-setting-ind\",\"auto\":\"on\"}"));
        ok("setting-rsp off exact", s(MusicTransferCodec.settingRsp(false)).equals("{\"msgId\":\"musictransfer-setting-rsp\",\"auto\":\"off\"}"));
        ok("setting-rsp on exact", s(MusicTransferCodec.settingRsp(true)).equals("{\"msgId\":\"musictransfer-setting-rsp\",\"auto\":\"on\"}"));
        ok("available-space-req msgId only (MUSIC-TRANSFER.md:60)", s(MusicTransferCodec.spaceReq()).equals("{\"msgId\":\"musictransfer-available-space-req\"}"));

        // manual-start-ind {list:[Track]}; Track = {size, filename, title, albumid} (MUSIC-TRANSFER.md:62,75)
        Track t = new Track("/storage/emulated/0/Music/a.mp3", "Song A", 4194304L, 12L);
        ok("manual-start-ind one track exact (MUSIC-TRANSFER.md:75)", s(MusicTransferCodec.manualStartInd(Collections.singletonList(t)))
            .equals("{\"msgId\":\"musictransfer-manual-start-ind\",\"list\":[{\"size\":4194304,\"filename\":\"/storage/emulated/0/Music/a.mp3\",\"title\":\"Song A\",\"albumid\":12}]}"));
        ok("manual-start-ind empty list", s(MusicTransferCodec.manualStartInd(new ArrayList<Track>())).equals("{\"msgId\":\"musictransfer-manual-start-ind\",\"list\":[]}"));
        Track odd = new Track("/sdcard/Music/\"Q\" \\ back\nslash é中.m4a", "T\"i\ttle 🎵", Long.MAX_VALUE, -1L);
        Track noTitle = new Track("/sdcard/Music/b.ogg", null, 0L, 0L);
        JSONObject ms = j(MusicTransferCodec.manualStartInd(Arrays.asList(t, odd, noTitle)));
        JSONArray ml = ms == null ? null : ms.optJSONArray("list");
        ok("manual-start-ind parses, 3 tracks", ml != null && ml.length() == 3);
        JSONObject t0 = ml == null ? null : ml.optJSONObject(0);
        ok("Track has exactly size/filename/title/albumid", t0 != null && t0.length() == 4 && t0.has("size") && t0.has("filename") && t0.has("title") && t0.has("albumid"));
        ok("Track size/albumid are numbers", t0 != null && t0.opt("size") instanceof Number && t0.opt("albumid") instanceof Number);
        JSONObject t1 = ml == null ? null : ml.optJSONObject(1);
        ok("Track special chars round-trip, long size", t1 != null && odd.filename.equals(t1.optString("filename")) && odd.title.equals(t1.optString("title"))
            && t1.optLong("size") == Long.MAX_VALUE && t1.optLong("albumid") == -1L);
        JSONObject t2 = ml == null ? null : ml.optJSONObject(2);
        ok("Track null title -> \"\"", t2 != null && "".equals(t2.opt("title")));

        // start-rsp with nothing offered (MUSIC-TRANSFER.md:131-134, 202)
        ok("start-rsp disabled exact", s(MusicTransferCodec.startRspDisabled())
            .equals("{\"msgId\":\"musictransfer-start-rsp\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"playlist\":[],\"version\":2}"));
        JSONObject sr = j(MusicTransferCodec.startRspDisabled());
        ok("start-rsp: list/playlist arrays, version int 2", sr != null && sr.optJSONArray("list") != null && sr.optJSONArray("playlist") != null
            && sr.opt("version") instanceof Integer && sr.optInt("version") == 2);

        // auto-sync start-ind / start-rsp (MUSIC-TRANSFER.md A.3.3)
        List<MusicTransferCodec.Track> one = Arrays.asList(new MusicTransferCodec.Track("/storage/emulated/0/Music/a.mp3", "a", 7, 0));
        ok("start-ind enable exact", s(MusicTransferCodec.start(false, one)).equals("{\"msgId\":\"musictransfer-start-ind\",\"result\":\"success\",\"reason\":\"enable\","
            + "\"list\":[{\"size\":7,\"filename\":\"/storage/emulated/0/Music/a.mp3\",\"title\":\"a\",\"albumid\":0}],\"playlist\":[],\"version\":2}"));
        ok("start-rsp with no tracks = disable (nothing deleted)", s(MusicTransferCodec.start(true, new ArrayList<>())).equals(s(MusicTransferCodec.startRspDisabled())));
        ok("send-req wanted: success, retry, missing result", MusicTransferCodec.sendReqWanted("{\"result\":\"success\"}") && MusicTransferCodec.sendReqWanted("{\"result\":\"retry\"}")
            && MusicTransferCodec.sendReqWanted("{\"list\":[]}"));
        ok("send-req not wanted: disable, garbage", !MusicTransferCodec.sendReqWanted("{\"result\":\"disable\"}") && !MusicTransferCodec.sendReqWanted("nope"));

        // send-stop-ind {reason:"complete", success:"<n>" string, fail:0 int} (MUSIC-TRANSFER.md:68,164,199)
        ok("send-stop-ind exact (MUSIC-TRANSFER.md:199)", s(MusicTransferCodec.sendStopInd(5))
            .equals("{\"msgId\":\"musictransfer-send-stop-ind\",\"reason\":\"complete\",\"success\":\"5\",\"fail\":0}"));
        JSONObject ss = j(MusicTransferCodec.sendStopInd(0));
        ok("send-stop-ind: success string, fail int", ss != null && ss.opt("success") instanceof String && ss.opt("fail") instanceof Integer);

        // cancel-req {reason, success:"<n>", fail:"<n>"} strings (MUSIC-TRANSFER.md:69,96-98)
        ok("cancel-req user-cancel exact", s(MusicTransferCodec.cancelReq("user-cancel", 2, 1))
            .equals("{\"msgId\":\"musictransfer-cancel-req\",\"reason\":\"user-cancel\",\"success\":\"2\",\"fail\":\"1\"}"));
        JSONObject cr = j(MusicTransferCodec.cancelReq("sending-error", 0, 3));
        ok("cancel-req sending-error: success/fail strings", cr != null && "sending-error".equals(cr.opt("reason"))
            && "0".equals(cr.opt("success")) && "3".equals(cr.opt("fail")));

        // watch -> phone: manual-start-rsp / send-req list of Track (MUSIC-TRANSFER.md:63,67)
        Object f = fn("{\"msgId\":\"musictransfer-manual-start-rsp\",\"list\":[{\"size\":1,\"filename\":\"/sdcard/Music/a.mp3\",\"title\":\"A\",\"albumid\":3},"
            + "{\"size\":2,\"filename\":\"/sdcard/Music/b.mp3\",\"title\":\"B\",\"albumid\":4}],\"sendDelay\":100}");
        ok("filenames: manual-start-rsp duplicates", f instanceof List && f.equals(Arrays.asList("/sdcard/Music/a.mp3", "/sdcard/Music/b.mp3")));
        ok("filenames: send-req with extra fields", Arrays.asList("/x.m4a").equals(fn("{\"msgId\":\"musictransfer-send-req\",\"list\":[{\"filename\":\"/x.m4a\"}],"
            + "\"totalCount\":1,\"sendIndex\":0,\"uniqueId\":\"u\",\"result\":\"success\",\"failedCount\":0,\"exceedStorageLimit\":\"false\"}")));
        ok("filenames: empty list -> empty (send all, MUSIC-TRANSFER.md:119)", empty("{\"msgId\":\"musictransfer-manual-start-rsp\",\"list\":[]}"));
        ok("filenames: list missing -> empty", empty("{\"msgId\":\"musictransfer-manual-start-rsp\"}"));
        ok("filenames: list not an array -> empty", empty("{\"list\":\"nope\"}") && empty("{\"list\":{\"filename\":\"/a\"}}") && empty("{\"list\":null}"));
        ok("filenames: non-object entries skipped", Arrays.asList("/a").equals(fn("{\"list\":[5,\"s\",null,[1],{\"filename\":\"/a\"}]}")));
        ok("filenames: empty input -> empty", empty(""));
        ok("filenames: non-JSON -> empty", empty("musictransfer-manual-start-rsp"));
        ok("filenames: truncated -> empty", empty("{\"list\":[{\"filename\":\"/a"));
        ok("filenames: JSON array top level -> empty", empty("[{\"filename\":\"/a\"}]"));
        ok("filenames: null -> empty, no throw", empty(null));
        StringBuilder big = new StringBuilder("{\"list\":[");
        for (int i = 0; i < 20000; i++) { if (i > 0) big.append(','); big.append("{\"filename\":\"/sdcard/Music/").append(i).append(".mp3\"}"); }
        Object bf = fn(big.append("]}").toString());
        ok("filenames: 20000 entries", bf instanceof List && ((List<?>) bf).size() == 20000 && "/sdcard/Music/19999.mp3".equals(((List<?>) bf).get(19999)));

        // round trip: the watch echoes our Track list (filename = identity key, MUSIC-TRANSFER.md:79-81)
        String ind = s(MusicTransferCodec.manualStartInd(Arrays.asList(t, odd)));
        ok("round trip: manual-start-ind list -> filenames", Arrays.asList(t.filename, odd.filename).equals(fn(ind)));

    }
}
