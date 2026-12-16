package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchFaces;

import java.util.List;

/**
 * The watch faces on the watch: tap one to show it (mgr_clock_set_idle_req); touch and hold (or the
 * accessibility actions) to move it in the watch's list or remove it. Without a connection it shows
 * the last list the watch sent (FaceCache), read-only.
 */
public final class WatchFacesActivity extends Activity {
    private static final int ACT_UP = 1, ACT_DOWN = 2, ACT_REMOVE = 3, ACT_SHOW = 4, ACT_CUSTOMISE = 5;
    private LinearLayout list;
    private TextView status;
    private String pending;                                            // the face being shown or removed
    private static final long ANSWER_MS = 15_000;                      // then: the watch didn't answer
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable noAnswer = () -> {
        if (pending == null) return;
        status.setText(getString(R.string.faces_no_answer, nameOf(pending)));
        pending = null; render();
    };
    private void waitFor(String pkg) { pending = pkg; main.removeCallbacks(noAnswer); main.postDelayed(noAnswer, ANSWER_MS); }

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.faces_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);   // TalkBack reads progress and results
        list = Ui.section(this, root, null);
        Ui.navRow(this, root, R.drawable.ic_photo_library, getString(R.string.gallery_title), getString(R.string.gallery_row_detail),
            v -> startActivity(new android.content.Intent(this, WatchGalleryActivity.class)));
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        WatchService.facesUi = () -> runOnUiThread(() -> {
            if (status.getText().toString().equals(getString(R.string.faces_asking))) status.setText("");   // the watch answered
            render();
        });
        WatchService.faceOrderUi = took -> runOnUiThread(() -> { if (!took) status.setText(R.string.faces_order_not_taken); });
        WatchService.faceRemovedUi = (pkg, ok) -> runOnUiThread(() -> {
            pending = null; main.removeCallbacks(noAnswer);
            String name = nameOf(pkg);
            status.setText(getString(ok ? R.string.faces_removed : R.string.faces_remove_failed, name));
            render();
        });
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null && !hm.faces.known() && hm.connected()) {           // first look this connection: start from the saved faces
            WatchFaces saved = hm.watchMac.equalsIgnoreCase(String.valueOf(FaceCache.watch(this))) ? FaceCache.load(this) : null;
            Log.i("WatchFaces", saved == null || !saved.known() ? "no saved faces for this watch: asking for all" : "starting from " + saved.list().size() + " saved faces");
            if (WatchService.sendHostManager(hm.refreshFaces(saved))) status.setText(R.string.faces_asking);
        }
        render();
    }
    @Override protected void onPause() {
        super.onPause();
        WatchService.facesUi = null; WatchService.faceRemovedUi = null; WatchService.faceOrderUi = null;
        main.removeCallbacks(noAnswer); pending = null;                 // a late answer still updates the list
    }
    private static final int MENU_REFRESH = 1;
    @Override public boolean onCreateOptionsMenu(Menu m) { Ui.barIcon(m, MENU_REFRESH, R.string.faces_refresh, R.drawable.ic_refresh); return true; }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_REFRESH) { refresh(); return true; }
        return super.onOptionsItemSelected(item);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    /** The live list when connected and known, else the saved one. */
    private WatchFaces faces() {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null && hm.faces.known()) return hm.faces;
        return FaceCache.load(this);
    }
    private HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }
    private String nameOf(String pkg) {
        for (WatchFaces.Face f : faces().list()) if (f.packageName.equals(pkg)) return f.name;
        return pkg;
    }

    private void refresh() {
        HostManagerSession hm = live();
        if (hm == null || !WatchService.sendHostManager(hm.refreshFaces())) { status.setText(R.string.faces_connect_first); return; }
        status.setText(R.string.faces_asking);
    }

    private void render() {
        list.removeAllViews();
        WatchFaces faces = faces();
        HostManagerSession hm = live();
        if (!faces.known()) {
            if (status.getText().length() == 0) status.setText(hm != null ? R.string.faces_no_list_yet : R.string.faces_connect_first);
            return;
        }
        if (pending != null && pending.equals(faces.current())) {      // the watch switched
            status.setText(getString(R.string.faces_shown, nameOf(pending))); pending = null; main.removeCallbacks(noAnswer);
        }
        if (hm == null) status.setText(R.string.faces_offline);
        else if (status.getText().toString().equals(getString(R.string.faces_offline))) status.setText("");
        int size = Ui.dp(this, 56), pad = Ui.dp(this, 8);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        List<WatchFaces.Face> all = faces.list();
        for (int i = 0; i < all.size(); i++) {
            WatchFaces.Face f = all.get(i);
            boolean current = f.packageName.equals(faces.current()), busy = f.packageName.equals(pending);
            boolean first = i == 0, last = i == all.size() - 1, removable = faces.removable(f.packageName);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(pad * 2, pad, pad, pad);
            row.setBackgroundResource(ripple.resourceId);                  // touch feedback
            row.setMinimumHeight(Ui.dp(this, 48));
            ImageView icon = new ImageView(this);
            byte[] png = faces.icon(f);
            Bitmap bm = png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bm != null) icon.setImageBitmap(bm); else icon.setImageResource(android.R.drawable.ic_menu_recent_history);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);   // the row speaks for it
            row.addView(icon, new LinearLayout.LayoutParams(size, size));
            TextView t = new TextView(this);
            String state = busy ? getString(R.string.faces_working) : current ? getString(R.string.faces_on_watch_now) : null;
            t.setText(state == null ? f.name : f.name + "\n" + state);
            t.setTextSize(16); t.setTextColor(Ui.primary(this)); t.setPadding(pad * 2, 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            row.setContentDescription(state == null ? f.name : f.name + ", " + state);
            row.setOnClickListener(v -> act(f, ACT_SHOW));
            row.setOnLongClickListener(v -> { menu(v, f, first, last, removable); return true; });
            ImageButton more = new ImageButton(this);                       // the same menu, visibly
            more.setImageResource(R.drawable.ic_more_vert); more.setImageTintList(Ui.secondary(this));
            TypedValue borderless = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, borderless, true);
            more.setBackgroundResource(borderless.resourceId);
            more.setContentDescription(getString(R.string.item_more, f.name));
            more.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);   // the row's own actions cover it
            more.setOnClickListener(v -> menu(row, f, first, last, removable));
            row.addView(more, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {    // the same actions for TalkBack and switch access
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
                        getString(current ? R.string.faces_already_showing_short : R.string.faces_show)));
                    info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                    if (!first) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.face_action_up, getString(R.string.faces_move_up)));
                    if (!last) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.face_action_down, getString(R.string.faces_move_down)));
                    if (removable) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.face_action_remove, getString(R.string.faces_remove)));
                    if (customisable(f)) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.face_action_customise, getString(R.string.faces_customise)));
                }
                @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                    if (action == R.id.face_action_up) { act(f, ACT_UP); return true; }
                    if (action == R.id.face_action_down) { act(f, ACT_DOWN); return true; }
                    if (action == R.id.face_action_remove) { act(f, ACT_REMOVE); return true; }
                    if (action == R.id.face_action_customise) { act(f, ACT_CUSTOMISE); return true; }
                    return super.performAccessibilityAction(host, action, args);
                }
            });
            list.addView(row);
        }
    }

    /** Samsung's built-in faces (ClockType pre-watchface) carry their options; the one showing can be customised. */
    private boolean customisable(WatchFaces.Face f) {
        HostManagerSession hm = live();
        if (hm == null || f.type == null || !f.type.startsWith("pre-watchface") || !f.packageName.equals(faces().current())) return false;
        return !hm.faceFilesKnown() || hm.faceOptions(f.packageName) != null;   // some built-in faces have no options (Weather Center)
    }

    private void menu(View anchor, WatchFaces.Face f, boolean first, boolean last, boolean removable) {
        PopupMenu m = new PopupMenu(this, anchor);
        Menu mm = m.getMenu();
        mm.add(0, ACT_SHOW, 0, R.string.faces_show);
        if (customisable(f)) mm.add(0, ACT_CUSTOMISE, 0, R.string.faces_customise);
        if (!first) mm.add(0, ACT_UP, 1, R.string.faces_move_up);
        if (!last) mm.add(0, ACT_DOWN, 2, R.string.faces_move_down);
        if (removable) mm.add(0, ACT_REMOVE, 3, R.string.faces_remove);
        m.setOnMenuItemClickListener(it -> { act(f, it.getItemId()); return true; });
        m.show();
    }

    private void act(WatchFaces.Face f, int what) {
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        switch (what) {
            case ACT_CUSTOMISE:
                startActivity(new android.content.Intent(this, FaceOptionsActivity.class).putExtra(FaceOptionsActivity.EXTRA_PACKAGE, f.packageName));
                return;
            case ACT_SHOW:
                if (f.packageName.equals(hm.faces.current())) { status.setText(getString(R.string.faces_already_showing, f.name)); return; }
                if (!WatchService.sendHostManager(hm.setFace(f.packageName))) { status.setText(R.string.faces_connect_first); return; }
                waitFor(f.packageName);
                status.setText(getString(R.string.faces_showing, f.name));
                render();
                return;
            case ACT_UP: case ACT_DOWN: {
                List<String> order = hm.faces.moved(f.packageName, what == ACT_UP ? -1 : 1);
                if (order == null || !WatchService.sendHostManager(hm.setFaceOrder(order))) return;
                status.setText(getString(what == ACT_UP ? R.string.faces_moved_up : R.string.faces_moved_down, f.name));
                render();
                return;
            }
            case ACT_REMOVE:
                if (!hm.faces.removable(f.packageName)) return;
                new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.faces_remove_title, f.name))
                    .setMessage(R.string.faces_remove_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.faces_remove_confirm, (d, w) -> {
                        HostManagerSession h = live();
                        if (h == null || !WatchService.sendHostManager(h.removeFace(f.packageName))) { status.setText(R.string.faces_connect_first); return; }
                        waitFor(f.packageName);
                        status.setText(getString(R.string.faces_removing, f.name));
                        render();
                    })
                    .show();
                return;
            default:
        }
    }
}
