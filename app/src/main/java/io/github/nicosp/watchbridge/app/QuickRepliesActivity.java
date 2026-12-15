package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The watch's quick replies and call-decline messages (mgr_text_template_update_req both ways).
 * The watch sends its lists when it connects; each change here sends both lists back, as Samsung's
 * phone. The watch's built-in messages are ids it shows in its own language: here they get an
 * English label, and editing one turns it into ordinary text.
 */
public final class QuickRepliesActivity extends Activity {
    /** English labels for the watch's built-in ids (Samsung's GlobalConst.QUICK_MSG_REPLY_LIST / QUICK_MSG_CALL_REJECT_LIST). */
    static final Map<String, String> BUILT_IN = new HashMap<>();
    static {
        String[] kv = {
            "WDS_IME_MBODY_YES_M_TEMPLATE_ABB", "Yes", "WDS_IME_NPBODY_YES_PLEASE", "Yes please", "WDS_IME_MBODY_OK_M_TEMPLATE_ABB", "OK",
            "WDS_IME_MBODY_NO_M_TEMPLATE_ABB", "No", "WDS_IME_NPBODY_NO_THANKS", "No thanks", "WDS_IME_MBODY_NOPE_M_TEMPLATE_ABB", "Nope",
            "WDS_IME_MBODY_THANKS_M_TEMPLATE_ABB", "Thanks", "WDS_IME_TMBODY_MUCH_APPRECIATED", "Much appreciated",
            "WDS_WMGR_MBODY_ON_MY_WAY_M_TEXT_TEMPLATE_ABB", "On my way", "WDS_WMGR_MBODY_WHATS_UP_Q_M_TEXT_TEMPLATE_ABB", "What's up?",
            "WDS_IME_NPBODY_LATER", "Later", "WDS_WMGR_MBODY_NICE_M_TEXT_TEMPLATE_ABB", "Nice", "WDS_WMGR_MBODY_I_AGREE_M_TEXT_TEMPLATE_ABB", "I agree",
            "WDS_WMGR_MBODY_GREAT_E_M_TEXT_TEMPLATE_ABB", "Great!", "WDS_WMGR_MBODY_WHAT_Q_M_TEXT_TEMPLATE_ABB", "What?",
            "WDS_WMGR_MBODY_OMG_E_M_TEXT_TEMPLATE_ABB", "OMG!",
            "WDS_WNOTI_BODY_I_CANT_TALK_NOW_ABB", "I can't talk now", "WDS_WNOTI_BODY_ILL_CALL_YOU_BACK_ABB", "I'll call you back",
            "WDS_WNOTI_BODY_CAN_YOU_TEXT_ME_Q_ABB", "Can you text me?", "WDS_WNOTI_BODY_IM_ON_MY_WAY_ABB", "I'm on my way",
            "WDS_CST_MBODY_IM_WORKING_OUT", "I'm working out" };
        for (int i = 0; i + 1 < kv.length; i += 2) BUILT_IN.put(kv[i], kv[i + 1]);
    }
    /** What the user sees for an entry: the English label of a built-in id, else the text. */
    static String label(String s) {
        if (!HostManagerSession.builtInTemplate(s)) return s;
        String l = BUILT_IN.get(s);
        return l != null ? l : s.replaceFirst("^WDS_[A-Z]+_[A-Z]+BODY_", "").replaceAll("_(M_)?(TEXT_)?(TEMPLATE_)?ABB$|_[EQ]_", " ").replace('_', ' ').trim();
    }

