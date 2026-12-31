package io.github.nicosp.watchbridge.app;

import android.Manifest;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds;
import android.util.Base64;
import android.util.Log;

import io.github.nicosp.watchbridge.services.ContactsCodec;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.Saft;
import io.github.nicosp.watchbridge.services.WatchRouter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Phone contacts for the watch (/system/b2contacts), as SAContactB2ContactProviderImpl on a
 * non-Samsung phone (spec: docs/services/CONTACTS.md). Bulk data goes as files over SAFT;
 * state = {last contact_last_updated_timestamp, raw-contact ids the watch has}, committed when a
 * file is queued (as Samsung).
 */
final class ContactsBridge {
    private static final String TAG = "ContactsBridge";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "contacts")),
        SEND = Executors.newSingleThreadExecutor(r -> new Thread(r, "contacts-send"));
    private static volatile boolean crypt = true, synced;
    private static HandlerThread obsThread; private static Handler obsHandler; private static ContentObserver observer;
    private ContactsBridge() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("contacts", Context.MODE_PRIVATE); }
    static void setCrypt(boolean c) { crypt = c; }

    /** Per-watch AES-256 key: kept for the same watch, regenerated for a different one (Impl:650-677). */
    static byte[] key(Context ctx) {
        String addr = WatchService.connectedAddress(); SharedPreferences p = prefs(ctx);
        String k = p.getString("key", null), owner = p.getString("key_owner", null);
        if (k != null && addr == null) return Base64.decode(k, Base64.NO_WRAP);   // no watch right now: keep the key
        if (k == null || addr == null || !addr.equals(owner)) {
            byte[] nk = new byte[32]; new SecureRandom().nextBytes(nk);
            p.edit().putString("key", Base64.encodeToString(nk, Base64.NO_WRAP)).putString("key_owner", addr).apply();
            if (addr != null && !addr.equals(owner)) resetState(ctx);
            return nk;
        }
        return Base64.decode(k, Base64.NO_WRAP);
    }
    /**
     * True once the watch has shown it read the key: it asks for a resume or an initial sync only
     * after the key (its log: "crypt key received", then its requests). Files go only then, as in
     * Samsung's app, which sends files only on an open connection and opens one first. A key sent
     * within about a second of the watch starting its contacts app can't be decrypted there; the
     * app gets an empty message and every file after it fails ("decryptData failed"). With no
     * request after the key, it is sent again (docs/services/CONTACTS.md §1.3).
     */
    private static volatile boolean keyRead;
    private static final int KEY_CHECK_MS = 2000, KEY_TRIES = 3;
    private static final Handler TIMER = new Handler(Looper.getMainLooper());

    static void connected(Context ctx) {
        startObserver(ctx);
        keyRead = false; checkKey(1);
    }
    private static void checkKey(int attempt) {
        TIMER.postDelayed(() -> {
            if (keyRead || WatchService.connectedAddress() == null) return;
            if (attempt > KEY_TRIES) { Log.w(TAG, "the watch has not asked for contacts after the key"); return; }
            Log.i(TAG, "no request from the watch after the key: sending it again");
            WatchService.contactsKeyAgain(); checkKey(attempt + 1);
        }, KEY_CHECK_MS);
    }
    static void closed() { keyRead = false; }
    private static void keyRead() { if (!keyRead) Log.i(TAG, "the watch read the key"); keyRead = true; }
    static void disconnected() { synced = false; lastBuddies = null; }

    // ------------------------------------------------------------------ sync entry points
    static void initialSync(Context ctx) {
        keyRead();
        WORK.execute(() -> {
            if (!allowed(ctx)) return;
            resetState(ctx); dropPending(ctx);                                  // Samsung: cancel queue + delete pending files
            try { Delta d = delta(ctx, true); queue(ctx, d); synced = true; Log.i(TAG, "initial sync: " + d.insert.size() + " raw contacts"); }
            catch (Exception e) { Log.w(TAG, "initial sync: " + e); }
        });
    }
    /** @return true if the same watch as last time (then a delta follows). */
    static boolean resume(Context ctx) {
        String addr = WatchService.connectedAddress(), last = prefs(ctx).getString("watch", null);
        keyRead();
        if (addr == null || !addr.equals(last)) return false;
        WORK.execute(() -> { if (!allowed(ctx)) return; try { resendPending(ctx); queue(ctx, delta(ctx, false)); synced = true; } catch (Exception e) { Log.w(TAG, "resume: " + e); } });
        return true;
    }
    static void reset(Context ctx) { WORK.execute(() -> resetState(ctx)); }
    private static void resetState(Context ctx) { prefs(ctx).edit().remove("last_ts").remove("ids").putString("watch", WatchService.connectedAddress()).apply(); }
    private static boolean allowed(Context ctx) {
        if (!Features.enabled(ctx, WatchRouter.P_CONTACTS)) return false;
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { Log.w(TAG, "READ_CONTACTS not granted"); return false; }
        return true;
    }

    /** Live changes while connected: 2 s debounce, then a delta (Samsung's DATA_CHANGED path). */
    private static synchronized void startObserver(Context ctx) {
        if (observer != null) return;
        if (obsHandler == null) { obsThread = new HandlerThread("contacts-obs"); obsThread.start(); obsHandler = new Handler(obsThread.getLooper()); }
        Runnable run = () -> {
            if (WatchService.connectedAddress() == null) return;
            if (synced) WORK.execute(() -> { try { queue(ctx, delta(ctx, false)); } catch (Exception e) { Log.w(TAG, "delta: " + e); } });
            WORK.execute(() -> buddiesChanged(ctx));
        };
        observer = new ContentObserver(obsHandler) { @Override public void onChange(boolean self) { obsHandler.removeCallbacks(run); obsHandler.postDelayed(run, 2000); } };
        try { ctx.getContentResolver().registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer); }
        catch (SecurityException e) { Log.w(TAG, "observer: " + e.getMessage()); observer = null; }   // retried next time: permission may come later
    }

    // ------------------------------------------------------------------ favourites ("buddies")
    /** The list last given to the watch on this connection (ids, in order); null = the watch hasn't asked yet. */
    private static volatile List<Long> lastBuddies;

    /** The watch's favourites, as Samsung's BuddyUpdateReceiver picks them on first use: starred contacts
     *  with a phone number, at most 11. Pinned ones first in their pinned order, then by name (Samsung
     *  sorted by "pinned ASC", which puts unpinned contacts before pinned ones). Samsung also lets the
     *  user reorder its list in its own screen; here the phone's favourites are the list. */
    static ContactsCodec.Buddies buddies(Context ctx, boolean withRawContacts) {
        ContactsCodec.Buddies b = new ContactsCodec.Buddies();
        if (!allowed(ctx)) return b;
        b.contactIds.addAll(buddyIds(ctx.getContentResolver()));
        if (withRawContacts) b.raws = rawsOf(ctx.getContentResolver(), b.contactIds);
        lastBuddies = new ArrayList<>(b.contactIds);
        Log.i(TAG, "buddy list for the watch: " + b.contactIds.size() + " contact(s)" + (withRawContacts ? " with " + b.raws.size() + " raw contact(s)" : ""));
        return b;
    }
    private static List<Long> buddyIds(ContentResolver cr) {
        List<long[]> rows = new ArrayList<>(); Map<Long, String> names = new HashMap<>();
        try (Cursor c = cr.query(ContactsContract.Contacts.CONTENT_URI, new String[]{ ContactsContract.Contacts._ID, ContactsContract.Contacts.PINNED, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY },
                ContactsContract.Contacts.STARRED + "=1 AND " + ContactsContract.Contacts.HAS_PHONE_NUMBER + "=1", null, null)) {
            while (c != null && c.moveToNext()) { rows.add(new long[]{ c.getLong(0), c.getLong(1) }); names.put(c.getLong(0), c.getString(2) == null ? "" : c.getString(2)); }
        }
        return SyncDiff.favourites(rows, names, ContactsCodec.BUDDY_MAX);
    }
    /** The raw contacts of these contacts, with their name / number / email / organization rows. */
    private static List<ContactsCodec.Raw> rawsOf(ContentResolver cr, List<Long> contactIds) {
        Map<Long, ContactsCodec.Raw> raws = new LinkedHashMap<>();
        if (contactIds.isEmpty()) return new ArrayList<>();
        StringBuilder in = new StringBuilder(); for (long id : contactIds) { if (in.length() > 0) in.append(','); in.append(id); }
        Map<Long, Object[]> agg = new HashMap<>();
        try (Cursor c = cr.query(ContactsContract.Contacts.CONTENT_URI, new String[]{ ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.STARRED, ContactsContract.Contacts.NAME_RAW_CONTACT_ID, ContactsContract.Contacts.PHOTO_ID }, ContactsContract.Contacts._ID + " IN (" + in + ")", null, null)) {
            while (c != null && c.moveToNext()) agg.put(c.getLong(0), new Object[]{ c.getString(1), c.getInt(2) > 0, c.getLong(3), c.getLong(4) });
        }
        try (Cursor c = cr.query(ContactsContract.RawContacts.CONTENT_URI, new String[]{ ContactsContract.RawContacts._ID, ContactsContract.RawContacts.CONTACT_ID },
                ContactsContract.RawContacts.CONTACT_ID + " IN (" + in + ") AND " + ContactsContract.RawContacts.DELETED + "=0", null, null)) {
            while (c != null && c.moveToNext()) {
                Object[] a = agg.get(c.getLong(1)); if (a == null) continue;
                ContactsCodec.Raw r = new ContactsCodec.Raw(); r.id = c.getLong(0); r.contactId = c.getLong(1); r.displayName = (String) a[0]; r.favorite = (Boolean) a[1];
                r.nameRawId = (Long) a[2]; r.hasPhoto = (Long) a[3] > 0;
                raws.put(r.id, r);
            }
        }
        dataRows(cr, raws);
        return new ArrayList<>(raws.values());
    }
    /** After a contacts change: if the watch has the buddy list and it changed (a contact starred, unstarred,
     *  pinned or deleted), push the new one, as Samsung does when its list is edited. */
    private static void buddiesChanged(Context ctx) {
        List<Long> last = lastBuddies;
        if (last == null || !allowed(ctx)) return;
        List<Long> now = buddyIds(ctx.getContentResolver());
        if (now.equals(last)) return;
        ContactsCodec.Buddies b = new ContactsCodec.Buddies(); b.contactIds.addAll(now);
        lastBuddies = now;
        Log.i(TAG, "favourites changed: sending the watch's buddy list again (" + now.size() + ")");
        WatchService.contactsBuddiesChanged(b);
    }
    /** The watch's "edit favourites": open the phone's contacts app, where starring a contact makes it a favourite. */
    static void editBuddies(Context ctx) {
        Intent i = new Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(i); } catch (Exception e) { Log.w(TAG, "contacts app: " + e.getMessage()); }
    }

    // ------------------------------------------------------------------ reading contacts
    static final class Delta { final List<ContactsCodec.Raw> insert = new ArrayList<>(), update = new ArrayList<>(); final List<Long> delete = new ArrayList<>(); long maxTs; Set<Long> all; boolean initial; }

    /** Contacts with a phone number or an email (Samsung's selection, without its raw SQL). */
    private static Delta delta(Context ctx, boolean initial) {
        ContentResolver cr = ctx.getContentResolver(); SharedPreferences p = prefs(ctx);
        long lastTs = initial ? 0 : p.getLong("last_ts", 0);
        Set<Long> have = new HashSet<>(); for (String s : p.getStringSet("ids", Collections.emptySet())) have.add(Long.parseLong(s));
        Set<Long> contactIds = new HashSet<>();
        try (Cursor c = cr.query(ContactsContract.Contacts.CONTENT_URI, new String[]{ ContactsContract.Contacts._ID }, ContactsContract.Contacts.HAS_PHONE_NUMBER + "=1", null, null)) {
            while (answered(c).moveToNext()) contactIds.add(c.getLong(0));
        }
        try (Cursor c = cr.query(ContactsContract.Data.CONTENT_URI, new String[]{ ContactsContract.Data.CONTACT_ID }, ContactsContract.Data.MIMETYPE + "=?", new String[]{ CommonDataKinds.Email.CONTENT_ITEM_TYPE }, null)) {
            while (answered(c).moveToNext()) contactIds.add(c.getLong(0));
        }
        // aggregate info: display name, starred, name raw contact, photo, last update
        Map<Long, Object[]> agg = new HashMap<>();
        try (Cursor c = cr.query(ContactsContract.Contacts.CONTENT_URI, new String[]{ ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.STARRED, ContactsContract.Contacts.NAME_RAW_CONTACT_ID, ContactsContract.Contacts.PHOTO_ID, ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP }, null, null, null)) {
            while (answered(c).moveToNext()) if (contactIds.contains(c.getLong(0)))
                agg.put(c.getLong(0), new Object[]{ c.getString(1), c.getInt(2) > 0, c.getLong(3), c.getLong(4), c.getLong(5) });
        }
        Map<Long, Long> photoOwner = new HashMap<>();                     // photo data id -> raw contact
        try (Cursor c = cr.query(ContactsContract.Data.CONTENT_URI, new String[]{ ContactsContract.Data._ID, ContactsContract.Data.RAW_CONTACT_ID }, ContactsContract.Data.MIMETYPE + "=?", new String[]{ CommonDataKinds.Photo.CONTENT_ITEM_TYPE }, null)) {
            while (answered(c).moveToNext()) photoOwner.put(c.getLong(0), c.getLong(1));
        }
        Delta d = new Delta(); d.initial = initial; d.all = new HashSet<>(); d.maxTs = lastTs;
        List<long[]> rows = new ArrayList<>(); Map<Long, Long> now = new HashMap<>();   // {raw contact, contact}; raw contact -> last change
        try (Cursor c = cr.query(ContactsContract.RawContacts.CONTENT_URI, new String[]{ ContactsContract.RawContacts._ID, ContactsContract.RawContacts.CONTACT_ID },
                ContactsContract.RawContacts.DELETED + "=0", null, null)) {
            while (answered(c).moveToNext()) {
                long rid = c.getLong(0), cid = c.getLong(1); Object[] a = agg.get(cid);
                if (a == null) continue;
                rows.add(new long[]{ rid, cid }); now.put(rid, (Long) a[4]); d.maxTs = Math.max(d.maxTs, (Long) a[4]);
            }
        }
        d.all.addAll(now.keySet());
        SyncDiff.Contacts diff = SyncDiff.contacts(initial, have, lastTs, now);
        Map<Long, ContactsCodec.Raw> changed = new LinkedHashMap<>();
        for (long[] row : rows) {
            if (!diff.insert.contains(row[0]) && !diff.update.contains(row[0])) continue;
            Object[] a = agg.get(row[1]);
            ContactsCodec.Raw r = new ContactsCodec.Raw(); r.id = row[0]; r.contactId = row[1]; r.displayName = (String) a[0]; r.favorite = (Boolean) a[1];
            r.nameRawId = (Long) a[2]; long photo = (Long) a[3]; r.hasPhoto = photo > 0; if (photo > 0 && photoOwner.containsKey(photo)) r.imageRawId = photoOwner.get(photo);
            changed.put(r.id, r);
        }
        if (!dataRows(cr, changed)) answered(null);
        for (ContactsCodec.Raw r : changed.values()) (diff.insert.contains(r.id) ? d.insert : d.update).add(r);
        d.delete.addAll(diff.delete);
        return d;
    }
    /** Contacts that don't answer aren't deleted contacts: the sync stops here, and the next one starts from the same state. */
    private static Cursor answered(Cursor c) { if (c == null) throw new IllegalStateException("the phone's contacts did not answer"); return c; }
    /** name / phone / email / organization rows, ≤200 raw contacts per query. False: the contacts didn't answer. */
    private static boolean dataRows(ContentResolver cr, Map<Long, ContactsCodec.Raw> raws) {
        List<Long> ids = new ArrayList<>(raws.keySet());
        for (int i = 0; i < ids.size(); i += 200) {
            List<Long> part = ids.subList(i, Math.min(ids.size(), i + 200));
            StringBuilder in = new StringBuilder(); for (long id : part) { if (in.length() > 0) in.append(','); in.append(id); }
            String sel = ContactsContract.Data.RAW_CONTACT_ID + " IN (" + in + ") AND " + ContactsContract.Data.MIMETYPE + " IN (?,?,?,?)";
            String[] args = { CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, CommonDataKinds.Phone.CONTENT_ITEM_TYPE, CommonDataKinds.Email.CONTENT_ITEM_TYPE, CommonDataKinds.Organization.CONTENT_ITEM_TYPE };
            String[] proj = { ContactsContract.Data.RAW_CONTACT_ID, ContactsContract.Data.MIMETYPE, "data1", "data2", "data3", "data4", "data5", "data6", "data7", "data8", "data9",
                ContactsContract.Data.IS_PRIMARY, ContactsContract.Data.IS_SUPER_PRIMARY };
            try (Cursor c = cr.query(ContactsContract.Data.CONTENT_URI, proj, sel, args, null)) {
                if (c == null) return false;
                while (c.moveToNext()) {
                    ContactsCodec.Raw r = raws.get(c.getLong(0)); String mt = c.getString(1); ContactsCodec.Data dr;
                    boolean def = c.getInt(11) > 0 && c.getInt(12) > 0;
                    if (CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE.equals(mt))
                        dr = new ContactsCodec.Data(r.id, "name").put("first", c.getString(3)).put("last", c.getString(4)).put("prefix", c.getString(5)).put("middle", c.getString(6))
                            .put("suffix", c.getString(7)).put("phonetic_first", c.getString(8)).put("phonetic_middle", c.getString(9)).put("phonetic_last", c.getString(10));
                    else if (CommonDataKinds.Phone.CONTENT_ITEM_TYPE.equals(mt)) {
                        int type = c.getInt(3);
                        dr = new ContactsCodec.Data(r.id, "number").put("number", c.getString(2)).put("normalized_number", c.getString(5)).put("type", type).put("label", type == 0 ? c.getString(4) : null);
                        dr.isDefault = def;
                    } else if (CommonDataKinds.Email.CONTENT_ITEM_TYPE.equals(mt)) {
                        int type = c.getInt(3);
                        dr = new ContactsCodec.Data(r.id, "email").put("email", c.getString(2)).put("type", type).put("label", type == 0 ? c.getString(4) : null);
                        dr.isDefault = def;
                    } else dr = new ContactsCodec.Data(r.id, "organization").put("company", c.getString(2)).put("job_title", c.getString(5));
                    r.data.add(dr);
                }
            }
        }
        return true;
    }

    /** Test hook: the initial-sync contacts file JSON (not sent). */
    static String debugInitialJson(Context ctx) { Delta d = delta(ctx, true); return ContactsCodec.contactsFile(d.insert, null, null, d.insert.size(), "1:1"); }

    // ------------------------------------------------------------------ files
    /** Contacts files (1001 per chunk), then photo files; state committed when queued. */
    private static void queue(Context ctx, Delta d) throws Exception {
        if (!d.initial && d.insert.isEmpty() && d.update.isEmpty() && d.delete.isEmpty()) { commit(ctx, d); return; }
        int total = d.insert.size() + d.update.size();
        List<List<ContactsCodec.Raw>> ins = chunks(d.insert), upd = chunks(d.update);
        int files = Math.max(1, Math.max(ins.size(), upd.size()));
        for (int i = 0; i < files; i++) {
            boolean last = i == files - 1;
            String idx = last ? files + ":" + files : "0:1";                   // Samsung: intermediate chunks "0:1"
            String json = ContactsCodec.contactsFile(i < ins.size() ? ins.get(i) : (d.initial && i == 0 ? new ArrayList<>() : null), i < upd.size() ? upd.get(i) : null, last ? d.delete : null, total, idx);
            sendFile(ctx, "SAContactJSONFile", json);
        }
        commit(ctx, d);
        List<Long> photoIds = new ArrayList<>(); for (ContactsCodec.Raw r : d.insert) if (r.hasPhoto) photoIds.add(r.id); for (ContactsCodec.Raw r : d.update) if (r.hasPhoto) photoIds.add(r.id);
        for (int i = 0; i < photoIds.size(); i += ContactsCodec.PHOTO_BATCH) {
            List<Object[]> photos = thumbnails(ctx.getContentResolver(), photoIds.subList(i, Math.min(photoIds.size(), i + ContactsCodec.PHOTO_BATCH)));
            HostManagerSession hm = WatchService.hostManagerSession();
            boolean ids = hm == null || hm.platformVersion == null || hm.platformAtLeast(4);   // Gear S below 4.0: no ids
            if (!photos.isEmpty()) sendFile(ctx, "SAContactJSONFile", ContactsCodec.photoFile(photos, ids));
        }
    }
    private static void commit(Context ctx, Delta d) {
        Set<String> ids = new HashSet<>(); for (long id : d.all) ids.add(Long.toString(id));
        prefs(ctx).edit().putLong("last_ts", d.maxTs).putStringSet("ids", ids).putString("watch", WatchService.connectedAddress()).apply();
    }
    private static List<List<ContactsCodec.Raw>> chunks(List<ContactsCodec.Raw> l) {
        List<List<ContactsCodec.Raw>> out = new ArrayList<>();
        for (int i = 0; i < l.size(); i += ContactsCodec.CHUNK) out.add(new ArrayList<>(l.subList(i, Math.min(l.size(), i + ContactsCodec.CHUNK))));
        return out;
    }
    private static List<Object[]> thumbnails(ContentResolver cr, List<Long> rawIds) {
        List<Object[]> out = new ArrayList<>();
        StringBuilder in = new StringBuilder(); for (long id : rawIds) { if (in.length() > 0) in.append(','); in.append(id); }
        try (Cursor c = cr.query(ContactsContract.Data.CONTENT_URI, new String[]{ ContactsContract.Data.RAW_CONTACT_ID, ContactsContract.Data._ID, ContactsContract.Data.DATA_VERSION, CommonDataKinds.Photo.PHOTO },
                ContactsContract.Data.RAW_CONTACT_ID + " IN (" + in + ") AND " + ContactsContract.Data.MIMETYPE + "=?", new String[]{ CommonDataKinds.Photo.CONTENT_ITEM_TYPE }, null)) {
            while (c != null && c.moveToNext()) { byte[] b = c.getBlob(3); if (b != null && b.length > 0) out.add(new Object[]{ c.getLong(0), c.getLong(1), c.getInt(2), Base64.encodeToString(b, Base64.DEFAULT) }); }
        }
        return out;
    }

    /** HD photo: display_photo scaled to size x size, JPEG q100 (ContactPhotoSyncManager). The size comes from the watch: clamped. */
    static boolean photo(Context ctx, long rawId, int size) {
        Uri u = Uri.withAppendedPath(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawId), ContactsContract.RawContacts.DisplayPhoto.CONTENT_DIRECTORY);
        try (AssetFileDescriptor fd = ctx.getContentResolver().openAssetFileDescriptor(u, "r")) { if (fd == null) return false; }
        catch (Exception e) { return false; }
        int sz = Math.max(16, Math.min(size, 1024));
        WORK.execute(() -> {                                                    // off the router thread
            try (InputStream in = ctx.getContentResolver().openAssetFileDescriptor(u, "r").createInputStream()) {
                Bitmap b = BitmapFactory.decodeStream(in); if (b == null) return;
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                Bitmap.createScaledBitmap(b, sz, sz, true).compress(Bitmap.CompressFormat.JPEG, 100, o);
                sendFile(ctx, "SAContactJSONFile", ContactsCodec.hdPhotoFile(rawId, Base64.encodeToString(o.toByteArray(), Base64.DEFAULT), sz));
            } catch (Throwable e) { Log.w(TAG, "photo: " + e); }
        });
        return true;
    }
    /** Files that never reached the watch: re-sent first on resume (Impl:737-756, sorted). */
    private static void resendPending(Context ctx) {
        File[] left = new File(ctx.getExternalFilesDir(null), "send").listFiles();
        if (left == null) return;
        Arrays.sort(left);
        for (File f : left) if (f.getName().startsWith("SAContactJSONFile") || f.getName().startsWith("SALogsJSONFile")) queueSend(ctx, f);
    }
    private static int dropPending(Context ctx) {
        generation++;                                                         // queued sends of the old generation are skipped
        File[] left = new File(ctx.getExternalFilesDir(null), "send").listFiles();
        int n = 0;
        if (left != null) for (File f : left) if (f.delete()) n++;
        return n;
    }
    /** The user forgot this watch: contacts and calls it never got are not kept for it. The files are only
     *  ever for the watch synced last, so forgetting another one leaves them. */
    static void forgotten(Context ctx, String addr) {
        WORK.execute(() -> {                                                 // after a sync that is still writing files
            if (!addr.equalsIgnoreCase(prefs(ctx).getString("watch", null))) return;
            int n = dropPending(ctx);
            prefs(ctx).edit().remove("last_ts").remove("ids").remove("watch").apply();
            Log.i(TAG, "watch forgotten: " + n + " unsent file(s) deleted");
        });
    }
    private static volatile int generation;

    /** Encode (crypt/zip per the watch's last message), write to files/send, queue: one at a time, one retry. */
    static void sendFile(Context ctx, String prefix, String json) throws Exception {
        boolean c = crypt; String name = ContactsCodec.fileName(prefix, System.currentTimeMillis(), c);
        File dir = new File(ctx.getExternalFilesDir(null), "send"); dir.mkdirs();
        File f = new File(dir, name);
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(ContactsCodec.encodeFile(json, key(ctx), c, name)); }
        Thread.sleep(2);                                                     // distinct millisecond names
        queueSend(ctx, f);
    }
    private static void queueSend(Context ctx, File f) {
        final int gen = generation; final String name = f.getName();
        SEND.execute(() -> {
            if (gen != generation || !f.exists()) return;                       // superseded by an initial sync
            if (!keyRead) {                                                 // kept: the next resume sends it
                Log.i(TAG, name + " waits for the watch to read the key");
                WatchService.openContacts(); return;
            }
            for (int attempt = 0; attempt < 2; attempt++) {                  // COUNT_FOR_RETRY = 1
                if (gen != generation) return;                               // deleted while it was being sent
                CompletableFuture<Boolean> done = new CompletableFuture<>();
                SaftHub.send(WatchRouter.P_CONTACTS, f, f.getPath(), new Saft.SendListener() { public void done(boolean ok, int reason) { done.complete(ok); } });
                try { if (done.get(10, TimeUnit.MINUTES)) { f.delete(); Log.i(TAG, "sent " + name); return; } } catch (Exception ignored) {}
            }
            if (gen == generation) Log.w(TAG, "could not send " + name + " (kept for the next resume)");
        });
    }

    // ------------------------------------------------------------------ watch -> phone
    /** contacts-addcontacts-req: insert into the local (device) account: name + phone rows. */
    static boolean add(Context ctx, List<List<Map<String, String>>> contacts) {
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false;
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        for (List<Map<String, String>> one : contacts) {
            int back = ops.size();
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).build());
            for (Map<String, String> d : one) {
                if (d.containsKey("first") || d.containsKey("middle") || d.containsKey("last"))
                    ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, back)
                        .withValue(ContactsContract.Data.MIMETYPE, CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                        .withValue("data2", d.get("first")).withValue("data5", d.get("middle")).withValue("data3", d.get("last")).build());
                else if (d.containsKey("number")) {
                    ContentProviderOperation.Builder b = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, back)
                        .withValue(ContactsContract.Data.MIMETYPE, CommonDataKinds.Phone.CONTENT_ITEM_TYPE).withValue("data1", d.get("number"));
                    try { if (d.containsKey("type")) b.withValue("data2", Integer.parseInt(d.get("type"))); } catch (NumberFormatException ignored) {}
                    ops.add(b.build());
                }
            }
        }
        try { ctx.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops); Log.i(TAG, "added " + contacts.size() + " contact(s) from the watch"); return true; }
        catch (Exception e) { Log.w(TAG, "add: " + e); return false; }
    }
    static void createOnPhone(Context ctx, String number) {
        Intent i = new Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).putExtra(ContactsContract.Intents.Insert.PHONE, number)
            .putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, CommonDataKinds.Phone.TYPE_MOBILE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(i); } catch (Exception e) { Log.w(TAG, "create contact UI: " + e.getMessage()); }
    }
}
