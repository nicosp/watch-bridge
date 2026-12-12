import io.github.nicosp.watchbridge.testing.Checks;
import org.junit.Test;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.RequestTracker;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Host-manager requests the watch should answer, and whether it did (RequestTracker). */
public class RequestTrackerTests extends Checks {
    @Test public void run() throws Exception {
        RequestTracker t = new RequestTracker();
        t.sent("mgr_sync_time_zone_req", 0);
        ok("a request with no answer by design is not tracked", t.stats().isEmpty() && t.overdue(10 * 60_000).isEmpty());

        t.sent("mgr_clockslist_req", 1_000);
        ok("answered in time: counted, no note", t.received("mgr_clockslist_res", 3_000) == null
            && t.stats().get("mgr_clockslist_req").answered == 1 && t.stats().get("mgr_clockslist_req").slowestMs == 2_000);

        t.sent("mgr_apps_icon_req", 0);
        String late = t.received("mgr_apps_icon_res", 75_000);
        ok("answered after 75 s: late, with a note", late != null && late.contains("mgr_apps_icon_req") && late.contains("75 s")
            && t.stats().get("mgr_apps_icon_req").late == 1);

        t.sent("mgr_wearable_status_req", 0);
        t.sent("mgr_wearable_status_req", 5_000);                          // asked again: still one wait, from the first
        ok("not yet overdue at 119 s", t.overdue(119_000).isEmpty() && t.waiting(119_000).get("mgr_wearable_status_req") == 119_000);
        List<String> over = t.overdue(120_000);
        ok("overdue at 120 s, reported once", over.size() == 1 && over.get(0).startsWith("mgr_wearable_status_req")
            && t.overdue(200_000).isEmpty() && t.stats().get("mgr_wearable_status_req").unanswered == 1);
        ok("an answer after all: late, not unanswered", t.received("mgr_wearable_status_res", 150_000) != null
            && t.stats().get("mgr_wearable_status_req").unanswered == 0 && t.stats().get("mgr_wearable_status_req").late == 1);

        t.sent("mgr_watch_info_req", 100_000);
        t.sent("mgr_widgets_order_req", 0); t.overdue(130_000);
        t.disconnected();
        ok("on disconnect: waiting requests lost; an overdue one stays unanswered", t.stats().get("mgr_watch_info_req").lost == 1
            && t.stats().get("mgr_widgets_order_req").unanswered == 1 && t.stats().get("mgr_widgets_order_req").lost == 0 && t.waiting(0).isEmpty());
        ok("a stray answer is ignored", t.received("mgr_watch_info_res", 1) == null && t.received("other", 1) == null && t.received(null, 1) == null);

        HostManagerSession h = new HostManagerSession("34:14:5F:00:11:22", new WatchAppsTests.Host());
        AtomicReference<String> note = new AtomicReference<>();
        h.requestNote = note::set;
        h.requests.sent("mgr_clockslist_req", System.currentTimeMillis() - 40_000);
        h.onMessage("{\"msgId\":\"mgr_clockslist_res\"}");
        ok("the session resolves answers and passes late notes on", note.get() != null && note.get().startsWith("mgr_clockslist_req answered after"));
    }
}