    private LinearLayout replies, calls;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p, p, p);
        Ui.note(this, root, getString(R.string.replies_intro));
        status = Ui.note(this, root, "");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        replies = Ui.section(this, root, getString(R.string.replies_messages));
        calls = Ui.section(this, root, getString(R.string.replies_calls));
        setContentView(scroll);
    }
    /** When this screen last came up: the watch's "open on phone" checks it opened (ContextLauncher.openOwn). */
    static volatile long resumedMs;
    @Override protected void onResume() { super.onResume(); resumedMs = System.currentTimeMillis(); WatchService.statusUi = () -> runOnUiThread(this::render); render(); }
    @Override protected void onPause() { super.onPause(); WatchService.statusUi = null; }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private HostManagerSession live() {
        HostManagerSession hm = WatchService.hostManagerSession();
        return hm != null && hm.connected() ? hm : null;
    }

    private void render() {
        replies.removeAllViews(); calls.removeAllViews();
        HostManagerSession hm = live();
        if (hm == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> q = hm.quickReplies, d = hm.callDeclines;
        if (q == null || d == null) { status.setText(R.string.replies_not_yet); return; }
        if (status.getText().toString().equals(getString(R.string.replies_not_yet))
            || status.getText().toString().equals(getString(R.string.faces_connect_first))) status.setText("");
        section(replies, q, d, false, HostManagerSession.MAX_QUICK_REPLIES, R.string.replies_add);
        section(calls, q, d, true, HostManagerSession.MAX_CALL_DECLINES, R.string.replies_add_call);
    }

    private void section(LinearLayout into, List<String> q, List<String> d, boolean callList, int max, int addLabel) {
        List<String> l = callList ? d : q;
        for (int i = 0; i < l.size(); i++) {
            final int at = i; String s = l.get(i);
            ItemRows.add(this, into, label(s), null, i, l.size(), true, true, how -> act(callList, at, how));
        }
        if (l.size() < max) Ui.actionRow(this, into, R.drawable.ic_add, getString(addLabel), null, v -> edit(callList, -1));
        else Ui.infoRow(this, into, getString(R.string.replies_full, max), null);
    }

    private void act(boolean callList, int i, int how) {
        HostManagerSession hm = live(); if (hm == null || hm.quickReplies == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> l = new ArrayList<>(callList ? hm.callDeclines : hm.quickReplies);
        if (i >= l.size()) return;
        switch (how) {
            case ItemRows.EDIT: edit(callList, i); return;
            case ItemRows.DELETE:
                if (l.size() <= 1) { status.setText(R.string.replies_last); return; }
                l.remove(i); send(callList, l); return;
            default:
                List<String> m = ItemRows.moved(l, i, how);
                if (m != null) send(callList, m);
        }
    }

    /** at: the entry to edit, or -1 to add one. */
    private void edit(boolean callList, int at) {
        HostManagerSession hm = live(); if (hm == null || hm.quickReplies == null) { status.setText(R.string.faces_connect_first); return; }
        List<String> l = callList ? hm.callDeclines : hm.quickReplies;
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setFilters(new InputFilter[] { new InputFilter.LengthFilter(HostManagerSession.MAX_TEMPLATE_CHARS) });
        if (at >= 0 && at < l.size()) { e.setText(label(l.get(at))); e.setSelection(e.getText().length()); }
        e.setHint(getString(R.string.replies_max_chars, HostManagerSession.MAX_TEMPLATE_CHARS));
        LinearLayout box = new LinearLayout(this); int p = Ui.dp(this, 20); box.setPadding(p, p / 2, p, 0); box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this)
            .setTitle(at >= 0 ? R.string.replies_edit_title : R.string.replies_add_title)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                String t = e.getText().toString().trim(); if (t.isEmpty()) return;
                HostManagerSession h = live(); if (h == null || h.quickReplies == null) { status.setText(R.string.faces_connect_first); return; }
                List<String> now = new ArrayList<>(callList ? h.callDeclines : h.quickReplies);
                if (at >= 0 && at < now.size()) {
                    if (t.equals(label(now.get(at)))) return;              // unchanged: a built-in stays built-in
                    now.set(at, t);
                } else now.add(t);
                send(callList, now);
            })
            .show();
        e.requestFocus();
    }

    private void send(boolean callList, List<String> list) {
        HostManagerSession hm = live(); if (hm == null || hm.quickReplies == null) { status.setText(R.string.faces_connect_first); return; }
        List<HostManagerSession.Out> outs = callList ? hm.setTextTemplates(hm.quickReplies, list) : hm.setTextTemplates(list, hm.callDeclines);
        if (outs.isEmpty() || !WatchService.sendHostManager(outs)) { status.setText(R.string.faces_connect_first); return; }
        status.setText(R.string.replies_sent);
        render();
    }
}
