package io.github.nicosp.watchbridge.services;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Host-manager requests the watch should answer, and whether it did (diagnostics). Only requests
 * whose "_res" HostManagerSession handles are tracked: the others (time, locale, hide apps,
 * message delivery…) get no answer by design.
 *
 * An answer after LATE_MS counts as late (the Watch3 sends app icons about 75 s after asking, and
 * anything queued behind them waits too); none after OVERDUE_MS counts as unanswered, once. A
 * request still waiting when the connection drops counts as lost.
 */
public final class RequestTracker {
    public static final long LATE_MS = 30_000, OVERDUE_MS = 120_000;
    /** The requests Watch Bridge sends whose answer it handles. */
    public static final Set<String> ANSWERED = Set.of(
        "mgr_about_gear_battery_storage_ram_info_req", "mgr_application_launch_req", "mgr_apps_icon_req", "mgr_apps_info_req",
        "mgr_apps_order_req", "mgr_app_user_agreement_req", "mgr_clock_set_idle_req", "mgr_clockslist_req", "mgr_clocks_order_req",
        "mgr_get_app_icon_req", "mgr_packageSize_req", "mgr_setting_apps_order_type_req",
        "mgr_setupwizard_eula_finished_req", "mgr_sync_init_setting_req", "mgr_wapps_install_req", "mgr_wapps_uninstall_req",
        "mgr_watch_info_req", "mgr_wearable_ready_for_restore_req", "mgr_wearable_status_req", "mgr_widgets_order_req");

    /** Per request type. */
    public static final class Stat { public int sent, answered, late, unanswered, lost; public long slowestMs; }
    private final Map<String, Long> pending = new LinkedHashMap<>();        // request -> when the oldest unanswered one went out
    private final Map<String, Boolean> reported = new LinkedHashMap<>();
    private final Map<String, Stat> stats = new LinkedHashMap<>();

    private Stat stat(String req) { return stats.computeIfAbsent(req, k -> new Stat()); }

    /** A request went to the watch. */
    public synchronized void sent(String msgId, long now) {
        if (msgId == null || !ANSWERED.contains(msgId)) return;
        stat(msgId).sent++;
        if (!pending.containsKey(msgId)) { pending.put(msgId, now); reported.remove(msgId); }
    }

    /** A message came from the watch. Returns a note when it answers a request late (to log), else null. */
    public synchronized String received(String msgId, long now) {
        if (msgId == null || !msgId.endsWith("_res")) return null;
        String req = msgId.substring(0, msgId.length() - 4) + "_req";
        Long at = pending.remove(req);
        if (at == null) return null;
        boolean wasReported = reported.remove(req) != null;
        long took = now - at;
        Stat st = stat(req); st.answered++; st.slowestMs = Math.max(st.slowestMs, took);
        if (wasReported) st.unanswered--;                                   // it came after all: late, not missing
        if (took > LATE_MS) { st.late++; return req + " answered after " + (took / 1000) + " s"; }
        return null;
    }

    /** Requests that have now waited OVERDUE_MS, each reported once (to log). */
    public synchronized List<String> overdue(long now) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Long> e : pending.entrySet())
            if (now - e.getValue() >= OVERDUE_MS && !reported.containsKey(e.getKey())) {
                reported.put(e.getKey(), true); stat(e.getKey()).unanswered++;
                out.add(e.getKey() + " not answered in " + ((now - e.getValue()) / 1000) + " s");
            }
        return out;
    }

    /** The connection ended: what was still waiting is lost (not counted as the watch ignoring it). */
    public synchronized void disconnected() {
        for (String req : pending.keySet()) if (!reported.containsKey(req)) stat(req).lost++;   // already counted as unanswered: stays so
        pending.clear(); reported.clear();
    }

    public synchronized Map<String, Stat> stats() {
        Map<String, Stat> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Stat> e : stats.entrySet()) {
            Stat s = new Stat(), o = e.getValue();
            s.sent = o.sent; s.answered = o.answered; s.late = o.late; s.unanswered = o.unanswered; s.lost = o.lost; s.slowestMs = o.slowestMs;
            copy.put(e.getKey(), s);
        }
        return copy;
    }
    /** Requests waiting now, with how long. */
    public synchronized Map<String, Long> waiting(long now) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : pending.entrySet()) m.put(e.getKey(), now - e.getValue());
        return m;
    }
}
