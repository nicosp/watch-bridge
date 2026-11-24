package io.github.nicosp.watchbridge.app;

import android.app.Notification;
import android.os.Bundle;
import android.os.Parcelable;

import io.github.nicosp.watchbridge.services.NotificationCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * Notification text as Samsung's plugin converts it for the watch (CommonUtil, NotificationUnitBuilder;
 * NOTIFICATION-WIRE.md): styled text becomes HTML behind Samsung's span marker, everything is capped.
 */
final class NotificationText {
    private NotificationText() {}

    /** CommonUtil.makeHtmlString(obj, true): SpannableString -> cut to 2047 chars, Html.toHtml, marker unless empty; else toString, cap. */
    static String text(CharSequence c) {
        if (c == null) return null;
        if (c.getClass().getSimpleName().equals("SpannableString")) {
            android.text.SpannableString sp = new android.text.SpannableString(c.length() > NotificationCodec.TEXT_CAP ? c.subSequence(0, NotificationCodec.TEXT_CAP - 1) : c);
            String html = android.text.Html.toHtml(sp, android.text.Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE);
            return sp.length() > 0 ? "<*#samsung.v1.span#>" + html : html;
        }
        return NotificationCodec.cap(c.toString());
    }
    /** Plain toString (Samsung: action titles, choices, labels, MessagingStyle text). */
    static String plain(CharSequence c) { return c == null ? null : NotificationCodec.cap(c.toString()); }
    /** NotificationUnitBuilder case 3 (EXTRA_TEXT_LINES): spans -> HTML per line, <span> stripped, marker on line 0 only, no separator;
     *  plain -> each line + "\n", cap 2047, dropped if equal to the content text. */
    static String textLines(CharSequence[] lines, String contentText) {
        if (lines == null || lines.length == 0) return null;
        StringBuilder b = new StringBuilder();
        if (lines[0] != null && lines[0].getClass().getSimpleName().equals("SpannableString")) {
            for (int i = 0; i < lines.length; i++) {
                CharSequence l = lines[i]; if (l == null) continue;
                String h;
                if (l.getClass().getSimpleName().equals("SpannableString")) {
                    android.text.SpannableString sp = new android.text.SpannableString(l.length() > NotificationCodec.TEXT_CAP ? l.subSequence(0, NotificationCodec.TEXT_CAP - 1) : l);
                    h = android.text.Html.toHtml(sp).replaceAll("(?i)<span[^>]*>", "").replaceAll("(?i)</span>", "");
                    if (i == 0) h = "<*#samsung.v1.span#>" + h;
                } else h = l.length() > NotificationCodec.TEXT_CAP ? l.toString().substring(0, NotificationCodec.TEXT_CAP - 1) : l.toString();
                b.append(h);
            }
            return b.toString();
        }
        for (CharSequence l : lines) b.append(l).append('\n');
        String str = b.length() > NotificationCodec.TEXT_CAP ? b.substring(0, NotificationCodec.TEXT_CAP - 1) : b.toString();
        return contentText != null && str.length() > 0 && contentText.equals(str.substring(0, str.length() - 1)) ? null : str;
    }
    static String messagingStyle(Bundle x) {
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs == null || msgs.length == 0) return null;
        List<Object[]> out = new ArrayList<>();
        for (Parcelable p : msgs) {
            if (!(p instanceof Bundle)) continue; Bundle b = (Bundle) p;
            android.app.Person person = b.getParcelable("sender_person", android.app.Person.class);
            CharSequence sender = person != null ? person.getName() : b.getCharSequence("sender");
            out.add(new Object[]{ sender == null ? null : plain(sender), b.getLong("time"), plain(b.getCharSequence("text")) });
        }
        android.app.Person me = x.getParcelable(Notification.EXTRA_MESSAGING_PERSON, android.app.Person.class);
        CharSequence self = me != null ? me.getName() : x.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME);
        return NotificationCodec.messagingStyleJson(self == null ? null : self.toString(), text(x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)), out);
    }
}
