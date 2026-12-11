package io.github.nicosp.watchbridge.transport;

import java.util.UUID;

/**
 * SAP protocol constants — VERIFIED from the decompiled Samsung Accessory Service
 * (com.samsung.accessory.protocol.SAProtocolHeaderConstants /
 *  SAProtocolMessageConstants, and connectivity.bt.SABtRfConnection).
 */
public final class SapProtocol {
    private SapProtocol() {}

    /** RFCOMM Service Record UUID the phone connects to on the watch.
     *  VERIFIED: SABtRfConnection.createRfcommSocketToServiceRecord(...). */
    public static final UUID SAP_RFCOMM_UUID =
            UUID.fromString("a49eb41e-cb06-495c-9f4f-bb80a90cdf00");

    /** BLE discovery (DPS) service + characteristics, if using BLE transport. */
    public static final UUID BLE_DPS_SERVICE = UUID.fromString("00001a1a-0000-1000-8000-00805f9b34fb");
    public static final UUID BLE_DPS_READ    = UUID.fromString("797ae4e9-2e58-4fe8-b48d-b5c79599fb9b");
    public static final UUID BLE_DPS_WRITE   = UUID.fromString("63e30bad-4206-4596-839f-e47cbf7a4b5d");

    // --- 2-byte SAP protocol header bitfield (SAProtocolHeaderConstants) ---
    public static final int HEADER_LENGTH = 2;
    // byte 0: [version:3][frameType:1][frag:2][sessionId MSB:4 spanning into byte1]
    public static final int VERSION_SHIFT = 5, VERSION_MASK = 0xE0;  // bits 5-7
    public static final int FRAME_TYPE_SHIFT = 4, FRAME_TYPE_MASK = 0x10; // bit 4
    public static final int FRAG_MASK = 0x03;                         // bits 0-1
    public static final byte PROTOCOL_VERSION = 0;
    public static final byte FRAME_DATA = 0;     // SAP_PROTOCOL_DATA_FRAME
    public static final byte FRAME_CONTROL = 1;  // SAP_PROTOCOL_CONTROL_FRAME

    // --- SAP message types (SAProtocolMessageConstants) ---
    // Accessory authentication (the WSM handshake carried over SAP):
    public static final int MSG_FRESH_ACCESSORY_AUTH        = 0;
    public static final int MSG_ACCESSORY_RE_AUTH           = 1;
    public static final int MSG_ACCESSORY_AUTH_REQUEST      = 16; // server->: client challenge
    public static final int MSG_ACCESSORY_AUTH_RESPONSE     = 17; // client->: server challenge
    public static final int MSG_ACCESSORY_AUTH_CONFIRM      = 18; // server->: client response
    public static final int MSG_ACCESSORY_AUTH_INIT         = 32; // client->: commitment
    // App-level auth (per service signature check):
    public static final int MSG_APP_AUTH_REQUEST            = 5;
    public static final int MSG_APP_AUTH_RESPONSE           = 6;
    // Service connection management:
    public static final int MSG_SERVICE_CONN_CREATE_REQ     = 1;
    public static final int MSG_SERVICE_CONN_CREATE_RSP     = 2;
    public static final int MSG_SERVICE_CONN_TERM_REQ       = 3;
    public static final int MSG_SERVICE_CONN_TERM_RSP       = 4;

    // --- authMode (from the watch's peer description; see SAFrameworkUtils) ---
    // shouldSkipSecurity(version, authMode) == (version >= 1025 && authMode == 0)
    public static final byte AUTH_MODE_NONE = 0;   // no WSM handshake required
    public static final byte AUTH_MODE_SECURE = 3; // WSM handshake required
    public static final int VERSION_SKIP_SECURITY_MIN = SapVersion.SHORT_LENGTHS;

    public static boolean shouldSkipSecurity(int version, int authMode) {
        return version >= VERSION_SKIP_SECURITY_MIN && authMode == AUTH_MODE_NONE;
    }

    // ---------------------------------------------------------------------------
    // Below: VERIFIED against sapd (javispedro) + Samsung Accessory Service code.
    // ---------------------------------------------------------------------------

    /** RFCOMM service the PHONE listens on (watch connects in). sapd dataServiceUuid,
     *  Samsung SABtServerListener. SAP_RFCOMM_UUID above (bb80) is the "nudge" the
     *  phone connects OUT to. */
    public static final UUID SAP_DATA_UUID =
            UUID.fromString("a49eb41e-cb06-495c-9f4f-aa80a90cdf4a");

    // Pre-auth (raw) message types
    public static final int PEER_DESC_REQUEST  = 5;   // watch -> phone
    public static final int PEER_DESC_RESPONSE = 6;   // phone -> watch
    /** auth protocol v2 (phone INIT/commitment first) from this peer version up;
     *  below it v1 (watch sends REQUEST first). SASecurityManager.authorise. */
    public static final int AUTH_V2_MIN_VERSION = SapVersion.AUTH_V2;

