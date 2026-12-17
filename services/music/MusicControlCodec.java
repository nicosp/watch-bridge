package io.github.nicosp.watchbridge.services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Music remote control (/system/music, channel 100), as the plugin's samusic
 * provider (docs/services/music/MUSIC-CONTROL.md): plain UTF-8 JSON with "msgId";
 * every phone message carries result / reason:0 / appId. Plain send (not secure).
 */
public final class MusicControlCodec {
    public static final int CHANNEL_ID = 100;
    public static final String SUBSCRIBE_REQ = "music-mediachanged-req", MEDIA_IND = "music-mediachanged-ind",
        STATE_REQ = "music-playbackstate-req", STATE_RSP = "music-playstatechange-rsp", REMOTE_REQ = "music-remotecontrol-req",
        CAP_REQ = "capability-feature-ind", CAP_RSP = "capability-feature-rsp", GETATTR_REQ = "music-getattribute-req",
        GETATTR_RSP = "music-getattribute-rsp", SETATTR_REQ = "music-setattribute-req", SETATTR_RSP = "music-setattribute-rsp",
        VOLUME_RSP = "music-volumechange-rsp", QUEUE_REQ = "music-queue-req", QUEUE_IND = "music-queuechanged-ind",
        QUEUE_SELECT_REQ = "music-queueitemselected-req", APPCOUNT_IND = "music-appcountchanged-ind",
        APPLIST_REQ = "music-applist-req", APPLIST_RSP = "music-applist-rsp", DEVNAME_REQ = "music-devicename-req",
        DEVNAME_RSP = "music-devicename-rsp", INSTALL_REQ = "music-checkinginstallation-req",
        INSTALL_RSP = "music-checkinginstallation-rsp", SOUNDPATH_REQ = "music-getsoundpath-req", SOUNDPATH_RSP = "music-getsoundpath-rsp";
    public static final int STATE_PAUSED = 2, STATE_PLAYING = 3;
    private MusicControlCodec() {}

    public static final class QueueItem { public String id, title, artist; }
    /** Everything the watch shows; built by the phone from the active MediaController. */
    public static final class NowPlaying {
        public String appId = "", appName = "", title = "", artist = "", album = "", artJpegBase64;
        public long durationMs, positionMs; public int playbackState;      // android.media.session.PlaybackState
        public int volume, volumeMax = 15; public boolean earjack;
        /** "repeatoff" / "repeatone" / "repeatall", and "on" / "off". */
        public String repeat = "repeatoff", shuffle = "off";
        public final List<QueueItem> queue = new ArrayList<>();
        public boolean hasSession() { return appId != null && !appId.isEmpty(); }
    }

    /** Samsung SMediaMessageUtils.stateForJSON: NONE/STOPPED/PAUSED/BUFFERING/ERROR -> 2, PLAYING 3, others pass. */
    public static int wireState(int s) { return (s <= 2 || s == 6 || s == 7) ? STATE_PAUSED : s; }

    static String head(String msgId, String result, String appId) {
        return "{\"msgId\":\"" + msgId + "\",\"result\":" + q(result) + ",\"reason\":0,\"appId\":" + q(appId == null ? "" : appId);
    }
    public static byte[] media(NowPlaying n) {
        StringBuilder b = new StringBuilder(head(MEDIA_IND, "success", n.appId))
            .append(",\"index\":\"-1\",\"audioId\":\"-1\",\"title\":").append(q(n.title)).append(",\"artist\":").append(q(n.artist))
            .append(",\"album\":").append(q(n.album)).append(",\"duration\":").append(n.durationMs);
        b.append(",\"image\":").append(q(n.artJpegBase64 == null ? "" : n.artJpegBase64));   // "" without art (MUSIC-CONTROL.md)
        return u(b.append('}').toString());
    }
    public static byte[] state(NowPlaying n) {
        return u(head(STATE_RSP, "success", n.appId) + ",\"playstate\":" + wireState(n.playbackState) + ",\"position\":" + n.positionMs + "}");
    }
    public static byte[] volume(NowPlaying n) {
        return u(head(VOLUME_RSP, "success", n.appId) + ",\"volume\":" + n.volume + ",\"earjack\":" + n.earjack + "}");
    }
    public static byte[] queue(NowPlaying n) {
        StringBuilder b = new StringBuilder(head(QUEUE_IND, "success", n.appId)).append(",\"appName\":").append(q(n.appName))
            .append(",\"count\":").append(n.queue.size()).append(",\"list\":[");
        for (int i = 0; i < n.queue.size(); i++) {
            QueueItem it = n.queue.get(i); if (i > 0) b.append(',');
            b.append("{\"queueID\":").append(q(it.id)).append(",\"title\":").append(q(it.title)).append(",\"artist\":").append(q(it.artist)).append('}');
        }
        return u(b.append("]}").toString());
    }
    public static byte[] appCount(NowPlaying n) { return u(head(APPCOUNT_IND, n.hasSession() ? "true" : "false", n.appId) + "}"); }
    public static byte[] capability(NowPlaying n) {
        return u(head(CAP_RSP, "success", "") + ",\"distinct-state\":\"true\",\"warning-volumemax-state\":" + (n.volumeMax * 2 / 3)
                + ",\"volumemax-state\":" + n.volumeMax + "}");
    }
    public static byte[] getAttribute(NowPlaying n) {
        return u(head(GETATTR_RSP, "success", "") + ",\"repeat\":" + q(n.repeat) + ",\"shuffle\":" + q(n.shuffle) + ",\"volume\":" + n.volume + ",\"earjack\":" + n.earjack + "}");
    }
    public static byte[] setAttribute() { return u(head(SETATTR_RSP, "success", "") + "}"); }
    public static byte[] appList(NowPlaying n) {
        StringBuilder b = new StringBuilder("{\"msgId\":\"" + APPLIST_RSP + "\",\"result\":\"success\",\"reason\":0,\"count\":")
            .append(n.hasSession() ? 1 : 0).append(",\"list\":[");
        if (n.hasSession()) b.append("{\"appId\":").append(q(n.appId)).append(",\"appName\":").append(q(n.appName)).append('}');
        return u(b.append("]}").toString());
    }
    public static byte[] deviceName(String name) { return u(head(DEVNAME_RSP, name == null ? "Phone" : name, "") + "}"); }
    public static byte[] installation() { return u(head(INSTALL_RSP, "fail", "") + "}"); }     // no Samsung Music
    public static byte[] soundPath() { return u(head(SOUNDPATH_RSP, "success", "") + ",\"soundPath\":\"speaker\"}"); }

    /** Samsung SMediaSessionUtils.convertKeyCode -> android KeyEvent codes (0 = ignore). */
    public static int keyCode(String action) {
        if (action == null) return 0;
        switch (action) {
            case "playpause": return 85; case "play": return 126; case "pause": return 127; case "forward": return 87;
            case "backward": return 88; case "fastforward": return 90; case "rewind": return 89; case "stop": return 86;
            default: return 0;
        }
    }

    static String q(String s) { return AlarmCodec.quote(s == null ? "" : s); }
    private static byte[] u(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
