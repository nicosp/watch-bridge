import io.github.nicosp.watchbridge.services.MusicControlCodec;
import java.nio.charset.StandardCharsets;

import org.json.JSONObject;

/** MusicControlCodec against services/music/MUSIC-CONTROL.md (§1 header, §3 messages, §6 example frames). */
public class MusicControlTests {
    static int pass = 0, fail = 0;
    static void ok(String n, boolean c) { if (c) { pass++; System.out.println("  PASS " + n); } else { fail++; System.out.println("  FAIL " + n); } }
    static String s(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static JSONObject j(byte[] b) { try { return new JSONObject(s(b)); } catch (Exception e) { return null; } }
    static boolean noThrow(Runnable r) { try { r.run(); return true; } catch (Throwable t) { System.out.println("    threw " + t); return false; } }
    /** §1 common header: msgId string, result string, reason int 0, appId string. */
    static boolean header(JSONObject o, String msgId, String result, String appId) {
        try { return o != null && msgId.equals(o.get("msgId")) && result.equals(o.get("result")) && Integer.valueOf(0).equals(o.get("reason")) && appId.equals(o.get("appId")); }
        catch (Exception e) { return false; }
    }
    static MusicControlCodec.NowPlaying spotify() {
        MusicControlCodec.NowPlaying n = new MusicControlCodec.NowPlaying();
        n.appId = "com.spotify.music"; n.appName = "Spotify"; n.title = "Song"; n.artist = "Artist"; n.album = "Album"; n.durationMs = 215000; n.positionMs = 42000;
        n.playbackState = 3; n.volume = 7; n.volumeMax = 15; n.earjack = false; n.artJpegBase64 = "/9j/4AAQ..."; return n;
    }

    public static void main(String[] a) throws Exception {
        System.out.println("Constants (SMediaContracts.java):");
        ok("channel 100", MusicControlCodec.CHANNEL_ID == 100);
        ok("watch request ids", MusicControlCodec.SUBSCRIBE_REQ.equals("music-mediachanged-req") && MusicControlCodec.STATE_REQ.equals("music-playbackstate-req")
            && MusicControlCodec.REMOTE_REQ.equals("music-remotecontrol-req") && MusicControlCodec.CAP_REQ.equals("capability-feature-ind")
            && MusicControlCodec.GETATTR_REQ.equals("music-getattribute-req") && MusicControlCodec.SETATTR_REQ.equals("music-setattribute-req")
            && MusicControlCodec.QUEUE_REQ.equals("music-queue-req") && MusicControlCodec.QUEUE_SELECT_REQ.equals("music-queueitemselected-req")
            && MusicControlCodec.APPLIST_REQ.equals("music-applist-req") && MusicControlCodec.DEVNAME_REQ.equals("music-devicename-req")
            && MusicControlCodec.INSTALL_REQ.equals("music-checkinginstallation-req") && MusicControlCodec.SOUNDPATH_REQ.equals("music-getsoundpath-req"));
        ok("phone reply ids", MusicControlCodec.MEDIA_IND.equals("music-mediachanged-ind") && MusicControlCodec.STATE_RSP.equals("music-playstatechange-rsp")
            && MusicControlCodec.CAP_RSP.equals("capability-feature-rsp") && MusicControlCodec.GETATTR_RSP.equals("music-getattribute-rsp")
            && MusicControlCodec.SETATTR_RSP.equals("music-setattribute-rsp") && MusicControlCodec.VOLUME_RSP.equals("music-volumechange-rsp")
            && MusicControlCodec.QUEUE_IND.equals("music-queuechanged-ind") && MusicControlCodec.APPCOUNT_IND.equals("music-appcountchanged-ind")
            && MusicControlCodec.APPLIST_RSP.equals("music-applist-rsp") && MusicControlCodec.DEVNAME_RSP.equals("music-devicename-rsp")
            && MusicControlCodec.INSTALL_RSP.equals("music-checkinginstallation-rsp") && MusicControlCodec.SOUNDPATH_RSP.equals("music-getsoundpath-rsp"));
        ok("playstate constants paused 2, playing 3", MusicControlCodec.STATE_PAUSED == 2 && MusicControlCodec.STATE_PLAYING == 3);

        System.out.println("§6 example frames, exact:");
        MusicControlCodec.NowPlaying n = spotify();
        ok("music-mediachanged-ind", s(MusicControlCodec.media(n)).equals("{\"msgId\":\"music-mediachanged-ind\",\"result\":\"success\",\"reason\":0,\"appId\":\"com.spotify.music\",\"index\":\"-1\",\"audioId\":\"-1\",\"title\":\"Song\",\"artist\":\"Artist\",\"album\":\"Album\",\"duration\":215000,\"image\":\"/9j/4AAQ...\"}"));
        ok("music-playstatechange-rsp", s(MusicControlCodec.state(n)).equals("{\"msgId\":\"music-playstatechange-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"com.spotify.music\",\"playstate\":3,\"position\":42000}"));
        ok("music-volumechange-rsp", s(MusicControlCodec.volume(n)).equals("{\"msgId\":\"music-volumechange-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"com.spotify.music\",\"volume\":7,\"earjack\":false}"));
        ok("capability-feature-rsp (warning = max*2/3)", s(MusicControlCodec.capability(n)).equals("{\"msgId\":\"capability-feature-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"\",\"distinct-state\":\"true\",\"warning-volumemax-state\":10,\"volumemax-state\":15}"));
        ok("music-getattribute-rsp", s(MusicControlCodec.getAttribute(n)).equals("{\"msgId\":\"music-getattribute-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"\",\"repeat\":\"repeatoff\",\"shuffle\":\"off\",\"volume\":7,\"earjack\":false}"));
        ok("music-queuechanged-ind (empty queue)", s(MusicControlCodec.queue(n)).equals("{\"msgId\":\"music-queuechanged-ind\",\"result\":\"success\",\"reason\":0,\"appId\":\"com.spotify.music\",\"appName\":\"Spotify\",\"count\":0,\"list\":[]}"));
        ok("music-appcountchanged-ind true", s(MusicControlCodec.appCount(n)).equals("{\"msgId\":\"music-appcountchanged-ind\",\"result\":\"true\",\"reason\":0,\"appId\":\"com.spotify.music\"}"));
        { MusicControlCodec.NowPlaying ra = new MusicControlCodec.NowPlaying(); ra.repeat = "repeatone"; ra.shuffle = "on"; ra.volume = 4;
          ok("getattribute-rsp carries repeat and shuffle", s(MusicControlCodec.getAttribute(ra)).contains("\"repeat\":\"repeatone\",\"shuffle\":\"on\",\"volume\":4")); }
        ok("music-setattribute-rsp", s(MusicControlCodec.setAttribute()).equals("{\"msgId\":\"music-setattribute-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"\"}"));

        System.out.println("Field types and variants (§3):");
        JSONObject md = j(MusicControlCodec.media(n));
        ok("media: index/audioId are strings, duration a number (§3.2)", md != null && md.get("index") instanceof String && md.get("audioId") instanceof String && md.get("duration") instanceof Number);
        ok("media: no albumArt/artistId/albumId/favoriteStatus/playstatus keys (§3.2)", !md.has("albumArt") && !md.has("artistId") && !md.has("albumId") && !md.has("favoriteStatus") && !md.has("playstatus"));
        MusicControlCodec.NowPlaying e = new MusicControlCodec.NowPlaying();
        JSONObject me = j(MusicControlCodec.media(e));
        ok("media empty form: appId \"\", index/audioId \"-1\", texts \"\", duration 0 (§3.2)", header(me, "music-mediachanged-ind", "success", "") && "-1".equals(me.get("index"))
            && "-1".equals(me.get("audioId")) && "".equals(me.get("title")) && "".equals(me.get("artist")) && "".equals(me.get("album")) && me.getLong("duration") == 0);
        ok("state empty form: playstate 2, position 0 (§3.4)", s(MusicControlCodec.state(e)).equals("{\"msgId\":\"music-playstatechange-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"\",\"playstate\":2,\"position\":0}"));
        int[] exp = { 2, 2, 2, 3, 4, 5, 2, 2, 8, 9, 10, 11 }; boolean map = true;
        for (int i = 0; i < exp.length; i++) if (MusicControlCodec.wireState(i) != exp[i]) { map = false; System.out.println("    wireState(" + i + ")=" + MusicControlCodec.wireState(i)); }
        ok("wireState 0..11 per stateForJSON (§3.4)", map);
        n.playbackState = 6; ok("state(): BUFFERING sent as 2", j(MusicControlCodec.state(n)).getInt("playstate") == 2); n.playbackState = 3;
        n.positionMs = 10_000_000_000L; ok("position long > 2^31", j(MusicControlCodec.state(n)).getLong("position") == 10_000_000_000L); n.positionMs = 42000;
        n.earjack = true; ok("earjack is a JSON boolean (§3.7/3.9)", Boolean.TRUE.equals(j(MusicControlCodec.volume(n)).get("earjack")) && Boolean.TRUE.equals(j(MusicControlCodec.getAttribute(n)).get("earjack")));
        n.volumeMax = 25; ok("capability volumemax 25 -> warning 16", j(MusicControlCodec.capability(n)).getInt("volumemax-state") == 25 && j(MusicControlCodec.capability(n)).getInt("warning-volumemax-state") == 16);
        n.volumeMax = 0; ok("capability volumemax 0 -> warning 0, no throw", j(MusicControlCodec.capability(n)).getInt("warning-volumemax-state") == 0); n.volumeMax = 15;
        MusicControlCodec.QueueItem q1 = new MusicControlCodec.QueueItem(); q1.id = "5"; q1.title = "Next \"One\""; q1.artist = "Bé";
        MusicControlCodec.QueueItem q2 = new MusicControlCodec.QueueItem(); q2.id = "9223372036854775807"; q2.title = null; q2.artist = null;
        n.queue.add(q1); n.queue.add(q2);
        JSONObject qo = j(MusicControlCodec.queue(n));
        ok("queue: count == list length, queueID string (§3.10)", qo != null && qo.getInt("count") == 2 && qo.getJSONArray("list").length() == 2
            && "5".equals(qo.getJSONArray("list").getJSONObject(0).get("queueID")) && "9223372036854775807".equals(qo.getJSONArray("list").getJSONObject(1).get("queueID")));
        ok("queue item title/artist escaped, null -> \"\"", "Next \"One\"".equals(qo.getJSONArray("list").getJSONObject(0).getString("title"))
            && "Bé".equals(qo.getJSONArray("list").getJSONObject(0).getString("artist")) && "".equals(qo.getJSONArray("list").getJSONObject(1).getString("title")));
        ok("queue item key order queueID,title,artist", s(MusicControlCodec.queue(n)).contains("{\"queueID\":\"5\",\"title\":\"Next \\\"One\\\"\",\"artist\":\"Bé\"}"));
        n.queue.clear();
        ok("appcount: no session -> result \"false\", appId \"\" (§3.13)", s(MusicControlCodec.appCount(e)).equals("{\"msgId\":\"music-appcountchanged-ind\",\"result\":\"false\",\"reason\":0,\"appId\":\"\"}"));
        JSONObject al = j(MusicControlCodec.appList(n));
        ok("applist-rsp: no appId in header, count 1, list [{appId,appName}] (§3.14)", al != null && !al.has("appId") && "success".equals(al.get("result"))
            && Integer.valueOf(0).equals(al.get("reason")) && al.getInt("count") == 1 && "com.spotify.music".equals(al.getJSONArray("list").getJSONObject(0).getString("appId"))
            && "Spotify".equals(al.getJSONArray("list").getJSONObject(0).getString("appName")));
        ok("applist-rsp no session exact", s(MusicControlCodec.appList(e)).equals("{\"msgId\":\"music-applist-rsp\",\"result\":\"success\",\"reason\":0,\"count\":0,\"list\":[]}"));
        ok("devicename-rsp: name in result, appId \"\" (§3.14)", s(MusicControlCodec.deviceName("Pixel 9")).equals("{\"msgId\":\"music-devicename-rsp\",\"result\":\"Pixel 9\",\"reason\":0,\"appId\":\"\"}"));
        String dn = "Nico’s \"Phone\" \\ 📱 Δ";
        ok("devicename-rsp unicode/quotes intact", dn.equals(j(MusicControlCodec.deviceName(dn)).getString("result")));
        ok("devicename-rsp null name -> fallback, valid JSON", header(j(MusicControlCodec.deviceName(null)), "music-devicename-rsp", "Phone", ""));
        ok("checkinginstallation-rsp fail (no Samsung Music)", s(MusicControlCodec.installation()).equals("{\"msgId\":\"music-checkinginstallation-rsp\",\"result\":\"fail\",\"reason\":0,\"appId\":\"\"}"));
        ok("getsoundpath-rsp speaker", s(MusicControlCodec.soundPath()).equals("{\"msgId\":\"music-getsoundpath-rsp\",\"result\":\"success\",\"reason\":0,\"appId\":\"\",\"soundPath\":\"speaker\"}"));
        ok("hasSession", n.hasSession() && !e.hasSession());

        System.out.println("Round trips (metadata text survives JSON):");
        MusicControlCodec.NowPlaying u = spotify();
        u.title = "Café \"del\" Mar \\ — 日本語 🎵\n(Live)\t</b>"; u.artist = "Αλκηστις & Би"; u.album = "\u0000\u001f ";
        JSONObject ur = j(MusicControlCodec.media(u));
        ok("title/artist/album unicode, emoji, quotes, controls", ur != null && u.title.equals(ur.getString("title")) && u.artist.equals(ur.getString("artist")) && u.album.equals(ur.getString("album")));
        StringBuilder art = new StringBuilder(); for (int i = 0; i < 60000; i++) art.append("ABC/+=xyz0"); u.artJpegBase64 = art.toString();
        ok("600 KB base64 art intact", art.toString().equals(j(MusicControlCodec.media(u)).getString("image")));
        MusicControlCodec.NowPlaying nul = new MusicControlCodec.NowPlaying(); nul.appId = null; nul.appName = null; nul.title = null; nul.artist = null; nul.album = null;
        ok("null strings -> \"\" everywhere, no throw", noThrow(() -> { MusicControlCodec.media(nul); MusicControlCodec.state(nul); MusicControlCodec.queue(nul); MusicControlCodec.volume(nul); MusicControlCodec.appCount(nul); MusicControlCodec.appList(nul); })
            && header(j(MusicControlCodec.media(nul)), "music-mediachanged-ind", "success", "") && "".equals(j(MusicControlCodec.media(nul)).getString("title"))
            && !nul.hasSession() && j(MusicControlCodec.appList(nul)).getInt("count") == 0);
        ok("every builder: valid JSON with §1 header (reason int 0)", header(j(MusicControlCodec.media(n)), "music-mediachanged-ind", "success", "com.spotify.music")
            && header(j(MusicControlCodec.state(n)), "music-playstatechange-rsp", "success", "com.spotify.music")
            && header(j(MusicControlCodec.volume(n)), "music-volumechange-rsp", "success", "com.spotify.music")
            && header(j(MusicControlCodec.queue(n)), "music-queuechanged-ind", "success", "com.spotify.music")
            && header(j(MusicControlCodec.capability(n)), "capability-feature-rsp", "success", "")
            && header(j(MusicControlCodec.getAttribute(n)), "music-getattribute-rsp", "success", "")
            && header(j(MusicControlCodec.setAttribute()), "music-setattribute-rsp", "success", "")
            && header(j(MusicControlCodec.soundPath()), "music-getsoundpath-rsp", "success", ""));

        System.out.println("Remote-control key mapping (§3.5, SMediaSessionUtils.convertKeyCode):");
        ok("playpause 85, play 126, pause 127", MusicControlCodec.keyCode("playpause") == 85 && MusicControlCodec.keyCode("play") == 126 && MusicControlCodec.keyCode("pause") == 127);
        ok("forward 87 (NEXT), backward 88 (PREVIOUS)", MusicControlCodec.keyCode("forward") == 87 && MusicControlCodec.keyCode("backward") == 88);
        ok("fastforward 90, rewind 89, stop 86", MusicControlCodec.keyCode("fastforward") == 90 && MusicControlCodec.keyCode("rewind") == 89 && MusicControlCodec.keyCode("stop") == 86);
        ok("unknown / empty / null -> 0 (ignored)", MusicControlCodec.keyCode("next") == 0 && MusicControlCodec.keyCode("") == 0 && MusicControlCodec.keyCode(null) == 0
            && MusicControlCodec.keyCode("volumeup") == 0 && MusicControlCodec.keyCode(" play") == 0 && MusicControlCodec.keyCode("play\u0000") == 0);

                // MUSIC-CONTROL.md: "If there is no bitmap, the value is \"\"" and the empty form has image:"".
        { MusicControlCodec.NowPlaying np = new MusicControlCodec.NowPlaying();
          String js = new String(MusicControlCodec.media(np), StandardCharsets.UTF_8);
          ok("media without art still sends image:\"\"", js.contains(",\"image\":\"\"") && js.endsWith("}")); }
System.out.println(); System.out.println("RESULT: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
