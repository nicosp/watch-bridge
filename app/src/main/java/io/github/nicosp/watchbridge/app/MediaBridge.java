package io.github.nicosp.watchbridge.app;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.KeyEvent;

import io.github.nicosp.watchbridge.services.MusicControlCodec;
import io.github.nicosp.watchbridge.services.MusicControlCodec.NowPlaying;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Music remote control (docs/services/music/MUSIC-CONTROL.md) on the public API:
 * MediaSessionManager.getActiveSessions (allowed because we are a notification
 * listener), MediaController for state + commands. Pushes only while the watch is
 * subscribed (music-mediachanged-req value=true), as Samsung.
 */
final class MediaBridge {
    private static final String TAG = "MediaBridge";
    private static final int ART_MAX = 320, ART_QUALITY = 50;      // Samsung: longest side 320, JPEG q50, NO_WRAP
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static MediaController active;
    private static volatile boolean subscribed;
    private static int savedVolume = -1;
    /** Repeat and shuffle as last set from the watch: Android's MediaController can't read them back. */
    private static String repeat = "repeatoff", shuffle = "off";
    // AndroidX MediaSessionCompat / Media3 sessions take these custom actions (what MediaControllerCompat sends)
    private static final String SET_REPEAT = "android.support.v4.media.session.action.SET_REPEAT_MODE",
        REPEAT_ARG = "android.support.v4.media.session.action.ARGUMENT_REPEAT_MODE",
        SET_SHUFFLE = "android.support.v4.media.session.action.SET_SHUFFLE_MODE",
        SHUFFLE_ARG = "android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE";
    private static String lastArtKey; private static String lastArt;

    private MediaBridge() {}

    private static final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { push(true, true, false, false); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { push(false, true, false, false); }
        @Override public void onQueueChanged(List<MediaSession.QueueItem> q) { push(false, false, true, false); }
        @Override public void onAudioInfoChanged(MediaController.PlaybackInfo i) { push(false, false, false, true); }
        @Override public void onSessionDestroyed() { main.post(() -> refresh(WatchService.appContext())); }
    };
    private static final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = l -> main.post(() -> {
        MediaController before = active; refresh(WatchService.appContext());
        if (before != active) { NowPlaying n = snapshot(WatchService.appContext()); send(MusicControlCodec.appCount(n)); push(true, true, true, true); }
    });

    /** Called when our notification listener connects (needed for getActiveSessions). */
    static void start(Context ctx) {
        main.post(() -> {
            try {
                MediaSessionManager m = ctx.getSystemService(MediaSessionManager.class);
                m.addOnActiveSessionsChangedListener(sessionsChanged, new ComponentName(ctx, PhoneNotificationListener.class), main);
                refresh(ctx);
            } catch (SecurityException e) { Log.w(TAG, "needs notification access: " + e.getMessage()); }
        });
    }

    private static void refresh(Context ctx) {
        if (ctx == null) return;
        MediaController pick = null;
        try {
            List<MediaController> list = ctx.getSystemService(MediaSessionManager.class)
                    .getActiveSessions(new ComponentName(ctx, PhoneNotificationListener.class));
            for (MediaController c : list) {                    // prefer the one that's playing
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { pick = c; break; }
            }
            if (pick == null && !list.isEmpty()) pick = list.get(0);
        } catch (SecurityException e) { Log.w(TAG, "no notification access: " + e.getMessage()); }
        if (pick == active || (pick != null && active != null && pick.getSessionToken().equals(active.getSessionToken()))) return;
        if (active != null) active.unregisterCallback(cb);
        active = pick; repeat = "repeatoff"; shuffle = "off";           // a new player: unknown, report off
        if (active != null) active.registerCallback(cb, main);
    }

    static void setSubscribed(boolean on) { Log.i(TAG, "watch " + (on ? "subscribed to" : "unsubscribed from") + " now playing"); subscribed = on; if (on) main.post(() -> refresh(WatchService.appContext())); }

