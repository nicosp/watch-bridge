package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;

/**
 * What the app's screens below the main one share: the theme, the Back arrow, one scrolling column,
 * where a screen asks for it (hasRefresh), the Refresh button in the top bar, and what the watch does
 * while the screen is on (WatchListener, on the main thread).
 */
abstract class Screen extends Activity implements WatchListener {
    private static final int MENU_REFRESH = 1;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }
    @Override protected void onResume() { super.onResume(); WatchEvents.add(this, this::runOnUiThread); }
    @Override protected void onPause() { super.onPause(); WatchEvents.remove(this); }
    @Override public boolean onNavigateUp() { finish(); return true; }

    /** Shows an empty scrolling column and returns it. topDp: the space above it (16, or 8 where a heading or card comes first). */
    final LinearLayout page(int topDp) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, Ui.dp(this, topDp), p, p);
        setContentView(scroll);
        return root;
    }
    /** An empty line for progress and results; TalkBack reads what is put in it. */
    final TextView statusNote(LinearLayout root) {
        TextView t = Ui.note(this, root, "");
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return t;
    }

    /** True: the top bar has a Refresh button, which calls refresh(). */
    boolean hasRefresh() { return false; }
    void refresh() {}
    @Override public boolean onCreateOptionsMenu(Menu m) {
        if (!hasRefresh()) return super.onCreateOptionsMenu(m);
        Ui.barIcon(m, MENU_REFRESH, R.string.faces_refresh, R.drawable.ic_refresh); return true;
    }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (hasRefresh() && item.getItemId() == MENU_REFRESH) { refresh(); return true; }
        return super.onOptionsItemSelected(item);
    }

    /** The connected watch's host manager, or null. */
    static HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }
}
