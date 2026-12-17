package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;

import org.json.JSONObject;

/**
 * /system/voicememo: the watch's voice recordings to the phone (SAVoiceRecorderProviderImpl).
 * UTF-8 JSON {"msgId":...}, plain send(), replies on ch 2738; dispatch by substring in Samsung's
 * order. The file itself comes over SAFT. Spec: docs/services/voicememo/VOICEMEMO.md.
 */
public final class VoiceMemoCodec {
    public static final int CHANNEL = 2738;
    public static final String AUTO_REQ = "voicememo-autotransfer-req", AUTO_RSP = "voicememo-autotransfer-rsp",
        TRANSFER_NOW = "voicememo-transfernow-req", CNT = "voicememo-autotransfer_cnt-rsp", OK = "voicememo-autotransfer_ok-req",
        SIZE_REQ = "voicememo-autotransfer_filesize-req", SIZE_RSP = "voicememo-autotransfer_filesize-rsp",
        NO_FILES = "voicememo-transfer_no_files-res", CANCEL = "voicememo-cancel_transfer-req", STOP = "voicememo-service-stop-req-rsp",
        EMERGENCY_REQ = "voicememo-emergency-req", EMERGENCY_RSP = "voicememo-emergency-rsp";
    /** transfer_state: 0 always, 1 only while charging, 2 off. */
    public static final int ALWAYS = 0, WHILE_CHARGING = 1, OFF = 2;
    public static final long SAFETY = 31457280L;                     // LOW_STORAGE_SAFTY_THRESHOLD (30 MiB)
    private VoiceMemoCodec() {}

    /** PI:270-345 order: autotransfer-req (exact, before _cnt/_filesize which also contain "autotransfer"), cnt, cancel, filesize, no_files, stop, emergency. */
    public static String kind(String s) {
        if (s.contains("\"" + AUTO_REQ + "\"")) return AUTO_REQ;
        if (s.contains(CNT)) return CNT;
        if (s.contains(CANCEL)) return CANCEL;
        if (s.contains(SIZE_REQ)) return SIZE_REQ;
        if (s.contains(NO_FILES)) return NO_FILES;
        if (s.contains(STOP)) return STOP;
        if (s.contains(EMERGENCY_REQ)) return EMERGENCY_REQ;
        return null;
    }
    public static byte[] autoRsp(int state) { return u("{\"msgId\":\"" + AUTO_RSP + "\",\"transfer_state\":" + state + "}"); }
    public static byte[] ok() { return u("{\"msgId\":\"" + OK + "\"}"); }
    public static byte[] transferNow() { return u("{\"msgId\":\"" + TRANSFER_NOW + "\"}"); }
    public static byte[] emergencyRsp() { return u("{\"msgId\":\"" + EMERGENCY_RSP + "\"}"); }
    /** rest = free - (size + 30 MiB); negative = no room. */
    public static byte[] sizeRsp(String path, long rest) { return u("{\"msgId\":\"" + SIZE_RSP + "\",\"transfer_filepath\":" + AlarmCodec.quote(path) + ",\"transfer_rest_memory\":" + rest + "}"); }
    public static long rest(long free, long size) { return free - (size + SAFETY); }

    public static final class SizeReq { public String path, stt; public long size; }
    /** TransferFileSizeReqMsg.fromJSON: path, size, then stt_data (missing = fine). Samsung reads
     *  the size with getInt; we use getLong so files over 2 GB don't fail to parse. */
    public static SizeReq parseSize(String json) {
        SizeReq r = new SizeReq();
        try { JSONObject o = new JSONObject(json); r.path = o.getString("transfer_filepath"); r.size = o.getLong("transfer_filesize"); r.stt = o.has("stt_data") ? o.optString("stt_data") : null; }
        catch (Exception e) { if (r.path == null) return null; }
        return r;
    }
    public static String basename(String p) { if (p == null) return null; int i = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\')); return i >= 0 ? p.substring(i + 1) : p; }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
