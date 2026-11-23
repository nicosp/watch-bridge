package io.github.nicosp.watchbridge.simtest;

/**
 * One simulated watch generation: what it reports about itself, which decides how Watch
 * Bridge talks to it (FINDINGS §63-§66). The simulated watch takes its values from here and
 * expects Samsung's phone-side behaviour for that watch.
 *
 * Known vs assumed: no value here has been measured on a real watch yet (the project has no captures;
 * FINDINGS.md). Values marked (code) come from Samsung's phone-side code or the specs derived from it;
 * values marked (assumed) are plausible choices that exercise the code path that watch would take.
 * Replace them with the versions a real watch logs ("watch service versions", mgr_watch_info_res).
 */
public final class WatchProfile {
    public final String id, model, label;
    /** SAP peer-description version; below 773 the WSM handshake is v1 (watch starts). */
    public final int sapVersion;
    /** mgr_watch_info_res android_version (Tizen) and DeviceStatus devicePlatformVersion. */
    public final String tizen, platform;
    /** Per-app feature Messaging/ProtocolVer in the DeviceStatus (null = not listed). */
    public final String messagingProtocolVer;
    /** Health capability: protocol_version, wearable_message.message_version (null = no wearable_message), device_type. */
    public final double healthProtocol; public final Double healthMessageVersion; public final int healthDeviceType;

    private WatchProfile(String id, String model, String label, int sapVersion, String tizen, String platform, String messagingProtocolVer,
                         double healthProtocol, Double healthMessageVersion, int healthDeviceType) {
        this.id = id; this.model = model; this.label = label; this.sapVersion = sapVersion; this.tizen = tizen; this.platform = platform;
        this.messagingProtocolVer = messagingProtocolVer; this.healthProtocol = healthProtocol; this.healthMessageVersion = healthMessageVersion;
        this.healthDeviceType = healthDeviceType;
    }

    // Sources: (code) Samsung's phone-side code: health device types from the plugin's
    // shealthproviders Constants.DeviceInformation / DeviceInformationBackward, model numbers where they
    // appear in the decompiled apps. (public) the model's launch firmware or published model number.
    // (assumed) a watch-side value nothing on the phone records; chosen to exercise that generation's path.
    // SAP versions and the watch's own health capability are watch-side, so assumed for every model.
    public static final WatchProfile[] ALL = {
        // Galaxy Watch3: SM-R840 (public), Tizen 5.5 (public; "5.5.0.2" string assumed), health device type
        // 10050 (code), protocol 4.51 / message 5.03 (code: the plugin's and Samsung Health's maximums),
        // SAP 1544 (assumed: any value >= 1025 takes the same path), Messaging/ProtocolVer 3 (assumed).
        new WatchProfile("watch3", "SM-R840", "Galaxy Watch3", 1544, "5.5.0.2", "5.5.0.2", "3", 4.51, 5.03, 10050),
        // Galaxy Watch Active2: SM-R820 (public; SM-R835 LTE in code), launched on Tizen 4.0 later 5.5 (public),
        // health device type 10049 (code), protocol/message as Watch3 (assumed).
        new WatchProfile("active2", "SM-R820", "Galaxy Watch Active2", 1544, "5.5.0.1", "5.5.0.1", "3", 4.51, 5.03, 10049),
        // Galaxy Watch Active: SM-R500 (code), Tizen 4.0 (public), health device type 10046 (code),
        // message 5.01 (assumed).
        new WatchProfile("watchactive", "SM-R500", "Galaxy Watch Active", 1544, "4.0.0.7", "4.0.0.7", "2", 4.51, 5.01, 10046),
        // Galaxy Watch (2018): SM-R800 (public), Tizen 4.0 (public), health device type 10045 (code),
        // message 5.01 (assumed).
        new WatchProfile("galaxywatch", "SM-R800", "Galaxy Watch (2018)", 1544, "4.0.0.7", "4.0.0.7", "2", 4.51, 5.01, 10045),
        // Gear Sport: SM-R600 (public), launched on Tizen 3.0 (public), health device type 10041 (code, in
        // the current table, not the backward one); health 4.51 without wearable_message (assumed), which
        // exercises "message version = protocol_version"; platform below 4.0 (Gear S contact photo rows).
        new WatchProfile("gearsport", "SM-R600", "Gear Sport", 1025, "3.0.0.3", "3.0.0.3", "2", 4.51, null, 10041),
        // Gear S3: SM-R760 (code), Tizen 3.0 (public: its 2017 update; it launched on 2.3.2), health device
        // type 10038 (code, in the backward table), health protocol 4.21 without wearable_message (assumed),
        // so the older sync form.
        new WatchProfile("gears3", "SM-R760", "Gear S3", 1025, "3.0.0.2", "3.0.0.2", "2", 4.21, null, 10038),
        // Gear S2: SM-R720 (code), Tizen 2.3 (public launch firmware), health device type 10032 (code, backward
        // table), health message 4.01 (assumed; REMOTE_* names), SAP 770 (assumed; WSM v1), Messaging
        // ProtocolVer 1 (assumed: no status resends), so the legacy user agreement below Tizen 3.0.
        new WatchProfile("gears2", "SM-R720", "Gear S2", 770, "2.3.2.1", "2.3.2.1", "1", 4.01, null, 10032),
    };

    public static WatchProfile of(String id) {
        for (WatchProfile p : ALL) if (p.id.equals(id)) return p;
        return ALL[0];
    }

    public boolean wsmV1() { return sapVersion < 773; }
    /** The phone's negotiated SAP version: min(its 1025, ours) for versions 512..1024 (SapProtocol.negotiateVersion). */
    public int negotiated() { return sapVersion < 1025 && sapVersion >= 512 ? sapVersion : 1025; }
    /** Health below protocol 4.51: {"SYNC_RESPONSE":"SUCCESS_REQUEST"}, no REQUEST_DATA from the phone. */
    public boolean olderHealth() { return healthProtocol < 4.51; }
    public double healthMessage() { return healthMessageVersion != null ? healthMessageVersion : Math.min(5.03, healthProtocol); }
    public boolean tizenBelow3() { return tizen == null || tizen.startsWith("2."); }
}
