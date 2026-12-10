package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;

/**
 * Call handler (/system/callhandler, channel 104), exactly as the plugin's
 * sacallhandler provider (SACallHandlerModel / SACallHandlerCallModelImpl /
 * SACallJSONForNoModem / SACallHandlerService.onDataAvailableOnChannel):
 * plain UTF-8 JSON, plain send, message type in "identifier". There are NO
 * numeric button codes: answer is a STRING command, reject/end is its own message.
 *   phone -> watch: {"identifier":"identifier_call_state_change","call_state_change":"ringing"|"waiting"|"offhook"|"idle",
 *                    "call_state_change_number":"...","acceptable":bool}
 *   watch -> phone: {"identifier":"identifier_call_control_command","call_control_command":"answer_call"|"answer_as_voice_call"}
 *                   {"identifier":"identifier_reject_call","reject_call_number":"..."}          (reject or end)
 *                   {"identifier":"identifier_request_call","request_call_number":"..."}        (place a call)
 *                   {"identifier":"general_command_id","general_command":"SILENCE_RINGER",...,"general_command_extra":"..."}
 * Samsung dispatches by substring on the raw text (reject first, then request,
 * then control command, then general command).
 */
public final class SaCallCodec {
    public static final int CHANNEL_ID = 104;
    public static final String KEY_IDENTIFIER = "identifier";

    public static final String ID_CALL_STATE_CHANGE = "identifier_call_state_change";       // phone -> watch
    public static final String ID_CALL_CONTROL_COMMAND = "identifier_call_control_command"; // watch -> phone
    public static final String ID_REJECT_CALL = "identifier_reject_call";                   // watch -> phone
    public static final String ID_REQUEST_CALL = "identifier_request_call";                 // watch -> phone
    public static final String ID_GENERAL_COMMAND = "general_command_id";                   // watch -> phone
    // Gear S plugin only (Gear S2/S3/Sport): reject with a text, and contact-name lookup (SACallHandlerService).
    public static final String ID_SEND_REJECT_MESSAGE = "send_reject_message_request";         // watch -> phone
    public static final String ID_CHECK_CONTACT_NAME = "check_contact_name";                   // both ways
    public static final String F_REJECT_MESSAGE_NUMBER = "reject_message_number", F_REJECT_MESSAGE = "reject_message",
        F_CONTACT_NAME_NUMBER = "contact_name_phone_number", F_CONTACT_NAME = "contact_name";
    public static final String ID_RTT_STATE = "identifier_rtt_state";
    public static final String ID_SMARTCALL_ITEM = "identifier_smartcall_item";
    public static final String ID_CALL_CONNECTION_SERVICE = "identifier_call_connection_service";

    public static final String F_CALL_STATE = "call_state_change", F_CALL_STATE_NUMBER = "call_state_change_number",
        F_ACCEPTABLE = "acceptable", F_CTRL_COMMAND = "call_control_command", F_CTRL_COMMAND_NUM = "call_control_command_number",
        F_REJECT_NUMBER = "reject_call_number", F_REQUEST_NUMBER = "request_call_number",
        F_GENERAL_COMMAND = "general_command", F_GENERAL_EXTRA = "general_command_extra",
        F_CALL_NAME = "call_name", F_CALL_NUMBER = "call_number",
        F_CNAP_ACTIVE = "cnap_active", F_CNAP_BACKGROUND = "cnap_background", F_CNAP_INCOMING = "cnap_incoming";

    public static final String STATE_IDLE = "idle", STATE_RINGING = "ringing", STATE_WAITING = "waiting", STATE_OFFHOOK = "offhook";
    public static final String CMD_ANSWER = "answer_call", CMD_ANSWER_AS_VOICE = "answer_as_voice_call";
    public static final String GC_SILENCE_RINGER = "SILENCE_RINGER", GC_CLEAR_MISSED = "CLS_MISSED_NOTI_WITHOUT_DB",
        GC_INFO_DURING_CALL = "GET_INFO_DURING_CALL", GC_CALL_IMAGE = "GET_CALL_IMAGE", GC_MUTE_STATUS = "MUTE_BUTTON_STATUS",
        GC_CNAP = "REQ_CNAP_INFO", GC_INFO_MAKE_CALL = "GET_INFO_MAKE_CALL",
        GC_EMERGENCY_NUMBER = "EMERGECY_NUMBER",                 // sic: Samsung's spelling (SACallHandlerGeneralCommand)
        GC_REQ_EMERGENCY_MODE_NUMBER = "REQ_EMERGENCY_NUMBER",   // Samsung's Emergency mode number; the Watch3 plugin ignores it
        GC_VOICEMAIL_NUMBER = "VOICEMAIL_NUMBER", GC_PHONE_TYPE = "PHONE_TYPE",
        // Answered only by Samsung's own phone software (HD voice, network caller name, Smart Call spam ID): ignored
        GC_HDVOICE_IN = "REQ_HDVOICE_INCOMING_STATUS", GC_HDVOICE_OUT = "REQ_HDVOICE_OUTGOING_STATUS", GC_SMARTCALL = "UPDATE_SMARTCALL_ITEM";
    public static final String ID_CALLER_IMAGE = "get_caller_ID_response";                 // phone -> watch

    private SaCallCodec() {}

