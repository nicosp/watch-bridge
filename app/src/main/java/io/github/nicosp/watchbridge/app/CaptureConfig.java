package io.github.nicosp.watchbridge.app;

/**
 * SINGLE SOURCE OF TRUTH for every value that must come from a real-watch capture
 * (capture/ -> out/DETAILS.md). The whole app is wired and buildable now; after
 * one capture session you edit ONLY this file, rebuild, and it is live.
 *
 * Each field says exactly which DETAILS.md line fills it. Defaults are the best
 * current guess from static RE — good enough to build and to start a connection,
 * not guaranteed on the wire until confirmed.
 */
public final class CaptureConfig {
    private CaptureConfig() {}

    /** The values below are confirmed: a real Galaxy Watch3 connected and worked with them (FINDINGS
     *  §71, §72). While false, the app logs that it is using unconfirmed defaults. */
    public static final boolean CAPTURED = true;

    // --- DETAILS.md §1: peer description / authMode -------------------------
    // Where to read version+authMode in the peer-description frame, and whether
    // to force a value if parsing is uncertain. -1 = parse from the frame.
    public static final int FORCE_AUTH_MODE = -1;     // set 0 or 3 from DETAILS.md if parsing is unclear
    public static final int PEER_VERSION_OFFSET = 1;   // informational: version parsed structurally (u16 @1)
    public static final int PEER_AUTHMODE_OFFSET = -1; // -1 = Samsung behaviour: classic peer desc has no authMode -> secure
    /** Post-auth length-field size: -1 auto = 2 (classic flavour never exchanges CSDU; Samsung uses 65531 > 256). Override only if a capture disagrees. */
    public static final int LENGTH_SIZE_OVERRIDE = -1;

    // --- DETAILS.md §3: service-connection channel ids + profile id strings --
    // channel ids are already known from code (SERVICES.md D); the profile-id
    // STRINGS that pair with them in SERVICE_CONNECTION_CREATION are TODO(capture).
    public static final int    NOTIFICATION_CHANNEL_ID = 104;      // STATIC: SAP registry (res/XpG.xml)
    public static final String NOTIFICATION_PROFILE_ID = "/system/NotificationService"; // STATIC
    public static final String CALL_PROFILE_ID         = "/system/callhandler";  // STATIC, ch 104
    public static final String FINDPHONE_PROFILE_ID    = "/system/fmp";          // STATIC, ch 103
    public static final String MEDIA_MUSIC_PROFILE_ID  = "/system/musictransfer"; // STATIC, ch 1001

    // --- DETAILS.md §2: call-control command integer codes -------------------
    // The watch sends these as call_control_command: confirm the mapping.
    // Call buttons: no numeric codes exist (plugin sacallhandler) - see services/call/SaCallCodec.

    // --- notification JSON schema: field names are in NotificationCodec; a
    //     capture confirms them. Nothing to set here unless they differ.

    /** Human summary for logs. */
    public static String status() {
        return CAPTURED ? "confirmed with a real watch" :
            "USING UNCONFIRMED DEFAULTS — run capture/ and fill CaptureConfig (see out/DETAILS.md)";
    }

    /** Play Samsung Health's role (docs/services/health/SHEALTH-SIDE.md): report it installed
     *  (versionCode 6241031) and run the full history sync. false = daily summary only. */
    public static final boolean HEALTH_REPORT_SHEALTH_INSTALLED = true;
}