    // Phone's own classic peer description (Samsung s0.i.g case 1, s0.b ctor for RFCOMM)
    public static final int PHONE_PROTOCOL_VERSION = 1025, PHONE_SW_VERSION = 513, PHONE_CONFIG_CODE = 2;
    public static final long PHONE_APDU = 2097152;           // Config.MAX_APDU_SIZE_SUPPORTED
    public static final int PHONE_SSDU = 65531;              // Config.MAX_SSDU_SIZE_SUPPORTED
    public static final int PHONE_CSDU = PHONE_SSDU;          // classic flavour: CSDU = SSDU, never parsed from peer
    public static final int PHONE_SESSIONS = 1022, PHONE_TIMEOUT = 10000, PHONE_TL_MODE = 2, PHONE_TL_WINDOW = 10, PHONE_CL_MODE = 1;

    /** Effective version (s0.i.e): lowered to the peer's if peer is lower and >= 512. */
    public static int negotiateVersion(int peerVersion) {
        return (peerVersion < PHONE_PROTOCOL_VERSION && SapVersion.supported(peerVersion)) ? peerVersion : PHONE_PROTOCOL_VERSION;
    }
    /** Security gate (I.g line 134): skip if version <= 512, or v>=1025 && authMode==0. */
    public static boolean skipAuth(int version, int authMode) {
        return version <= SapVersion.MIN_SUPPORTED || shouldSkipSecurity(version, authMode);
    }

    /** CRC rule (SAConnection.setCrcEnabled / reconfigureConnection). */
    public static boolean crcEnabled(int version, int clMode) { return version == SapVersion.FIXED_FRAMING || clMode == 1; }
    /** Length-field size after reconfigure: 1 byte iff version>=1025 && CSDU<=256. */
    public static int lengthSize(int version, int csdu) {
        return (!SapVersion.shortLengths(version) || csdu < 0 || csdu > 256) ? 2 : 1;
    }

    // Sessions / control
    public static final int DEFAULT_SESSION = 0x3FF;            // control messages
    public static final String CAP_PROFILE = "/System/Reserved/ServiceCapabilityDiscovery";
    public static final int CAP_CHANNEL = 255;
    public static final int CAP_AGENT_ID = 0xFFFF;
    public static final int CAP_QUERY = 1, CAP_RESPONSE = 2;
    /** From version 771 capability discovery runs on this reserved session, which both sides set up
     *  without a connection request (Samsung SACapabilityManager.createReservedSession, QoS 4). */
    public static final int CAP_RESERVED_SESSION = 1020, CAP_RESERVED_MIN_VERSION = SapVersion.COMPRESSION_FIELDS;
    /** Capability query type for the selective sync (Samsung getServiceCapabilityParams(.., 3, 1, ..)). */
    public static final int CAP_QUERY_SYNC = 3;
    /** Component id of a placeholder record for a profile the answering side doesn't have (Samsung createDummyRecord). */
    public static final int CAP_DUMMY_COMPONENT = 65280;
    /** Role byte flags in a discovery answer, from this version on: bit 2 socket support, bit 3 message exchange. */
    public static final int CAP_ROLE_FLAGS_MIN_VERSION = SapVersion.CAP_ROLE_FLAGS, CAP_ROLE_SOCKET = 4, CAP_ROLE_MEX = 8;

    // Control frames (frameType=1)
    public static final int CTRL_IMMEDIATE_ACK = 0, CTRL_BLOCK_ACK = 1, CTRL_NAK = 2;

    // QoS / payload / role enums (sapd sapchannelinfo.h, sapserviceinfo.h)
    public static final int QOS_UNRESTRICTED_INORDER = 0, QOS_UNRESTRICTED = 1,
        QOS_RESTRICTED_INORDER = 2, QOS_RESTRICTED = 3,
        QOS_RELIABILITY_DISABLE = 4, QOS_RELIABILITY_ENABLE = 5;
    public static final int RATE_LOW = 0, RATE_HIGH = 1;
    public static final int PRIO_LOW = 0, PRIO_MEDIUM = 1, PRIO_HIGH = 2;
    public static final int PAYLOAD_NONE = 0, PAYLOAD_BINARY = 1, PAYLOAD_JSON = 2;
    public static final int ROLE_PROVIDER = 0, ROLE_CONSUMER = 1;

    // Data-frame fragment status (sapd)
    public static final int FRAG_NONE = 0, FRAG_MIDDLE = 1, FRAG_LAST = 3;
    public static final int STARTING_SEQ = 1;

    // Service-message flags byte (first byte of every service payload; clear text).
    // SAFrameworkConnection.write: bit 0x04 = encrypted (bytes after it), 0x10 = compressed.
    public static final int MSGFLAG_ENCRYPTED = 0x04, MSGFLAG_COMPRESSED = 0x10;

    /** "maj.min" -> (maj<<8)|min, the sapd SAPServiceInfo::setVersion(maj,min) encoding. */
    public static int aspVersion(int maj, int min) { return ((maj & 0xFF) << 8) | (min & 0xFF); }
}
