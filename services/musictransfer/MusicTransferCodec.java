package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * /system/musictransfer (ch 1001): sending tracks to the watch. UTF-8 JSON {"msgId",...}, plain
 * send(); the files go over SAFT. Spec: docs/services/musictransfer/MUSIC-TRANSFER.md.
 */
public final class MusicTransferCodec {
    public static final String CAPABILITY = "capability-feature-ind", SETTING_IND = "musictransfer-setting-ind", SETTING_REQ = "musictransfer-setting-req",
        SETTING_RSP = "musictransfer-setting-rsp", SPACE_REQ = "musictransfer-available-space-req", SPACE_RSP = "musictransfer-available-space-rsp",
        MANUAL_START_IND = "musictransfer-manual-start-ind", MANUAL_START_RSP = "musictransfer-manual-start-rsp", START_REQ = "musictransfer-start-req", START_IND = "musictransfer-start-ind",
        START_RSP = "musictransfer-start-rsp", SEND_REQ = "musictransfer-send-req", SEND_STOP_IND = "musictransfer-send-stop-ind",
        CANCEL_REQ = "musictransfer-cancel-req", LAUNCH_SETTING_REQ = "musictransfer-launch-setting-req";
    private MusicTransferCodec() {}

    /** Track: filename = the phone's path (identity key the watch echoes). */
    public static final class Track { public final String filename, title; public final long size, albumId;
        public Track(String filename, String title, long size, long albumId) { this.filename = filename; this.title = title; this.size = size; this.albumId = albumId; } }
    static String list(List<Track> l) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) { Track t = l.get(i); if (i > 0) b.append(',');
            b.append("{\"size\":").append(t.size).append(",\"filename\":").append(AlarmCodec.quote(t.filename)).append(",\"title\":").append(AlarmCodec.quote(t.title == null ? "" : t.title)).append(",\"albumid\":").append(t.albumId).append('}'); }
        return b.append(']').toString();
    }
    public static byte[] settingInd(boolean auto) { return u("{\"msgId\":\"" + SETTING_IND + "\",\"auto\":\"" + (auto ? "on" : "off") + "\"}"); }
    public static byte[] settingRsp(boolean auto) { return u("{\"msgId\":\"" + SETTING_RSP + "\",\"auto\":\"" + (auto ? "on" : "off") + "\"}"); }
    public static byte[] spaceReq() { return u("{\"msgId\":\"" + SPACE_REQ + "\"}"); }
    public static byte[] manualStartInd(List<Track> l) { return u("{\"msgId\":\"" + MANUAL_START_IND + "\",\"list\":" + list(l) + "}"); }
    /** Auto-sync (A.3.3): start-ind (phone's choice changed) or start-rsp (the watch asked), with the
     *  whole mirrored list. "enable" makes the watch delete the auto-synced tracks not in it and ask
     *  for the missing ones; an empty list is sent as "disable", as Samsung (nothing is deleted then).
     *  No playlist objects, as Samsung's plugin without Samsung Music. */
    public static byte[] start(boolean rsp, List<Track> l) {
        return u("{\"msgId\":\"" + (rsp ? START_RSP : START_IND) + "\",\"result\":\"success\",\"reason\":\"" + (l.isEmpty() ? "disable" : "enable")
            + "\",\"list\":" + list(l) + ",\"playlist\":[],\"version\":2}");
    }
    /** send-req is honoured only for result success or retry (SendRequestMessage); a missing result counts as success. */
    public static boolean sendReqWanted(String json) {
        try { String r = new JSONObject(json).optString("result", "success"); return r.equals("success") || r.equals("retry"); }
        catch (Exception e) { return false; }
    }
    public static byte[] startRspDisabled() { return u("{\"msgId\":\"" + START_RSP + "\",\"result\":\"success\",\"reason\":\"disable\",\"list\":[],\"playlist\":[],\"version\":2}"); }
    /** success is a string, fail an int (SendStopMessage). */
    public static byte[] sendStopInd(int success) { return u("{\"msgId\":\"" + SEND_STOP_IND + "\",\"reason\":\"complete\",\"success\":\"" + success + "\",\"fail\":0}"); }
    /** user-cancel / sending-error; success and fail are strings (CancelRequestMessage). */
    public static byte[] cancelReq(String reason, int success, int fail) { return u("{\"msgId\":\"" + CANCEL_REQ + "\",\"reason\":\"" + reason + "\",\"success\":\"" + success + "\",\"fail\":\"" + fail + "\"}"); }

    public static List<String> filenames(String json) {
        List<String> out = new ArrayList<>();
        try { JSONArray a = new JSONObject(json).optJSONArray("list");
              if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject e = a.optJSONObject(i); if (e != null) out.add(e.optString("filename")); } }
        catch (Exception ignored) {}
        return out;
    }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
