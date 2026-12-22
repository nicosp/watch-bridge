package io.github.nicosp.watchbridge.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.NotificationManager;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import org.junit.Test;

import java.util.List;
import java.util.function.Function;

/** Which notifications go to the watch, and how they alert there. */
public class ForwardRulesTests {
    private static final String MESSAGING = "android.app.Notification$MessagingStyle", MEDIA = "android.app.Notification$MediaStyle", CALL = "android.app.Notification$CallStyle";
    private static final int MUTED = NotificationCodec.ALERT_MUTED, VIBRATE = NotificationCodec.ALERT_VIBRATE, SOUND = NotificationCodec.ALERT_SOUND;

    @Test public void whatIsForwarded() {
        assertTrue(ForwardRules.candidate(false, null, 0, false)); assertTrue(ForwardRules.candidate(false, MESSAGING, Notification.FLAG_AUTO_CANCEL, false));
        assertFalse("our own", ForwardRules.candidate(true, MESSAGING, 0, false));
        assertFalse("music has its own service", ForwardRules.candidate(false, MEDIA, 0, false));
        assertFalse("AndroidX media too", ForwardRules.candidate(false, "androidx.media.app.NotificationCompat$DecoratedMediaCustomViewStyle MediaStyle", 0, false));
        assertFalse("downloads, navigation", ForwardRules.candidate(false, null, Notification.FLAG_ONGOING_EVENT, false));
        assertFalse(ForwardRules.candidate(false, null, Notification.FLAG_FOREGROUND_SERVICE, false));
        assertTrue("an app's incoming call is ongoing", ForwardRules.candidate(false, CALL, Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE, true));
        assertFalse("not even a call from ourselves", ForwardRules.candidate(true, CALL, Notification.FLAG_ONGOING_EVENT, true));
    }

    @Test public void incomingCallsOfApps() {
        assertTrue(ForwardRules.voipIncoming("call", CALL, 1));
        assertFalse("ongoing call", ForwardRules.voipIncoming("call", CALL, 2)); assertFalse("screening", ForwardRules.voipIncoming("call", CALL, 3));
        assertFalse(ForwardRules.voipIncoming("msg", CALL, 1)); assertFalse(ForwardRules.voipIncoming(null, CALL, 1));
        assertFalse(ForwardRules.voipIncoming("call", MESSAGING, 1)); assertFalse(ForwardRules.voipIncoming("call", null, 1));
    }

    @Test public void quietOnesStayOnThePhone() {
        assertTrue(ForwardRules.quiet(NotificationManager.IMPORTANCE_LOW)); assertTrue(ForwardRules.quiet(NotificationManager.IMPORTANCE_MIN)); assertTrue(ForwardRules.quiet(NotificationManager.IMPORTANCE_NONE));
        assertFalse(ForwardRules.quiet(NotificationManager.IMPORTANCE_DEFAULT)); assertFalse(ForwardRules.quiet(NotificationManager.IMPORTANCE_HIGH));
        assertFalse("unknown: forwarded", ForwardRules.quiet(NotificationManager.IMPORTANCE_UNSPECIFIED));
    }

    @Test public void howTheWatchAlerts() {
        int def = NotificationManager.IMPORTANCE_DEFAULT;
        assertEquals(VIBRATE | SOUND, ForwardRules.alert(def, true, true, true)); assertEquals(VIBRATE, ForwardRules.alert(def, true, true, false)); assertEquals(SOUND, ForwardRules.alert(def, true, false, true));
        assertEquals("silent channel: shown, muted", MUTED, ForwardRules.alert(def, true, false, false));
        assertEquals("Do Not Disturb: shown, muted", MUTED, ForwardRules.alert(NotificationManager.IMPORTANCE_HIGH, false, true, true));
        assertEquals("low: no popup, whatever else", 0, ForwardRules.alert(NotificationManager.IMPORTANCE_LOW, false, true, true));
    }

    @Test public void whenItDoesNotAlertAgain() {
        int once = Notification.FLAG_ONLY_ALERT_ONCE, summary = Notification.FLAG_GROUP_SUMMARY, all = Notification.GROUP_ALERT_ALL;
        assertFalse("the first time it does", ForwardRules.noAlert(false, once, null, all)); assertTrue(ForwardRules.noAlert(true, once, null, all));
        assertFalse("an update normally does", ForwardRules.noAlert(true, 0, null, all));
        assertFalse(ForwardRules.noAlert(false, summary, "g", all)); assertFalse(ForwardRules.noAlert(false, 0, "g", all));
        assertTrue("only the children alert: not the summary", ForwardRules.noAlert(false, summary, "g", Notification.GROUP_ALERT_CHILDREN)); assertFalse(ForwardRules.noAlert(false, 0, "g", Notification.GROUP_ALERT_CHILDREN));
        assertTrue("only the summary alerts: not a child", ForwardRules.noAlert(false, 0, "g", Notification.GROUP_ALERT_SUMMARY)); assertFalse(ForwardRules.noAlert(false, summary, "g", Notification.GROUP_ALERT_SUMMARY));
        assertFalse("not in a group", ForwardRules.noAlert(false, 0, null, Notification.GROUP_ALERT_SUMMARY));
    }

    @Test public void threeButtonsAtMost() {
        Function<String, String> title = a -> a.equals("-") ? null : a.substring(0, a.length() - 1);   // "Reply1" -> "Reply"
        assertEquals(List.of("Reply1", "Read1", "Mute1"), ForwardRules.buttons(new String[]{ "Reply1", "-", "Reply2", "Read1", "Mute1", "Open1" }, title));
        assertTrue(ForwardRules.buttons(null, title).isEmpty()); assertTrue(ForwardRules.buttons(new String[0], title).isEmpty());
    }
}