    /** A contact photo for GET_CALL_IMAGE: Samsung sends 0x0 and no data, still with exists true, for a contact without one. */
    public static final class CallerImage {
        public final int width, height; public final String base64Jpeg; public final boolean exists;
        public CallerImage(int width, int height, String base64Jpeg, boolean exists) { this.width = width; this.height = height; this.base64Jpeg = base64Jpeg; this.exists = exists; }
    }

    /** phone -> watch: state is STATE_*; number may be null (Samsung's put(null) omits the key). */
    public static byte[] callStateChange(String state, String number, boolean acceptable) {
        StringBuilder b = new StringBuilder("{\"identifier\":\"" + ID_CALL_STATE_CHANGE + "\",\"call_state_change\":\"").append(state).append('"');
        if (number != null) b.append(",\"call_state_change_number\":").append(AlarmCodec.quote(number));
        return b.append(",\"acceptable\":").append(acceptable).append('}').toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Samsung's dispatch order (substring match on the raw payload); the Gear S plugin checks
     *  send_reject_message_request and check_contact_name first. */
    public static String kind(byte[] payload) {
        String s = new String(payload, StandardCharsets.UTF_8);
        if (s.contains(ID_SEND_REJECT_MESSAGE)) return ID_SEND_REJECT_MESSAGE;
        if (s.contains(ID_CHECK_CONTACT_NAME)) return ID_CHECK_CONTACT_NAME;
        if (s.contains(ID_REJECT_CALL)) return ID_REJECT_CALL;
        if (s.contains(ID_REQUEST_CALL)) return ID_REQUEST_CALL;
        if (s.contains(ID_CALL_CONTROL_COMMAND)) return ID_CALL_CONTROL_COMMAND;
        if (s.contains(ID_GENERAL_COMMAND)) return ID_GENERAL_COMMAND;
        return identifierOf(payload);
    }

    /** The "identifier" value, or null. */
    public static String identifierOf(byte[] payload) {
        String s = new String(payload, StandardCharsets.UTF_8);
        int k = s.indexOf("\"identifier\"");
        if (k < 0) return null;
        int q1 = s.indexOf('"', s.indexOf(':', k)); if (q1 < 0) return null;
        int q2 = s.indexOf('"', q1 + 1); if (q2 < 0) return null;
        return s.substring(q1 + 1, q2);
    }

    /** After identifier_request_call (Watch3 plugin sendIsEmergency): the number if it is an emergency
     *  number, else "". GeneralCommandJson, sent securely. */
    public static byte[] emergencyNumber(String number) { return generalCommand(GC_EMERGENCY_NUMBER, number); }
    /** GET_INFO_DURING_CALL for the voicemail number (sendPreDefinedName), sent securely. */
    public static byte[] voicemailNumber(String number) { return generalCommand(GC_VOICEMAIL_NUMBER, number); }
    /** GET_INFO_DURING_CALL's last reply (sendPhoneType), sent securely; type is TelephonyManager.getPhoneType(). */
    public static byte[] phoneType(int type) {
        return generalCommand(GC_PHONE_TYPE, type == 0 ? "PHONE_TYPE_NONE" : type == 1 ? "PHONE_TYPE_GSM" : type == 2 ? "PHONE_TYPE_CDMA"
            : type == 3 ? "PHONE_TYPE_SIP" : "PHONE_TYPE_UNKNOWN");
    }
    /** MUTE_BUTTON_STATUS with no extra asks for the phone's mute state (sendMuteButtonStatus, not secure). */
    public static byte[] muteStatus(boolean muted) { return generalCommand(GC_MUTE_STATUS, muted ? "true" : "false"); }
    /** GET_CALL_IMAGE reply (ImageStructureJson): the contact photo as Base64 JPEG, sent securely. */
    public static byte[] callerImage(String number, int width, int height, String base64Jpeg, boolean exists) {
        return ("{\"identifier\":\"" + ID_CALLER_IMAGE + "\",\"phone_number\":" + AlarmCodec.quote(number == null ? "" : number)
            + ",\"width\":" + width + ",\"height\":" + height + ",\"data\":" + AlarmCodec.quote(base64Jpeg == null ? "" : base64Jpeg)
            + ",\"caller_image_exist\":" + exists + "}").getBytes(StandardCharsets.UTF_8);
    }
    /** GeneralCommandJson: identifier, general_command, general_command_extra. */
    public static byte[] generalCommand(String command, String extra) {
        return ("{\"identifier\":\"" + ID_GENERAL_COMMAND + "\",\"" + F_GENERAL_COMMAND + "\":" + AlarmCodec.quote(command) + ",\""
            + F_GENERAL_EXTRA + "\":" + AlarmCodec.quote(extra == null ? "" : extra) + "}").getBytes(StandardCharsets.UTF_8);
    }

    /** check_contact_name reply (Gear S plugin ContactNameJson), sent securely and only when a name was found. */
    public static byte[] contactName(String number, String name) {
        return ("{\"identifier\":\"" + ID_CHECK_CONTACT_NAME + "\",\"" + F_CONTACT_NAME_NUMBER + "\":" + AlarmCodec.quote(number == null ? "" : number)
            + ",\"" + F_CONTACT_NAME + "\":" + AlarmCodec.quote(name) + "}").getBytes(StandardCharsets.UTF_8);
    }
}
