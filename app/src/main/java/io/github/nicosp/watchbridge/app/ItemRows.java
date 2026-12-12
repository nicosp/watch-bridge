package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;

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
    private static final int[] EXTRA_IDS = { R.id.item_action_extra, R.id.item_action_extra2, R.id.item_action_extra3 };
    private ItemRows() {}

    /** onAction gets UP, DOWN, TOP, EDIT (tap, when editable) or DELETE (when deletable). */
    static void add(Activity a, LinearLayout list, String title, String subtitle, int index, int count,
                    boolean editable, boolean deletable, IntConsumer onAction) {
        add(a, list, title, subtitle, index, count, editable, deletable, null, onAction);
    }
    /** extra: the label of one more action (EXTRA), or null. With count 1 the row can't move. */
    static void add(Activity a, LinearLayout list, String title, String subtitle, int index, int count,
                    boolean editable, boolean deletable, String extra, IntConsumer onAction) {
        add(a, list, null, title, subtitle, index, count, editable, deletable, extra == null ? List.of() : List.of(extra), onAction);
    }
    /** With an icon (or null) and up to three more actions: EXTRA, EXTRA + 1, EXTRA + 2, in the order given. */
    static void add(Activity a, LinearLayout list, Bitmap icon, String title, String subtitle, int index, int count,
                    boolean editable, boolean deletable, List<String> extras, IntConsumer onAction) {
        boolean first = index == 0, last = index == count - 1;
        LinearLayout row = Ui.row(a, list, title, subtitle, 0);
        if (icon != null) {
            ImageView iv = new ImageView(a); iv.setImageBitmap(icon); iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int s = Ui.dp(a, 36);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s); lp.setMarginEnd(Ui.dp(a, 16));
            row.addView(iv, 0, lp);
        }
        row.setContentDescription(subtitle == null ? title : title + ", " + subtitle);
        if (editable) row.setOnClickListener(v -> onAction.accept(EDIT));
        else row.setClickable(false);
        PopupMenu m = new PopupMenu(a, row); Menu mm = m.getMenu();
        if (editable) mm.add(0, EDIT, 0, R.string.replies_edit);
        if (!first) { mm.add(0, UP, 1, R.string.faces_move_up); mm.add(0, TOP, 3, R.string.apps_move_top); }
        if (!last) mm.add(0, DOWN, 2, R.string.faces_move_down);
        if (deletable) mm.add(0, DELETE, 4, R.string.replies_delete);
        for (int k = 0; k < Math.min(extras.size(), EXTRA_IDS.length); k++) mm.add(0, EXTRA + k, 5 + k, extras.get(k));
        m.setOnMenuItemClickListener(it -> { onAction.accept(it.getItemId()); return true; });
        if (mm.size() > 0) {
            row.setOnLongClickListener(v -> { m.show(); return true; });
            // The same menu behind a visible button: touch and hold alone is easy to miss.
            ImageButton more = new ImageButton(a);
            more.setImageResource(R.drawable.ic_more_vert); more.setImageTintList(Ui.secondary(a));
            TypedValue ripple = new TypedValue();
            a.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
            more.setBackgroundResource(ripple.resourceId);
            more.setContentDescription(a.getString(R.string.item_more, title));
            more.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);   // the row's own actions cover it
            more.setOnClickListener(v -> m.show());
            int s = Ui.dp(a, 40);
            row.addView(more, new LinearLayout.LayoutParams(s, s));
        }
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                if (editable) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, a.getString(R.string.replies_edit)));
                if (!first) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_up, a.getString(R.string.faces_move_up)));
                if (!last) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_down, a.getString(R.string.faces_move_down)));
                if (!first) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_top, a.getString(R.string.apps_move_top)));
                if (deletable) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.item_action_delete, a.getString(R.string.replies_delete)));
                for (int k = 0; k < Math.min(extras.size(), EXTRA_IDS.length); k++) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(EXTRA_IDS[k], extras.get(k)));
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == R.id.item_action_up) { onAction.accept(UP); return true; }
                if (action == R.id.item_action_down) { onAction.accept(DOWN); return true; }
                if (action == R.id.item_action_top) { onAction.accept(TOP); return true; }
                if (action == R.id.item_action_delete) { onAction.accept(DELETE); return true; }
                for (int k = 0; k < EXTRA_IDS.length; k++) if (action == EXTRA_IDS[k] && k < extras.size()) { onAction.accept(EXTRA + k); return true; }
                return super.performAccessibilityAction(host, action, args);
            }
        });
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
