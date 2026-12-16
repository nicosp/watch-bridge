package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.FaceOptions;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchFaces;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Customise one of the watch's built-in faces, the one showing (WATCHFACES.md, "Customising a face"):
 * its styles, colours and complications, as the watch lists them. A pick asks the watch for a picture
 * of the face with it (mgr_watchface_screenshot_req), then saves it with that picture as the face's
 * thumbnail (mgr_watchface_modify_req); without a picture in time, the face's current thumbnail.
 */
public final class FaceOptionsActivity extends Activity {
    static final String EXTRA_PACKAGE = "package";
    private static final String TAG = "FaceOptions";
    private static final long PREVIEW_MS = 8_000, ANSWER_MS = 15_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String pkg;
    private LinearLayout list;
    private TextView status;
    private ImageView preview;
    /** The change waiting for the watch's picture: option name, choice id, the whole result file. */
    private String[] pending;
    private boolean saving;
    private final Runnable noPreview = () -> { if (pending != null) save(null); };
    private final Runnable noAnswer = () -> { if (saving) { saving = false; status.setText(R.string.faceopt_no_answer); render(); } };

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        pkg = getIntent().getStringExtra(EXTRA_PACKAGE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size = Ui.dp(this, 160);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size); lp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        root.addView(preview, lp);
        Ui.note(this, root, getString(R.string.faceopt_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        list = Ui.section(this, root, null);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        WatchService.facesUi = () -> runOnUiThread(this::render);
        WatchService.facePreviewUi = (p, jpeg) -> runOnUiThread(() -> { if (p.equals(pkg)) previewed(jpeg); });
        WatchService.faceModifiedUi = p -> runOnUiThread(() -> {
            if (!p.equals(pkg) || !saving) return;
            saving = false; main.removeCallbacks(noAnswer);
            status.setText(R.string.faceopt_saved); render();
        });
        HostManagerSession hm = live();
        if (hm != null && !hm.faceFilesKnown()) {                    // the options come with the app list
            if (WatchService.sendHostManager(hm.refreshApps())) status.setText(R.string.faceopt_asking);
        }
        render();
    }
    @Override protected void onPause() {
        super.onPause();
        WatchService.facesUi = null; WatchService.facePreviewUi = null; WatchService.faceModifiedUi = null;
        main.removeCallbacks(noPreview); main.removeCallbacks(noAnswer);
        if (pending != null) save(null);                               // a pick isn't lost when the screen goes
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }

    private void render() {
        list.removeAllViews();
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        WatchFaces.Face face = null;
        for (WatchFaces.Face f : hm.faces.list()) if (f.packageName.equals(pkg)) face = f;
        if (face != null) {
            setTitle(face.name);
            if (preview.getDrawable() == null) {
                byte[] png = hm.faces.icon(face);
                Bitmap bm = png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
                if (bm != null) preview.setImageBitmap(bm);
            }
        }
        if (!pkg.equals(hm.faces.current())) { status.setText(R.string.faceopt_not_showing); return; }
        FaceOptions opts = hm.faceOptions(pkg);
        if (opts == null) {
            if (hm.faceFilesKnown()) status.setText(R.string.faceopt_none);
            return;
        }
        if (status.getText().toString().equals(getString(R.string.faceopt_asking))) status.setText("");
        for (FaceOptions.Option o : opts.options()) {
            FaceOptions.Choice now = o.choice(opts.current(o.name));
            String detail = busy(o.name) ? getString(R.string.faces_working) : now == null ? null : now.label;
            Ui.navRow(this, list, 0, o.title, detail, v -> pick(o, now));
        }
    }
    private boolean busy(String option) { return pending != null && pending[0].equals(option); }

    private void pick(FaceOptions.Option o, FaceOptions.Choice now) {
        if (pending != null || saving) { status.setText(R.string.faceopt_wait); return; }
        CharSequence[] labels = new CharSequence[o.choices.size()];
        int chosen = -1;
        for (int i = 0; i < labels.length; i++) {
            FaceOptions.Choice c = o.choices.get(i);
            if (now != null && c.id.equals(now.id)) chosen = i;
            if (c.color == null) { labels[i] = c.label; continue; }
            SpannableString s = new SpannableString("●  " + c.label);  // a dot in the colour, then its name
            s.setSpan(new ForegroundColorSpan(c.color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            labels[i] = s;
        }
        final int was = chosen;
        new AlertDialog.Builder(this).setTitle(o.title)
            .setSingleChoiceItems(labels, chosen, (d, i) -> { d.dismiss(); if (i != was) choose(o, o.choices.get(i)); })
            .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void choose(FaceOptions.Option o, FaceOptions.Choice c) {
        HostManagerSession hm = live();
        FaceOptions opts = hm == null ? null : hm.faceOptions(pkg);
        String xml = opts == null ? null : opts.changed(o.name, c.id);
        if (xml == null) { status.setText(R.string.faces_connect_first); return; }
        pending = new String[] { o.name, c.id, xml };
        if (WatchService.sendHostManager(hm.facePreview(pkg, xml))) {
            status.setText(getString(R.string.faceopt_previewing, c.label));
            main.postDelayed(noPreview, PREVIEW_MS);
        } else save(null);
        render();
    }

    /** The watch's picture of the face with the pending choice: show it, and save with it as the thumbnail. */
    private void previewed(byte[] jpeg) {
        Bitmap bm = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bm != null) preview.setImageBitmap(bm);
        if (pending == null) return;
        main.removeCallbacks(noPreview);
        save(bm);
    }

    /** Saves the pending choice, with picture as the thumbnail (PNG), or else the face's current one. */
    private void save(Bitmap picture) {
        String[] p = pending; pending = null;
        main.removeCallbacks(noPreview);
        HostManagerSession hm = live();
        if (p == null || hm == null) { status.setText(R.string.faces_connect_first); render(); return; }
        byte[] png = null;
        if (picture != null) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (picture.compress(Bitmap.CompressFormat.PNG, 100, bo)) png = bo.toByteArray();
        }
        if (png == null) {
            for (WatchFaces.Face f : hm.faces.list()) if (f.packageName.equals(pkg)) png = hm.faces.icon(f);
            Log.i(TAG, "no picture from the watch: saving with the face's current thumbnail" + (png == null ? " (none either)" : ""));
        }
        List<HostManagerSession.Out> out = png == null ? List.of() : hm.modifyFace(pkg, p[2], png);
        if (out.isEmpty() || !WatchService.sendHostManager(out)) { status.setText(R.string.faceopt_not_saved); render(); return; }
        saving = true;
        main.postDelayed(noAnswer, ANSWER_MS);
        status.setText(R.string.faceopt_saving);
        render();
    }
}