    /** Build the now-playing state (callable from any thread). */
    static NowPlaying snapshot(Context ctx) {
        NowPlaying n = new NowPlaying();
        AudioManager am = ctx == null ? null : ctx.getSystemService(AudioManager.class);
        MediaController c = active;
        if (am != null) {
            n.volumeMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            n.volume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_USB_HEADSET) n.earjack = true;
            }
        }
        if (c == null) return n;
        n.repeat = repeat; n.shuffle = shuffle;
        n.appId = c.getPackageName();
        try { n.appName = ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(n.appId, 0)).toString(); }
        catch (Exception e) { n.appName = n.appId; }
        MediaController.PlaybackInfo pi = c.getPlaybackInfo();
        if (pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) { n.volume = pi.getCurrentVolume(); n.volumeMax = pi.getMaxVolume(); }
        MediaMetadata m = c.getMetadata();
        if (m != null) {
            n.title = str(m, MediaMetadata.METADATA_KEY_TITLE); n.artist = str(m, MediaMetadata.METADATA_KEY_ARTIST);
            if (n.artist.isEmpty()) n.artist = str(m, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            n.album = str(m, MediaMetadata.METADATA_KEY_ALBUM); n.durationMs = Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
            n.artJpegBase64 = art(m, n.appId + "|" + n.title + "|" + n.album);
        }
        PlaybackState s = c.getPlaybackState();
        if (s != null) { n.playbackState = s.getState(); n.positionMs = Math.max(0, s.getPosition()); }
        List<MediaSession.QueueItem> q = c.getQueue();
        if (q != null) for (MediaSession.QueueItem it : q) {
            MusicControlCodec.QueueItem x = new MusicControlCodec.QueueItem();
            x.id = String.valueOf(it.getQueueId());
            x.title = it.getDescription().getTitle() == null ? "" : it.getDescription().getTitle().toString();
            x.artist = it.getDescription().getSubtitle() == null ? "" : it.getDescription().getSubtitle().toString();
            n.queue.add(x);
            if (n.queue.size() >= 50) break;                     // keep the message small
        }
        return n;
    }

    static void key(Context ctx, int keyCode, boolean down) {
        KeyEvent e = new KeyEvent(down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keyCode);
        MediaController c = active;
        if (c != null) c.dispatchMediaButtonEvent(e);
        else ctx.getSystemService(AudioManager.class).dispatchMediaKeyEvent(e);
    }

    static void volume(Context ctx, String mute, String dir) {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        MediaController c = active;
        int target = -1;
        if ("on".equals(mute)) {                                     // a second "on" mustn't save 0 as the level to restore
            int now = currentVolume(c, am); if (now > 0) savedVolume = now;
            setVol(c, am, 0); target = 0;
        } else if ("off".equals(mute)) { target = savedVolume > 0 ? savedVolume : 1; setVol(c, am, target); savedVolume = -1; }
        // the watch picks mute on/off from the last volume it heard: tell it the new level at once
        // (Watch3, 2026-12-11: two taps 0.6 s apart both sent "on" while the report was still waiting)
        if (target >= 0) pushVolume(target);
        int d = "up".equals(dir) ? AudioManager.ADJUST_RAISE : "down".equals(dir) ? AudioManager.ADJUST_LOWER : 0;
        if (d != 0) { if (c != null) c.adjustVolume(d, AudioManager.FLAG_SHOW_UI); else am.adjustStreamVolume(AudioManager.STREAM_MUSIC, d, AudioManager.FLAG_SHOW_UI); }
        // a session's adjustVolume takes effect a moment later: reading it at once gave the old value
        // (Watch3, 2026-12-10: the first "up" answered 5, the next 6, …), so report it after a short wait
        main.postDelayed(() -> push(false, false, false, true), 300);
    }
    private static int currentVolume(MediaController c, AudioManager am) {
        MediaController.PlaybackInfo pi = c == null ? null : c.getPlaybackInfo();
        if (pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return pi.getCurrentVolume();
        return am.getStreamVolume(AudioManager.STREAM_MUSIC);
    }
    /** The volume report with a level we already know (the change itself may land a moment later). */
    private static void pushVolume(int level) {
        if (!subscribed) return;
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        NowPlaying n = snapshot(ctx); n.volume = level;
        send(MusicControlCodec.volume(n));
    }
    private static void setVol(MediaController c, AudioManager am, int v) {
        if (c != null) c.setVolumeTo(v, AudioManager.FLAG_SHOW_UI); else am.setStreamVolume(AudioManager.STREAM_MUSIC, v, AudioManager.FLAG_SHOW_UI);
    }

    /** Samsung does this only for Samsung Music; any AndroidX or Media3 player takes the standard actions. */
    static void repeatShuffle(String r, String sh) {
        MediaController c = active; if (c == null) return;
        int rm = "repeatoff".equals(r) ? 0 : "repeatone".equals(r) ? 1 : "repeatall".equals(r) ? 2 : -1;
        if (rm >= 0) {
            Bundle b = new Bundle(); b.putInt(REPEAT_ARG, rm);
            c.getTransportControls().sendCustomAction(SET_REPEAT, b); repeat = r;
            Log.i(TAG, "watch: repeat " + r);
        }
        int sm = "off".equals(sh) ? 0 : "on".equals(sh) ? 1 : -1;
        if (sm >= 0) {
            Bundle b = new Bundle(); b.putInt(SHUFFLE_ARG, sm);
            c.getTransportControls().sendCustomAction(SET_SHUFFLE, b); shuffle = sh;
            Log.i(TAG, "watch: shuffle " + sh);
        }
    }

    static void selectQueueItem(String id) {
        MediaController c = active;
        try { if (c != null && id != null) c.getTransportControls().skipToQueueItem(Long.parseLong(id)); } catch (NumberFormatException ignored) {}
    }

    private static void push(boolean media, boolean state, boolean queue, boolean volume) {
        if (!subscribed) return;
        Context ctx = WatchService.appContext(); if (ctx == null) return;
        NowPlaying n = snapshot(ctx);
        if (media) Log.i(TAG, "now playing -> watch: " + (n.hasSession() ? "\"" + n.title + "\" by " + n.artist + " in " + n.appName : "nothing"));
        if (state) Log.i(TAG, "playback state -> watch: " + n.playbackState);
        if (media) send(MusicControlCodec.media(n));
        if (state) send(MusicControlCodec.state(n));
        if (queue) send(MusicControlCodec.queue(n));
        if (volume) send(MusicControlCodec.volume(n));
    }
    private static void send(byte[] msg) {
        ServiceChannel ch = WatchService.musicChannel();
        if (ch == null) return;
        try { ch.send(msg); } catch (Exception e) { Log.d(TAG, "push: " + e.getMessage()); }
    }

    private static String art(MediaMetadata m, String key) {
        if (key.equals(lastArtKey)) return lastArt;                 // same track: reuse
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        String out = null;
        if (b != null) {
            float k = Math.min(1f, (float) ART_MAX / Math.max(b.getWidth(), b.getHeight()));
            Bitmap s = k < 1f ? Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true) : b;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            s.compress(Bitmap.CompressFormat.JPEG, ART_QUALITY, o);
            out = Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
        }
        lastArtKey = key; lastArt = out;
        return out;
    }
    private static String str(MediaMetadata m, String k) { CharSequence v = m.getText(k); return v == null ? "" : v.toString(); }
}
