package io.github.nicosp.watchbridge.simtest;

/**
 * One simulated watch generation: what it reports about itself, which decides how Watch
 * Bridge talks to it (FINDINGS §63-§66). The simulated watch takes its values from here and
 * expects Samsung's phone-side behaviour for that watch.
 *
 * Known vs assumed: the project has captures only of a Watch3. Values marked (known) come from
 * Samsung's code or specs; values marked (assumed) are plausible choices that exercise the code
 * path an older watch would take, not measurements. Replace them when real captures arrive.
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

    public static final WatchProfile[] ALL = {
        // Watch3: the reference (known from the plugin and the Watch3-era specs).
        new WatchProfile("watch3", "SM-R840", "Galaxy Watch3", 1544, "5.5.0.2", "5.5.0.2", "3", 4.51, 5.03, 10050),
        // Active2 and Galaxy Watch: same services as Watch3 (§64). Health message 5.01 and Tizen 4.0 (assumed)
        // vary the message version and platform paths.
        new WatchProfile("active2", "SM-R820", "Galaxy Watch Active2", 1544, "5.5.0.1", "5.5.0.1", "3", 4.51, 5.03, 10050),
        new WatchProfile("galaxywatch", "SM-R800", "Galaxy Watch (2018)", 1544, "4.0.0.7", "4.0.0.7", "2", 4.51, 5.01, 10050),
        // Gear S3 on Tizen 3.0 (assumed firmware): platform below 4.0 (Gear S contact photo rows), health below
        // protocol 4.51 without wearable_message (assumed), so the older sync form.
        new WatchProfile("gears3", "SM-R760", "Gear S3", 1025, "3.0.0.2", "3.0.0.2", "2", 4.21, null, 10038),
        // Gear S2 on Tizen 2.3 (known launch firmware): device type 10032 (known, Samsung Health), health
        // message version 4.01 (REMOTE_* names), SAP version 770 (assumed) so WSM v1, Messaging ProtocolVer 1
        // (assumed: no status resends), legacy user agreement below Tizen 3.0.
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
