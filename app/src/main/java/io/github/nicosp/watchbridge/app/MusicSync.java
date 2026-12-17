package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import io.github.nicosp.watchbridge.services.MusicTransferCodec;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.util.*;

/**
 * Music auto-sync (MUSIC-TRANSFER.md A.3.3): the watch keeps a copy of one folder the user picked.
 * The watch runs it only while it charges (above 14 %): it asks for the list, deletes the synced
 * tracks no longer in it, and asks for the ones it lacks. Only tracks it synced this way are ever
 * deleted; songs sent by hand stay. The watch matches tracks by file name, so a name that appears
 * twice in the folder is sent once.
 */
final class MusicSync {
    private static final String TAG = "MusicSync", PREF = "music_sync", KEY_TREE = "tree";
    /** As Samsung's auto-sync: these formats, at most 900 tracks. */
    private static final Set<String> FORMATS = Set.of("mp3", "m4a", "aac", "ogg", "wma");
    private static final int MAX = 900, DEPTH = 4;
    /** The phone path the watch is told (its identity key; the watch keeps only the file name). */
    private static final String KEY_DIR = "/storage/emulated/0/Music/";
    private MusicSync() {}

    static final class Entry { Uri uri; String name, filename; long size; }

    private static SharedPreferences p(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }
    static Uri folder(Context c) { String s = p(c).getString(KEY_TREE, null); return s == null ? null : Uri.parse(s); }
    static boolean on(Context c) { return folder(c) != null; }

    /** The folder's name for the screen, or null when sync is off. */
    static String folderName(Context c) {
        Uri t = folder(c); if (t == null) return null;
        String id = DocumentsContract.getTreeDocumentId(t);
        int i = id.lastIndexOf(':');
        String path = i >= 0 ? id.substring(i + 1) : id;
        return path.isEmpty() ? id : path;
    }

    /** Keep this folder on the watch (from ACTION_OPEN_DOCUMENT_TREE), then tell the watch. */
    static void choose(Context c, Uri tree) {
        c.getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Uri old = folder(c);
        p(c).edit().putString(KEY_TREE, tree.toString()).apply();
        if (old != null && !old.equals(tree)) release(c, old);
        announce(c);
    }

    /** Stop syncing. Tracks already on the watch stay there, as with Samsung's switch. */
    static void off(Context c) {
        Uri old = folder(c);
        p(c).edit().remove(KEY_TREE).apply();
        if (old != null) release(c, old);
        ServiceChannel ch = WatchService.channelFor(WatchRouter.P_MUSIC);
        if (ch != null) send(ch, MusicTransferCodec.settingInd(false));
    }

    private static void release(Context c, Uri tree) {
        try { c.getContentResolver().releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
    }

    /** Tell a connected watch that sync is on and what the list is now (setting-ind, then start-ind). */
    static boolean announce(Context c) {
        ServiceChannel ch = WatchService.channelFor(WatchRouter.P_MUSIC);
        if (ch == null || !on(c)) return false;
        new Thread(() -> {
            send(ch, MusicTransferCodec.settingInd(true));
            send(ch, MusicTransferCodec.start(false, tracks(scan(c))));
        }, "music-sync").start();
        return true;
    }

    /** The start-rsp for the watch's start-req. */
    static byte[] startRsp(Context c) { return MusicTransferCodec.start(true, tracks(scan(c))); }

    /** The watch asked for these (its send-req): send the ones still in the folder. */
    static void requested(Context c, List<String> filenames) {
        Map<String, Entry> byKey = new HashMap<>();
        for (Entry e : scan(c)) byKey.put(e.filename, e);
        List<Entry> want = new ArrayList<>();
        for (String f : filenames) { Entry e = byKey.get(f); if (e != null) want.add(e); }
        Log.i(TAG, "watch asked for " + filenames.size() + " tracks, " + want.size() + " still in the folder");
        if (!want.isEmpty()) MediaPush.sendSynced(c, want);
    }

    static List<MusicTransferCodec.Track> tracks(List<Entry> l) {
        List<MusicTransferCodec.Track> out = new ArrayList<>();
        for (Entry e : l) out.add(new MusicTransferCodec.Track(e.filename, e.name.replaceAll("\\.[^.]*$", ""), e.size, 0));
        return out;
    }

    /** The folder's tracks (subfolders too), sorted by name, each file name once. Empty when off or unreadable. */
    static List<Entry> scan(Context c) {
        Uri tree = folder(c); List<Entry> out = new ArrayList<>();
        if (tree == null) return out;
        Set<String> names = new HashSet<>();
        try { walk(c, tree, DocumentsContract.getTreeDocumentId(tree), 0, names, out); }
        catch (Exception e) { Log.w(TAG, "folder unreadable: " + e); }
        out.sort(Comparator.comparing(e -> e.name.toLowerCase(Locale.ROOT)));
        return out;
    }
    private static void walk(Context c, Uri tree, String doc, int depth, Set<String> names, List<Entry> out) {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc);
        List<String> dirs = new ArrayList<>();
        try (Cursor k = c.getContentResolver().query(kids, new String[]{ DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE }, null, null, null)) {
            while (k != null && k.moveToNext() && out.size() < MAX) {
                String id = k.getString(0), name = k.getString(1), mime = k.getString(2); long size = k.isNull(3) ? 0 : k.getLong(3);
                if (name == null || name.startsWith(".")) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) { dirs.add(id); continue; }
                int dot = name.lastIndexOf('.');
                if (dot < 0 || !FORMATS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT)) || size <= 0) continue;
                if (!names.add(name.toLowerCase(Locale.ROOT))) { Log.i(TAG, "same file name twice, sent once: " + name); continue; }
                Entry e = new Entry(); e.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id); e.name = name; e.size = size; e.filename = KEY_DIR + name;
                out.add(e);
            }
        }
        if (depth < DEPTH) for (String d : dirs) { if (out.size() >= MAX) break; walk(c, tree, d, depth + 1, names, out); }
    }

    private static void send(ServiceChannel ch, byte[] b) {
        try { ch.send(b); } catch (Exception e) { Log.w(TAG, "send: " + e); }
    }
}
