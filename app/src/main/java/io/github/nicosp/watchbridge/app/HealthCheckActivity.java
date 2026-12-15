package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.RequestTracker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Developer options ▸ Health check (Diag): what would otherwise go wrong without a trace. */
public final class HealthCheckActivity extends Activity {
    private LinearLayout root;
    private static final int MENU_REFRESH = 1;

    @Override protected void onCreate(Bundle b) {
        Ui.applyTheme(this);
        super.onCreate(b);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        ScrollView scroll = new ScrollView(this);
        root = Ui.column(this); scroll.addView(root);
        int p = Ui.dp(this, 16); root.setPadding(p, p / 2, p, p);
        setContentView(scroll);
    }
    @Override protected void onResume() { super.onResume(); render(); }
    @Override public boolean onCreateOptionsMenu(Menu m) { Ui.barIcon(m, MENU_REFRESH, R.string.faces_refresh, R.drawable.ic_refresh); return true; }
    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_REFRESH) { render(); return true; }
        return super.onOptionsItemSelected(item);
    }
    @Override public boolean onNavigateUp() { finish(); return true; }

    private CharSequence ago(long t) {
        if (t <= 0) return getString(R.string.diag_never);
        if (System.currentTimeMillis() - t < 60_000) return getString(R.string.diag_just_now);
        return DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
    }

    private void render() {
        root.removeAllViews();
        Diag.load(this);
        Ui.note(this, root, getString(R.string.diag_intro));

        List<Diag.Check> bad = new ArrayList<>(), good = new ArrayList<>();
        for (Diag.Check c : Diag.checks(this)) (c.ok ? good : bad).add(c);
        if (!bad.isEmpty()) {
            LinearLayout s = Ui.section(this, root, getString(R.string.diag_attention));
            for (Diag.Check c : bad) Ui.infoRow(this, s, c.title, c.detail != null ? c.detail : getString(R.string.diag_not_ok));
        }
        LinearLayout ok = Ui.section(this, root, getString(R.string.diag_checks_ok));
        if (good.isEmpty()) Ui.infoRow(this, ok, getString(R.string.diag_none), null);
        for (Diag.Check c : good) Ui.infoRow(this, ok, c.title, getString(R.string.diag_ok));

        LinearLayout feats = Ui.section(this, root, getString(R.string.diag_features));
        boolean any = false;
        for (Map.Entry<String, Diag.Traffic> e : Diag.traffic().entrySet()) {
            Diag.Traffic t = e.getValue();
            if (!Features.enabled(this, e.getKey()) && t.errors == 0) continue;
            any = true;
            String detail = getString(R.string.diag_feature_detail, ago(t.lastIn), t.in, ago(t.lastOut), t.out);
            if (t.errors > 0) detail += "\n" + getString(R.string.diag_feature_errors, t.errors, ago(t.lastErrorAt), t.lastError);
            String label = Features.label(this, e.getKey());
            Ui.infoRow(this, feats, label != null ? label : e.getKey(), detail);
        }
        if (!any) Ui.infoRow(this, feats, getString(R.string.diag_no_traffic), null);

        LinearLayout req = Ui.section(this, root, getString(R.string.diag_requests));
        HostManagerSession hm = WatchService.hostManagerSession();
        int shown = 0;
        if (hm != null) {
            for (Map.Entry<String, Long> w : hm.requests.waiting(System.currentTimeMillis()).entrySet())
                if (w.getValue() > RequestTracker.LATE_MS) { Ui.infoRow(this, req, w.getKey(), getString(R.string.diag_request_waiting, w.getValue() / 1000)); shown++; }
            for (Map.Entry<String, RequestTracker.Stat> e : hm.requests.stats().entrySet()) {
                RequestTracker.Stat s = e.getValue();
                if (s.late == 0 && s.unanswered == 0 && s.lost == 0) continue;
                Ui.infoRow(this, req, e.getKey(), getString(R.string.diag_request_detail, s.sent, s.answered, s.late, s.unanswered, s.lost, s.slowestMs / 1000));
                shown++;
            }
        }
        if (shown == 0) Ui.infoRow(this, req, getString(hm == null ? R.string.diag_requests_none : R.string.diag_requests_ok), null);

        if (ExtraChecks.on(this)) {
            LinearLayout ph = Ui.section(this, root, getString(R.string.diag_phone));
            for (String[] p : ExtraChecks.phone(this)) Ui.infoRow(this, ph, p[0], p[1]);
            LinearLayout hist = Ui.section(this, root, getString(R.string.diag_history));
            List<String> lines = ExtraChecks.historyLines(this);
            if (lines.isEmpty()) Ui.infoRow(this, hist, getString(R.string.diag_history_none), null);
            for (int i = 0; i < Math.min(lines.size(), 15); i++) Ui.infoRow(this, hist, lines.get(i), null);
        }
        LinearLayout log = Ui.section(this, root, getString(R.string.diag_log));
        Ui.infoRow(this, log, getString(R.string.diag_log_size, Formatter.formatShortFileSize(this, DiagLog.size(this))), getString(R.string.diag_log_detail));
        Ui.navRow(this, log, 0, getString(R.string.diag_send_report), getString(R.string.diag_send_report_detail), v -> startActivity(new Intent(this, ReportActivity.class)));
        Ui.navRow(this, log, 0, getString(R.string.watchlogs_title), getString(R.string.watchlogs_detail), v -> startActivity(new Intent(this, WatchLogsActivity.class)));
        Ui.actionRow(this, log, 0, getString(R.string.diag_clear), null, v -> new AlertDialog.Builder(this).setMessage(R.string.diag_clear_confirm)
            .setPositiveButton(R.string.diag_clear, (d, w) -> { Diag.clear(this); ExtraChecks.clear(this); render(); }).setNegativeButton(android.R.string.cancel, null).show());
    }
}
