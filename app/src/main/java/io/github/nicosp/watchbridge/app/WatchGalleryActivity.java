package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchFaces;
import io.github.nicosp.watchbridge.services.WatchGallery;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Photos for the photo watch faces (WatchGallery, GalleryStore): pick photos on the phone, and each
 * goes to the face's gallery on the watch as Samsung prepares it (centre square, round, 512 at most,
 * PNG), one at a time, waiting for the watch's answer. The photos the phone knows of can be removed
 * from the watch here. Choose the photo on the watch, in the face's own customise screen.
 */
public final class WatchGalleryActivity extends Activity {
    private static final String TAG = "WatchGallery";
    private static final int REQ_PICK = 1;
    private static final long ANSWER_MS = 60_000;
    private LinearLayout body;
    private TextView status;
    private String clock;
    private volatile boolean busy;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile CountDownLatch answer;
    private final AtomicBoolean answerOk = new AtomicBoolean();

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        if (b != null) clock = b.getString("clock");
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.gallery_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body = Ui.column(this); root.addView(body);
        setContentView(scroll);
    }
    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putString("clock", clock); }
    @Override protected void onResume() {
        super.onResume();
        WatchService.galleryUi = () -> runOnUiThread(this::render);
        WatchService.galleryAnswerUi = (add, ok) -> { CountDownLatch l = answer; answerOk.set(ok); if (l != null) l.countDown(); };
        render();
    }
    @Override protected void onPause() { super.onPause(); WatchService.galleryUi = null; }
    @Override protected void onDestroy() { super.onDestroy(); WatchService.galleryAnswerUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }
    private static String watch(HostManagerSession hm) { return hm == null ? null : hm.watchMac; }

    private void render() {
        body.removeAllViews();
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> listed = new ArrayList<>(); for (WatchFaces.Face f : hm.faces.list()) listed.add(f.packageName);
        List<String> clocks = WatchGallery.clocksFor(listed);
        if (clocks.isEmpty()) { Ui.infoRow(this, body, getString(R.string.gallery_no_face), getString(R.string.gallery_no_face_detail)); return; }
        if (clock == null || !clocks.contains(clock)) clock = clocks.get(0);
        if (clocks.size() > 1) {
            LinearLayout pick = Ui.section(this, body, getString(R.string.gallery_face));
            for (String c : clocks) Ui.setting(this, pick, faceName(hm, c), null, c.equals(clock), false, on -> { if (on && !busy) { clock = c; render(); } else render(); });
        }
        List<File> kept = GalleryStore.list(this, watch(hm), clock);
        int max = hm.maxGalleryPhotos();
        LinearLayout photos = Ui.section(this, body, getString(R.string.gallery_photos, kept.size(), max));
        if (kept.isEmpty()) Ui.infoRow(this, photos, getString(R.string.gallery_none_yet), null);
        for (File f : kept) {
            Bitmap thumb = thumbnail(f);
            ItemRows.add(this, photos, thumb, f.getName().replaceFirst("\\.png$", ""), null, 0, 1, false, true, List.of(), how -> {
                if (how == ItemRows.DELETE) confirmDelete(f.getName());
            });
        }
        Button add = Ui.primaryButton(this, body, getString(R.string.gallery_add), v -> pick());
        Ui.setButtonEnabled(add, !busy && kept.size() < max);
        if (kept.size() >= max) Ui.note(this, body, getString(R.string.gallery_full, max));
    }
    private String faceName(HostManagerSession hm, String c) {
        for (WatchFaces.Face f : hm.faces.list()) if (c.equals(WatchGallery.FACES.get(f.packageName))) return f.name;
        return c;
    }
    private static Bitmap thumbnail(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inSampleSize = 4;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(Intent.createChooser(i, getString(R.string.gallery_add)), REQ_PICK);
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (!uris.isEmpty()) send(uris);
    }

    /** Prepares and sends each photo in turn, waiting for the watch's answer before the next. */
    private void send(List<Uri> uris) {
        HostManagerSession hm0 = live(); if (hm0 == null) { status.setText(R.string.faces_connect_first); return; }
        final String c = clock, w = watch(hm0);
        int room = hm0.maxGalleryPhotos() - GalleryStore.list(this, w, c).size();
        List<Uri> todo = uris.subList(0, Math.max(0, Math.min(room, uris.size())));
        if (todo.isEmpty()) { status.setText(getString(R.string.gallery_full, hm0.maxGalleryPhotos())); return; }
        int skipped = uris.size() - todo.size();
        busy = true; render();
        new Thread(() -> {
            long batch = System.currentTimeMillis(); int sent = 0, failed = 0;
            for (int i = 0; i < todo.size(); i++) {
                final int n = i + 1;
                main.post(() -> status.setText(getString(R.string.gallery_sending, n, todo.size())));
                HostManagerSession hm = live();
                if (hm == null) { failed += todo.size() - i; break; }
                try {
                    byte[] png = GalleryStore.prepare(getContentResolver(), todo.get(i));
                    String name = WatchGallery.fileName(batch, i);
                    answer = new CountDownLatch(1); answerOk.set(false);
                    if (!WatchService.sendHostManager(hm.addGalleryPhoto(c, name, png))) { failed++; continue; }
                    boolean answered = answer.await(ANSWER_MS, TimeUnit.MILLISECONDS);
                    if (answered && answerOk.get() && GalleryStore.save(this, w, c, name, png)) sent++;
                    else { failed++; Log.w(TAG, answered ? "the watch refused a photo" : "no answer for a photo"); }
                } catch (Exception e) { failed++; Log.w(TAG, "photo not sent: " + e); }
            }
            final int ok = sent, bad = failed + skipped;
            main.post(() -> {
                busy = false;
                status.setText(bad == 0 ? getResources().getQuantityString(R.plurals.gallery_sent, ok, ok) : getString(R.string.gallery_sent_some, ok, bad));
                render();
            });
        }, "gallery-send").start();
    }

    private void confirmDelete(String name) {
        new AlertDialog.Builder(this).setTitle(R.string.gallery_delete_title).setMessage(R.string.gallery_delete_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.gallery_delete_confirm, (d, x) -> {
                HostManagerSession hm = live();
                if (hm == null || !WatchService.sendHostManager(hm.deleteGalleryPhotos(clock, List.of(name)))) { status.setText(R.string.faces_connect_first); return; }
                GalleryStore.delete(this, watch(hm), clock, List.of(name));     // as Samsung: the phone's copy goes at once
                status.setText(R.string.gallery_deleted);
                render();
            }).show();
    }
}
