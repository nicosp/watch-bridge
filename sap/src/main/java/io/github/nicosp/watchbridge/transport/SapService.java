package io.github.nicosp.watchbridge.transport;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A phone-side SAP service we register + advertise in capability discovery.
 * Values come from Samsung's own declarations (docs/services/SAP-REGISTRY.md, decoded
 * from the plugin's binary XML). The watch (consumer) opens connections to our
 * providers; agentId is the componentId we advertise and the acceptorId the
 * watch will address.
 */
public final class SapService {
    public final int agentId;
    /** Samsung's provider uses secureSend() (true) or plain send() (false) for this service. */
    public boolean secure;
    /** More channels opened together with channelId: rows {channelId, qosType, qosRate, qosPriority} (SAFT: 101). */
    public int[][] extraChannels = new int[0][];
    /** Consumer services: we open the connection after discovery (health). false = wait for the watch (SAFT receiver). */
    public boolean initiate = true;
    /**
     * Services the watch opens itself after a reconnect (0 = not). The phone never opens one at
     * connect; an open the phone needs within this long of discovery waits for the watch's
     * instead, and only then opens it itself. Opened from both ends at once, the watch's own
     * attempt fails and what we send around it can be lost (docs/services/health/HEALTH-WIRE.md §2,
     * docs/services/ADD-A-SERVICE.md). Samsung's phone opens these only when it has something to send.
     */
    public long watchOpensMs;
    /** How long a send waits for the watch to accept the phone's open of this service (SapConnection.OPEN_TIMEOUT_MS;
     *  a literal, as capture/decode-frames.sh compiles this file without SapConnection). */
    public long openTimeoutMs = 8000;
    public final String profile, name;
    public final int role, channelId, qosType, qosRate, qosPriority, payloadType, aspVersion, connTimeout;

    public SapService(int agentId, String profile, String name, int role, int channelId,
                      int qosType, int qosRate, int qosPriority, int payloadType, int aspVersion, int connTimeout) {
        this.agentId = agentId; this.profile = profile; this.name = name; this.role = role; this.channelId = channelId;
        this.qosType = qosType; this.qosRate = qosRate; this.qosPriority = qosPriority;
        this.payloadType = payloadType; this.aspVersion = aspVersion; this.connTimeout = connTimeout;
    }

    /** Our package — Samsung derives the provider "ALE id" from the app package. */
    public static final String PHONE_PACKAGE = "io.github.nicosp.watchbridge";

    /** Samsung SACapabilityServiceHandler.getUniqueALEId: package.hashCode() & 0xFFFF. */
    public static int aleId(String appPackage) { return appPackage.hashCode() & 0xFFFF; }

    /** Component-ID convention (SACapabilityServiceHandler.getCandidateUid): ordinary
     *  services use 256..65279 (<=255 reserved, >=65280 system, 65535 = capability).
     *  Samsung picks randomly and persists; we derive a STABLE id from profile+role
     *  (same stability without storage), avoiding collisions within our set. */
    public static final int COMPONENT_ID_MIN = 256, COMPONENT_ID_MAX = 65279;
    public static int componentId(String profile, int role, Set<Integer> taken) {
        int span = COMPONENT_ID_MAX - COMPONENT_ID_MIN + 1;
        int id = COMPONENT_ID_MIN + Math.floorMod((profile + "#" + role).hashCode(), span);
        while (taken.contains(id)) id = (id == COMPONENT_ID_MAX) ? COMPONENT_ID_MIN : id + 1;
        taken.add(id);
        return id;
    }

    /** The capability-discovery service itself (sapd capabilityagent.cc). */
    public static SapService capability(int role) {
        return new SapService(SapProtocol.CAP_AGENT_ID, SapProtocol.CAP_PROFILE,
            role == SapProtocol.ROLE_PROVIDER ? "CapabilityAgentProvider" : "CapabilityAgentConsumer",
            role, SapProtocol.CAP_CHANNEL, SapProtocol.QOS_RESTRICTED, SapProtocol.RATE_HIGH,
            SapProtocol.PRIO_HIGH, SapProtocol.PAYLOAD_BINARY, 1, 0);
    }

