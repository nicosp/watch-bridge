package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;

/**
 * Find-my-phone (/system/fmp, channel 103), exactly as the Watch3 plugin's
 * SAFindMyPhoneProviderServiceImpl / SAFindMyPhonejSonDataModel: plain UTF-8 JSON.
 *   watch -> phone: {"msgId":"fmp-startalert-req","time":"<s>"}   ring the phone
 *                   {"msgId":"fmp-stopalert-req"}                  stop ringing
 *                   {"msgId":"fmp-founddevice-rsp",...}           ack of our found-device
 *                   {"msgId":"fmp-showlegalagreement-req"}         one-time notice
 *   phone -> watch: {"msgId":"fmp-startalert-rsp","result":<int>,"reason":<int>}
 *                       result 0 ok, 1 fail (Samsung: in a call / lock-task mode)
 *                   {"msgId":"fmp-stopalert-rsp","result":"success","reason":"0"}
 *                   {"msgId":"fmp-founddevice-req"}   user stopped the ringing on the phone
 */
public final class FmpCodec {
    public static final int CHANNEL_ID = 103;
    public static final String START_REQ = "fmp-startalert-req", START_RSP = "fmp-startalert-rsp",
        STOP_REQ = "fmp-stopalert-req", STOP_RSP = "fmp-stopalert-rsp",
        FOUND_REQ = "fmp-founddevice-req", FOUND_RSP = "fmp-founddevice-rsp",
        LEGAL_REQ = "fmp-showlegalagreement-req";
    public static final int RESULT_SUCCESS = 0, RESULT_FAIL = 1;
    private FmpCodec() {}

    public static byte[] startAlertResponse(int result, int reason) {
        return ("{\"msgId\":\"" + START_RSP + "\",\"result\":" + result + ",\"reason\":" + reason + "}").getBytes(StandardCharsets.UTF_8);
    }
    public static byte[] stopAlertResponse() {
        return ("{\"msgId\":\"" + STOP_RSP + "\",\"result\":\"success\",\"reason\":\"0\"}").getBytes(StandardCharsets.UTF_8);
    }
    public static byte[] foundDeviceRequest() {
        return ("{\"msgId\":\"" + FOUND_REQ + "\"}").getBytes(StandardCharsets.UTF_8);
    }
    /** Samsung matches with contains() on the text after "msgId":, so do we. */
    public static String kind(byte[] payload) {
        String s = new String(payload, StandardCharsets.UTF_8);
        int k = s.lastIndexOf("\"msgId\":");
        String tail = k < 0 ? s : s.substring(k);
        for (String id : new String[]{ START_REQ, STOP_REQ, FOUND_RSP, LEGAL_REQ }) if (tail.contains(id)) return id;
        return null;
    }
}
