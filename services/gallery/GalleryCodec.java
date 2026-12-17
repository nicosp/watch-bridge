package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Gallery (ch 4444): /app/gallery/transfer (phone photos -> watch) and /app/gallery/receiver
 * (watch photos -> phone). UTF-8 JSON {"msgId",...}, plain send(), optional int "tID".
 * Files go over SAFT. Spec: docs/services/gallery/GALLERY.md.
 */
public final class GalleryCodec {
    // receiver (watch -> phone)
    public static final String CNT = "sacamera-transfer-cnt", CNT_ACK = "sacamera-transfer-cnt-ack", DONE = "sacamera-transfer-done",
        START_REQ_CAM = "sacamera-start-req", CMD_REQ = "gallerytransfer-cmd-req", CMD_RES = "gallerytransfer-cmd-res",
        GEAR_MANUAL_IND = "gallerytransfer-gear-manual-start-ind", GEAR_MANUAL_RSP = "gallerytransfer-gear-manual-start-rsp";
    // transfer (phone -> watch)
    public static final String START_IND = "gallerytransfer-start-ind", START_REQ = "gallerytransfer-start-req", START_RSP = "gallerytransfer-start-rsp",
        SEND_REQ = "gallerytransfer-send-req", MANUAL_START_IND = "gallerytransfer-manual-start-ind", MANUAL_START_RSP = "gallerytransfer-manual-start-rsp",
        SEND_START_IND = "gallerytransfer-send-start-ind", FACE_DATA = "gallerytransfer-send-face-data", SEND_STOP_IND = "gallerytransfer-send-stop-ind",
        END_IND = "gallerytransfer-end-ind", MANUAL_END_IND = "gallerytransfer-manual-end-ind", END_RSP = "gallerytransfer-end-rsp",
        MANUAL_END_RSP = "gallerytransfer-manual-end-rsp", CANCEL_REQ = "gallerytransfer-cancel-req";
    public static final String OPEN_SEND_KEY = "open-dialog-send-media";
    private GalleryCodec() {}

    /** One image in a list: filename = the phone's path (identity key the watch echoes), size in bytes. */
    public static final class Item { public final String filename; public final long size; public Item(String f, long s) { filename = f; size = s; } }

    static String tid(int t) { return t != -1 ? ",\"tID\":" + t : ""; }          // omitted when -1 (IMPL:28-29)
    static String list(List<Item> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(','); b.append("{\"size\":").append(l.get(i).size).append(",\"filename\":").append(AlarmCodec.quote(l.get(i).filename)).append('}'); }
        return b.append(']').toString();
    }
    public static byte[] cntAck(int tid) { return u("{\"msgId\":\"" + CNT_ACK + "\"" + tid(tid) + "}"); }
    public static byte[] cmdRes(int tid, String key) { return u("{\"msgId\":\"" + CMD_RES + "\"" + tid(tid) + ",\"key\":" + AlarmCodec.quote(key == null ? "" : key) + "}"); }
    /** "nothing duplicated" (we don't index the watch's earlier pictures). */
    public static byte[] gearManualRsp(List<Item> have) {
        return u("{\"msgId\":\"" + GEAR_MANUAL_RSP + "\",\"result\":\"success\",\"reason\":\"" + (have.isEmpty() ? "disable" : "enable") + "\",\"list\":" + list(have) + ",\"version\":3}");
    }
    /** No auto-sync on our side: start-rsp "disable" with no images. */
    public static byte[] startRspDisabled(int tid) { return u("{\"msgId\":\"" + START_RSP + "\"" + tid(tid) + ",\"result\":\"disable\",\"reason\":\"disable\",\"list\":[],\"version\":3}"); }
    public static byte[] sendStartInd(int tid) { return u("{\"msgId\":\"" + SEND_START_IND + "\"" + tid(tid) + "}"); }
    public static byte[] manualStartInd(List<Item> l) { return u("{\"msgId\":\"" + MANUAL_START_IND + "\",\"result\":\"success\",\"reason\":\"" + (l.isEmpty() ? "disable" : "enable") + "\",\"list\":" + list(l) + ",\"version\":3}"); }
    /** Face data comes from Samsung-only providers: on other phones Samsung sends it empty. */
    public static byte[] faceDataEmpty(int tid, String filename) {
        return u("{\"msgId\":\"" + FACE_DATA + "\"" + tid(tid) + ",\"filename\":" + AlarmCodec.quote(filename) + ",\"orientation\":\"\",\"width\":\"\",\"height\":\"\",\"count\":\"0\",\"list\":[]}");
    }
    public static byte[] sendStopInd(int tid, boolean complete) { return u("{\"msgId\":\"" + SEND_STOP_IND + "\"" + tid(tid) + ",\"reason\":\"" + (complete ? "complete" : "cancel") + "\"}"); }
    public static byte[] manualEndInd(int tid, int count) { return u("{\"msgId\":\"" + MANUAL_END_IND + "\"" + tid(tid) + ",\"count\":" + count + "}"); }

    /** AutoSyncListMsg.fromJSON: list unless result == "disable". Samsung requires "result"
     *  (getString, GALLERY.md); we also accept a list without it, which costs nothing. */
    public static List<Item> parseList(String json) {
        List<Item> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json);
            if ("disable".equals(o.optString("result"))) return out;
            JSONArray a = o.optJSONArray("list");
            if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject e = a.optJSONObject(i); if (e != null) out.add(new Item(e.optString("filename"), e.optLong("size"))); }
        } catch (Exception ignored) {}
        return out;
    }
    public static int tidOf(String json) { try { return new JSONObject(json).optInt("tID", -1); } catch (Exception e) { return -1; } }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** Samsung sends manual-start-ind (the duplicate check) only to a watch whose gallery
     *  profile is 3.0 or later, and otherwise sends the files straight away
     *  (SAGalleryTransferFTService.isDuplicateReplaceSupport / sendFilesToPeer, all plugins).
     *  @param peerAspVersion the watch's profile version as (major << 8) | minor, or null if unknown
     *  (Samsung treats a missing version as old). */
    public static boolean supportsManualStart(Integer peerAspVersion) {
        return peerAspVersion != null && (peerAspVersion >> 8) >= 3;
    }
}
