package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WatchFaces;

/** The watch faces on the watch: tap one to show it (mgr_clock_set_idle_req). Lists what the watch reports. */
public final class WatchFacesActivity extends Activity {
    private LinearLayout list;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        Ui.note(this, root, "The faces installed on your watch. Tap one to show it on the watch. To add faces, see Developer options (experimental).");
        Ui.button(this, root, "Refresh from the watch", v -> refresh());
        status = Ui.note(this, root, "");
        list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); root.addView(list);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null) {
            hm.facesChanged = () -> runOnUiThread(this::render);
            if (!hm.faces.known() && hm.connected()) refresh();
        }
        render();
    }
    @Override protected void onPause() {
        super.onPause();
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm != null) hm.facesChanged = null;
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private void refresh() {
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null || !hm.connected() || !WatchService.sendHostManager(hm.refreshFaces())) { status.setText("Connect the watch first."); return; }
        status.setText("Asking the watch for its faces…");
    }

    private void render() {
        list.removeAllViews();
        HostManagerSession hm = WatchService.hostManagerSession();
        if (hm == null) { status.setText("Connect the watch first."); return; }
        WatchFaces faces = hm.faces;
        if (!faces.known()) { if (status.getText().length() == 0) status.setText(hm.connected() ? "No list from the watch yet." : "Connect the watch first."); return; }
        status.setText(hm.connected() ? "" : "Not connected: this is the last list the watch sent.");
        int size = Ui.dp(this, 56), pad = Ui.dp(this, 8);
        for (WatchFaces.Face f : faces.list()) {
            boolean current = f.packageName.equals(faces.current());
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, pad, 0, pad);
            ImageView icon = new ImageView(this);
            byte[] png = faces.icon(f);
            Bitmap bm = png == null ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bm != null) icon.setImageBitmap(bm); else icon.setImageResource(android.R.drawable.ic_menu_recent_history);
            icon.setContentDescription(f.name);
            row.addView(icon, new LinearLayout.LayoutParams(size, size));
            TextView t = new TextView(this);
            t.setText(f.name + (current ? "\nOn the watch now" : ""));
            t.setTextSize(16); t.setPadding(pad * 2, 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            row.setOnClickListener(v -> {
                if (current) return;
                if (!hm.connected() || !WatchService.sendHostManager(hm.setFace(f.packageName))) { status.setText("Connect the watch first."); return; }
                status.setText("Showing " + f.name + " on the watch…");
            });
            list.addView(row);
        }
    }
}
