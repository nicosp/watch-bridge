package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * A list row with a touch-and-hold menu and the same actions for TalkBack and switch access:
 * move up, move down, move to the top, and optionally edit (tap) and delete.
 */
final class ItemRows {
    static final int UP = 1, DOWN = 2, TOP = 3, EDIT = 4, DELETE = 5, EXTRA = 6;
    private ItemRows() {}

    /** onAction gets UP, DOWN, TOP, EDIT (tap, when editable) or DELETE (when deletable). */
    static void add(Activity a, LinearLayout list, String title, String subtitle, int index, int count,
                    boolean editable, boolean deletable, IntConsumer onAction) {
        add(a, list, title, subtitle, index, count, editable, deletable, null, onAction);
    }
    /** extra: the label of one more action (EXTRA), or null. With count 1 the row can't move. */
    static void add(Activity a, LinearLayout list, String title, String subtitle, int index, int count,
                    boolean editable, boolean deletable, String extra, IntConsumer onAction) {
        int pad = Ui.dp(a, 8);
        boolean first = index == 0, last = index == count - 1;
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(pad, pad, pad, pad);
        TypedValue ripple = new TypedValue();
        a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        row.setMinimumHeight(Ui.dp(a, 48));
        TextView t = new TextView(a);
        t.setText(subtitle == null ? title : title + "\n" + subtitle);
        t.setTextSize(16); t.setTextColor(Ui.primary(a));
        row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        row.setContentDescription(subtitle == null ? title : title + ", " + subtitle);
        if (editable) row.setOnClickListener(v -> onAction.accept(EDIT));
        row.setOnLongClickListener(v -> {
            PopupMenu m = new PopupMenu(a, v); Menu mm = m.getMenu();
            if (editable) mm.add(0, EDIT, 0, R.string.replies_edit);
            if (!first) { mm.add(0, UP, 1, R.string.faces_move_up); mm.add(0, TOP, 3, R.string.apps_move_top); }
            if (!last) mm.add(0, DOWN, 2, R.string.faces_move_down);
            if (deletable) mm.add(0, DELETE, 4, R.string.replies_delete);
            if (extra != null) mm.add(0, EXTRA, 5, extra);
            if (mm.size() == 0) return false;
            m.setOnMenuItemClickListener(it -> { onAction.accept(it.getItemId()); return true; });
            m.show(); return true;
        });
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                if (editable) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, a.getString(R.string.replies_edit)));
                if (!first) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_up, a.getString(R.string.faces_move_up)));
                if (!last) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_down, a.getString(R.string.faces_move_down)));
                if (!first) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_top, a.getString(R.string.apps_move_top)));
                if (deletable) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_delete, a.getString(R.string.replies_delete)));
                if (extra != null) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_extra, extra));
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == R.id.item_action_up) { onAction.accept(UP); return true; }
                if (action == R.id.item_action_down) { onAction.accept(DOWN); return true; }
                if (action == R.id.item_action_top) { onAction.accept(TOP); return true; }
                if (action == R.id.item_action_delete) { onAction.accept(DELETE); return true; }
                if (action == R.id.item_action_extra) { onAction.accept(EXTRA); return true; }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        list.addView(row);
    }

    /** A copy of the list with item i moved (UP, DOWN or TOP), or null when it can't move that way. */
    static <T> List<T> moved(List<T> in, int i, int how) {
        int to = how == UP ? i - 1 : how == DOWN ? i + 1 : how == TOP ? 0 : -1;
        if (i < 0 || i >= in.size() || to < 0 || to >= in.size() || to == i) return null;
        List<T> out = new ArrayList<>(in);
        T x = out.remove(i); out.add(to, x);
        return out;
    }
}
