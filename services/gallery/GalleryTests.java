import io.github.nicosp.watchbridge.services.GalleryCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** GalleryCodec against services/gallery/GALLERY.md (§1 framing, §1b catalogue, §4 minimum set). */
public class GalleryTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static org.json.JSONObject j(byte[] b) { try { return new org.json.JSONObject(s(b)); } catch (Exception e) { return null; } }
    static boolean noThrow(Runnable r) { try { r.run(); return true; } catch (Throwable t) { System.out.println("    threw " + t); return false; } }
    static List<GalleryCodec.Item> items(Object... fs) { List<GalleryCodec.Item> l = new ArrayList<>(); for (int i = 0; i < fs.length; i += 2) l.add(new GalleryCodec.Item((String) fs[i], (Long) fs[i + 1])); return l; }

    public static void main(String[] a) throws Exception {
        System.out.println("Gallery msgIds (GALLERY.md §1b, JM:7-31):");
        ok("receiver ids", GalleryCodec.CNT.equals("sacamera-transfer-cnt") && GalleryCodec.CNT_ACK.equals("sacamera-transfer-cnt-ack")
            && GalleryCodec.DONE.equals("sacamera-transfer-done") && GalleryCodec.START_REQ_CAM.equals("sacamera-start-req")
            && GalleryCodec.CMD_REQ.equals("gallerytransfer-cmd-req") && GalleryCodec.CMD_RES.equals("gallerytransfer-cmd-res")
            && GalleryCodec.GEAR_MANUAL_IND.equals("gallerytransfer-gear-manual-start-ind") && GalleryCodec.GEAR_MANUAL_RSP.equals("gallerytransfer-gear-manual-start-rsp"));
        ok("transfer ids (start/send)", GalleryCodec.START_IND.equals("gallerytransfer-start-ind") && GalleryCodec.START_REQ.equals("gallerytransfer-start-req")
            && GalleryCodec.START_RSP.equals("gallerytransfer-start-rsp") && GalleryCodec.SEND_REQ.equals("gallerytransfer-send-req")
            && GalleryCodec.MANUAL_START_IND.equals("gallerytransfer-manual-start-ind") && GalleryCodec.MANUAL_START_RSP.equals("gallerytransfer-manual-start-rsp")
            && GalleryCodec.SEND_START_IND.equals("gallerytransfer-send-start-ind") && GalleryCodec.FACE_DATA.equals("gallerytransfer-send-face-data"));
        ok("transfer ids (stop/end/cancel)", GalleryCodec.SEND_STOP_IND.equals("gallerytransfer-send-stop-ind") && GalleryCodec.END_IND.equals("gallerytransfer-end-ind")
            && GalleryCodec.MANUAL_END_IND.equals("gallerytransfer-manual-end-ind") && GalleryCodec.END_RSP.equals("gallerytransfer-end-rsp")
            && GalleryCodec.MANUAL_END_RSP.equals("gallerytransfer-manual-end-rsp") && GalleryCodec.CANCEL_REQ.equals("gallerytransfer-cancel-req"));
        ok("cmd-req key open-dialog-send-media", GalleryCodec.OPEN_SEND_KEY.equals("open-dialog-send-media"));

        System.out.println("Phone -> watch messages:");
        ok("cnt-ack exact (§4 rx step 2)", s(GalleryCodec.cntAck(12)).equals("{\"msgId\":\"sacamera-transfer-cnt-ack\",\"tID\":12}"));
        ok("cnt-ack tID -1 omitted (IMPL:28-29)", s(GalleryCodec.cntAck(-1)).equals("{\"msgId\":\"sacamera-transfer-cnt-ack\"}"));
        ok("cnt-ack tID 0 and 999 kept", s(GalleryCodec.cntAck(0)).contains("\"tID\":0") && s(GalleryCodec.cntAck(999)).contains("\"tID\":999"));
        ok("cmd-res echoes tID + key", s(GalleryCodec.cmdRes(5, "open-dialog-send-media")).equals("{\"msgId\":\"gallerytransfer-cmd-res\",\"tID\":5,\"key\":\"open-dialog-send-media\"}"));
        ok("cmd-res for any key, no tID", s(GalleryCodec.cmdRes(-1, "other")).equals("{\"msgId\":\"gallerytransfer-cmd-res\",\"key\":\"other\"}"));
        ok("cmd-res null key -> \"\"", s(GalleryCodec.cmdRes(1, null)).equals("{\"msgId\":\"gallerytransfer-cmd-res\",\"tID\":1,\"key\":\"\"}"));
        String weird = "k\"e\\y\né中😀\u0001/";
        ok("cmd-res odd key echoed intact (valid JSON)", j(GalleryCodec.cmdRes(2, weird)) != null && weird.equals(j(GalleryCodec.cmdRes(2, weird)).optString("key")));
        ok("gear-manual-start-rsp 'nothing duplicated' exact (§4 rx step 5)",
            s(GalleryCodec.gearManualRsp(Collections.emptyList())).equals("{\"msgId\":\"gallerytransfer-gear-manual-start-rsp\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"version\":3}"));
        org.json.JSONObject gm = j(GalleryCodec.gearManualRsp(items("a.jpg", 3L)));
        ok("gear-manual-start-rsp with entries: reason enable, list, no tID", gm != null && "enable".equals(gm.optString("reason")) && "success".equals(gm.optString("result"))
            && gm.getJSONArray("list").length() == 1 && "a.jpg".equals(gm.getJSONArray("list").getJSONObject(0).getString("filename"))
            && gm.getJSONArray("list").getJSONObject(0).getLong("size") == 3 && !gm.has("tID") && gm.getInt("version") == 3);
        ok("start-rsp disabled exact (§1b: result=reason=disable, no images)",
            s(GalleryCodec.startRspDisabled(7)).equals("{\"msgId\":\"gallerytransfer-start-rsp\",\"tID\":7,\"result\":\"disable\",\"reason\":\"disable\",\"list\":[],\"version\":3}"));
        ok("start-rsp disabled without tID", !s(GalleryCodec.startRspDisabled(-1)).contains("tID"));
        ok("send-start-ind exact", s(GalleryCodec.sendStartInd(3)).equals("{\"msgId\":\"gallerytransfer-send-start-ind\",\"tID\":3}"));
        ok("manual-start-ind two items, no tID (§1b)", s(GalleryCodec.manualStartInd(items("/s/DCIM/a.jpg", 10L, "/s/DCIM/b.png", 20L)))
            .equals("{\"msgId\":\"gallerytransfer-manual-start-ind\",\"result\":\"success\",\"reason\":\"enable\",\"list\":[{\"size\":10,\"filename\":\"/s/DCIM/a.jpg\"},{\"size\":20,\"filename\":\"/s/DCIM/b.png\"}],\"version\":3}"));
        ok("manual-start-ind empty -> reason disable", s(GalleryCodec.manualStartInd(Collections.emptyList()))
            .equals("{\"msgId\":\"gallerytransfer-manual-start-ind\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"version\":3}"));
        org.json.JSONObject fd = j(GalleryCodec.faceDataEmpty(9, "/s/IMG_1_123.jpg"));
        ok("face-data: orientation/width/height/count are strings, list array (§1b, §2.3)", fd != null && fd.get("orientation") instanceof String && fd.get("width") instanceof String
            && fd.get("height") instanceof String && "0".equals(fd.get("count")) && fd.getJSONArray("list").length() == 0 && fd.getInt("tID") == 9);
        ok("face-data without tID", !s(GalleryCodec.faceDataEmpty(-1, "/x")).contains("tID"));
        ok("send-stop-ind cancel exact", s(GalleryCodec.sendStopInd(4, false)).equals("{\"msgId\":\"gallerytransfer-send-stop-ind\",\"tID\":4,\"reason\":\"cancel\"}"));
        ok("send-stop-ind complete", "complete".equals(j(GalleryCodec.sendStopInd(-1, true)).optString("reason")));
        ok("manual-end-ind exact (tID, count)", s(GalleryCodec.manualEndInd(4, 3)).equals("{\"msgId\":\"gallerytransfer-manual-end-ind\",\"tID\":4,\"count\":3}"));
        ok("manual-end-ind count 0, no tID", s(GalleryCodec.manualEndInd(-1, 0)).equals("{\"msgId\":\"gallerytransfer-manual-end-ind\",\"count\":0}"));
        ok("every builder is valid UTF-8 JSON with msgId", j(GalleryCodec.cntAck(1)) != null && j(GalleryCodec.startRspDisabled(1)) != null
            && j(GalleryCodec.sendStartInd(1)) != null && j(GalleryCodec.manualEndInd(1, 1)) != null && j(GalleryCodec.sendStopInd(1, true)).has("msgId"));

        System.out.println("Round trips (filename = phone _data path, opaque key the watch echoes):");
        String uni = "/storage/emulated/0/DCIM/Αθήνα \"quoted\" \\back\\ 日本 📷\ttab.jpg";
        List<GalleryCodec.Item> in = items(uni, 5_000_000_000L, "/s/plain.jpg", 0L, "", 1L);
        List<GalleryCodec.Item> back = GalleryCodec.parseList(s(GalleryCodec.manualStartInd(in)));
        ok("manual-start-ind -> parseList: count", back.size() == 3);
        ok("unicode/emoji/quotes/backslash/tab filename intact", back.size() == 3 && back.get(0).filename.equals(uni));
        ok("size > 2^31 intact (long)", back.size() == 3 && back.get(0).size == 5_000_000_000L);
        ok("empty filename and size 0 intact", back.size() == 3 && back.get(1).size == 0 && back.get(2).filename.equals(""));
        List<GalleryCodec.Item> big = new ArrayList<>(); for (int i = 0; i < 500; i++) big.add(new GalleryCodec.Item("/s/DCIM/IMG_" + i + ".jpg", i));
        List<GalleryCodec.Item> bigBack = GalleryCodec.parseList(s(GalleryCodec.gearManualRsp(big)));
        ok("500-item list round trip, order kept", bigBack.size() == 500 && bigBack.get(499).filename.equals("/s/DCIM/IMG_499.jpg") && bigBack.get(499).size == 499);
        ok("tidOf(cntAck(42)) == 42", GalleryCodec.tidOf(s(GalleryCodec.cntAck(42))) == 42);
        ok("tidOf(no tID) == -1", GalleryCodec.tidOf(s(GalleryCodec.cntAck(-1))) == -1);

        System.out.println("Parsing watch messages (AutoSyncListMsg.fromJSON, IMPL:289-301):");
        List<GalleryCodec.Item> l = GalleryCodec.parseList("{\"msgId\":\"gallerytransfer-manual-start-rsp\",\"result\":\"success\",\"list\":[{\"filename\":\"/s/a.jpg\",\"size\":9},{\"size\":7,\"filename\":\"/s/b.jpg\"}]}");
        ok("manual-start-rsp list parsed (key order irrelevant)", l.size() == 2 && l.get(0).filename.equals("/s/a.jpg") && l.get(0).size == 9 && l.get(1).filename.equals("/s/b.jpg") && l.get(1).size == 7);
        ok("result disable -> list ignored", GalleryCodec.parseList("{\"result\":\"disable\",\"list\":[{\"filename\":\"x\",\"size\":1}]}").isEmpty());
        ok("result disable without list -> empty", GalleryCodec.parseList("{\"msgId\":\"gallerytransfer-send-req\",\"tID\":3,\"result\":\"disable\"}").isEmpty());
        ok("result success, list missing -> empty", GalleryCodec.parseList("{\"result\":\"success\"}").isEmpty());
        ok("list not an array -> empty", GalleryCodec.parseList("{\"result\":\"success\",\"list\":\"nope\"}").isEmpty());
        ok("non-object list entries skipped", GalleryCodec.parseList("{\"result\":\"success\",\"list\":[1,\"a\",null,{\"filename\":\"ok\",\"size\":2},[]]}").size() == 1);
        List<GalleryCodec.Item> partial = GalleryCodec.parseList("{\"result\":\"success\",\"list\":[{\"filename\":\"nosize\"},{\"size\":5}]}");
        ok("entry missing size -> 0, missing filename -> \"\"", partial.size() == 2 && partial.get(0).size == 0 && partial.get(1).filename.equals(""));
        ok("size as numeric string coerced", GalleryCodec.parseList("{\"result\":\"success\",\"list\":[{\"filename\":\"f\",\"size\":\"12\"}]}").get(0).size == 12);
        ok("size non-numeric -> 0", GalleryCodec.parseList("{\"result\":\"success\",\"list\":[{\"filename\":\"f\",\"size\":\"big\"}]}").get(0).size == 0);
        ok("escaped unicode filename decoded", GalleryCodec.parseList("{\"result\":\"success\",\"list\":[{\"filename\":\"\\u00e9\\ud83d\\ude00\",\"size\":1}]}").get(0).filename.equals("é😀"));
        ok("non-JSON -> empty, no throw", noThrow(() -> GalleryCodec.parseList("not json")) && GalleryCodec.parseList("not json").isEmpty());
        ok("empty string -> empty", GalleryCodec.parseList("").isEmpty());
        ok("null -> empty, no throw", noThrow(() -> GalleryCodec.parseList(null)) && GalleryCodec.parseList(null).isEmpty());
        ok("JSON array top level -> empty", GalleryCodec.parseList("[{\"filename\":\"a\",\"size\":1}]").isEmpty());
        ok("truncated JSON -> empty", GalleryCodec.parseList("{\"result\":\"success\",\"list\":[{\"filename\":\"a\",\"si").isEmpty());
        ok("tidOf: present", GalleryCodec.tidOf("{\"msgId\":\"sacamera-transfer-cnt\",\"tID\":12,\"transfer_count\":3}") == 12);
        ok("tidOf: missing -> -1", GalleryCodec.tidOf("{\"msgId\":\"sacamera-start-req\"}") == -1);
        ok("tidOf: wrong type -> -1", GalleryCodec.tidOf("{\"tID\":\"abc\"}") == -1 && GalleryCodec.tidOf("{\"tID\":null}") == -1 && GalleryCodec.tidOf("{\"tID\":{}}") == -1);
        ok("tidOf: non-JSON / empty / null -> -1", GalleryCodec.tidOf("garbage") == -1 && GalleryCodec.tidOf("") == -1 && noThrow(() -> GalleryCodec.tidOf(null)) && GalleryCodec.tidOf(null) == -1);
        StringBuilder deep = new StringBuilder("{\"result\":\"success\",\"list\":"); for (int i = 0; i < 20000; i++) deep.append('['); for (int i = 0; i < 20000; i++) deep.append(']'); deep.append('}');
        ok("deeply nested list does not throw", noThrow(() -> GalleryCodec.parseList(deep.toString())));

                // Samsung sends manual-start-ind only to a watch whose gallery profile is >= 3.0
        // (isDuplicateReplaceSupport); versions are (major << 8) | minor, a missing one counts as old.
        ok("manual start: 3.0 and later yes, 2.x and unknown no",
            GalleryCodec.supportsManualStart(0x0300) && GalleryCodec.supportsManualStart(0x0401)
            && !GalleryCodec.supportsManualStart(0x0201) && !GalleryCodec.supportsManualStart(0x020A) && !GalleryCodec.supportsManualStart(null));
System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