    /** The services Watch Bridge implements, with Samsung's declared QoS. */
    public static List<SapService> defaults() {
        int P = SapProtocol.ROLE_PROVIDER, C = SapProtocol.ROLE_CONSUMER;
        int REL = SapProtocol.QOS_RELIABILITY_ENABLE, NOREL = SapProtocol.QOS_RELIABILITY_DISABLE;
        int L = SapProtocol.RATE_LOW, H = SapProtocol.RATE_HIGH, PL = SapProtocol.PRIO_LOW, PH = SapProtocol.PRIO_HIGH;
        int BIN = SapProtocol.PAYLOAD_BINARY, JSON = SapProtocol.PAYLOAD_JSON;
        Set<Integer> t = new HashSet<>();
        List<SapService> s = new ArrayList<>();
        s.add(new SapService(componentId("/system/hostmanager", P, t), "/system/hostmanager", "HostManager", P, 103, NOREL, L, PH, JSON, SapProtocol.aspVersion(1, 0), 0));
        s.add(new SapService(componentId("/system/NotificationService", P, t), "/system/NotificationService", "NotificationService", P, 104, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/callhandler", P, t), "/system/callhandler", "callhandler", P, 104, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/fmp", P, t), "/system/fmp", "fmp_provider", P, 103, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/musictransfer", P, t), "/system/musictransfer", "musictransfer_provider", P, 1001, REL, H, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        // Samsung's declarations (plugin res/XpG.xml): all reliable, low rate / low priority
        s.add(new SapService(componentId("/system/weather2", P, t), "/system/weather2", "Weather", P, 109, REL, L, PL, BIN, SapProtocol.aspVersion(1, 0), 0));
        s.add(new SapService(componentId("/system/alarm", P, t), "/system/alarm", "alarm_provider", P, 100, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/calendar", P, t), "/system/calendar", "calendar_provider", P, 101, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/music", P, t), "/system/music", "music_provider", P, 100, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        // web proxy: the watch sends on 501, the phone on 502 (sawebproxy); the watch opens both
        s.add(new SapService(componentId("/system/webproxy", P, t), "/system/webproxy", "SAWebProxy", P, 502, REL, L, PL, BIN, SapProtocol.aspVersion(2, 1), 0));
        // SAP file transfer: sender = provider (we initiate), receiver = consumer (the watch initiates). ch 100 ctrl + 101 data.
        SapService ftp = new SapService(componentId("/system/filetransfer", P, t), "/system/filetransfer", "SAFTProvider", P, 100, REL, L, PH, BIN, SapProtocol.aspVersion(2, 0), 0);
        SapService ftc = new SapService(componentId("/system/filetransfer", C, t), "/system/filetransfer", "SAFTConsumer", C, 100, REL, L, PH, BIN, SapProtocol.aspVersion(2, 0), 0);
        ftp.extraChannels = new int[][]{ { 101, REL, L, PL } }; ftc.extraChannels = new int[][]{ { 101, REL, L, PL } }; ftc.initiate = false;
        s.add(ftp); s.add(ftc);
        // voice memo: replies on 2738; all five declared channels (XpG.xml) advertised
        SapService vm = new SapService(componentId("/system/voicememo", P, t), "/system/voicememo", "VoiceMemo", P, 2738, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0);
        vm.extraChannels = new int[][]{ { 107, REL, L, PH }, { 108, REL, H, PL }, { 3737, REL, H, PH }, { 7373, REL, H, PH } };
        s.add(vm);
        s.add(new SapService(componentId("/app/gallery/transfer", P, t), "/app/gallery/transfer", "gallerytransfer_provider", P, 4444, REL, H, PL, BIN, SapProtocol.aspVersion(3, 0), 0));
        s.add(new SapService(componentId("/app/gallery/receiver", P, t), "/app/gallery/receiver", "SAGalleryReceiverService", P, 4444, REL, H, PL, BIN, SapProtocol.aspVersion(2, 1), 0));
        s.add(new SapService(componentId("/system/b2contacts", P, t), "/system/b2contacts", "b2_contacts_provider", P, 109, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/reminder", P, t), "/system/reminder", "reminder_provider", P, 103, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/app/minimessage", P, t), "/app/minimessage", "MiniMessage", P, 674, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/lbs-server", P, t), "/system/lbs-server", "lbsserver_provider", P, 169, REL, L, PH, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/system/context", P, t), "/system/context", "contextProvider", P, 100, REL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        s.add(new SapService(componentId("/wearable/cameracontrol", P, t), "/wearable/cameracontrol", "cameracontrol", P, 127, REL, L, PL, BIN, SapProtocol.aspVersion(1, 0), 0));
        // Samsung's choice per provider (plugin: count of send() vs secureSend()); hostmanager is per message.
        for (SapService x : s) x.secure = false;
        // Bluetooth connection manager "feature exchange" (docs/services/bcm/BCMSERVICE.md): we consume and
        // open it; a real Watch3 asks for it in discovery and waits. Plugin: ch 222, unreliable, high priority, v2.
        SapService bcm = new SapService(componentId("/system/bcmservice", C, t), "/system/bcmservice", "bcmservice", C, 222, NOREL, L, PH, BIN, SapProtocol.aspVersion(2, 0), 0);
        bcm.secure = false; s.add(bcm);
        s.add(new SapService(componentId("/system/watch_pedometer", C, t), "/system/watch_pedometer", "pedometer", C, 999, NOREL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        // ECG (docs/services/ecg/ECG.md): the watch's ECG app provides, we consume and open the connection
        // (Samsung Health Monitor's res/xml/accessoryservices.xml). WatchService leaves it out unless ECG is on.
        s.add(new SapService(componentId("/app/health/samd/ecg", C, t), "/app/health/samd/ecg", "health.samd.ecg", C, 992, NOREL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        // Blood pressure (docs/services/bp/BP.md, beta): the same app's other service. WatchService leaves it out unless BP is on.
        s.add(new SapService(componentId("/app/health/samd/bp", C, t), "/app/health/samd/bp", "health.samd.bp", C, 991, NOREL, L, PL, BIN, SapProtocol.aspVersion(2, 0), 0));
        for (SapService x : s) if (x.profile.equals("/system/watch_pedometer") || x.profile.startsWith("/app/health/samd/")) x.secure = true;   // health, ECG, BP: secureSend
        // The Watch3 opens these itself after every reconnect (see watchOpensMs): within seconds when it
        // was already on, but after a cold boot health came 22 s after the link (2026-12-12), so wait 30 s.
        // Health collided with ours and reset; ECG/BP's failed with CONNECTION_IN_PROGRESS; contacts is
        // opened by the phone only when a change waits for the watch.
        for (SapService x : s) if (x.profile.equals("/system/watch_pedometer") || x.profile.startsWith("/app/health/samd/")
                || x.profile.equals("/system/b2contacts")) x.watchOpensMs = 30_000;
        // The Watch3's health service took 11 s to accept the phone's open on a real phone
        // (2026-12-12, FINDINGS §72): with 8 s the phone gave up, closed the late accept, and the
        // watch refused the retries.
        for (SapService x : s) if (x.profile.equals("/system/watch_pedometer")) x.openTimeoutMs = 30_000;
        return s;
    }
}
