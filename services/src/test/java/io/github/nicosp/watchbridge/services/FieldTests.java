package io.github.nicosp.watchbridge.services;

import io.github.nicosp.watchbridge.testing.Checks;

import org.junit.Test;

/** Reading single fields from the watch's JSON (WatchRouter), and writing its XML (Xml). */
public class FieldTests extends Checks {
    @Test public void numbers() {
        String s = "{\"id\" : 42, \"neg\":-7,\"quoted\":\"13\",\"big\":1797010893000,\"text\":\"x\",\"last\":2147483647,\"over\":2147483648}";
        eq("int", WatchRouter.intField(s, "id"), 42); eq("negative", WatchRouter.intField(s, "neg"), -7); eq("quoted", WatchRouter.intField(s, "quoted"), 13);
        eq("missing", WatchRouter.intField(s, "none"), -1); eq("not a number", WatchRouter.intField(s, "text"), -1);
        eq("largest int", WatchRouter.intField(s, "last"), Integer.MAX_VALUE); eq("too big for an int", WatchRouter.intField(s, "over"), -1); eq("far too big", WatchRouter.intField(s, "big"), -1);
        eq("long", WatchRouter.longField(s, "big"), 1797010893000L); eq("long, missing", WatchRouter.longField(s, "none"), -1);
        eq("cut off", WatchRouter.intField("{\"id\":", "id"), -1);
    }
    @Test public void xml() {
        StringBuilder b = new StringBuilder(); Xml.el(b, "a", "x & <y>"); Xml.el(b, "b", null);
        ok("escaped; null is empty: " + b, b.toString().equals("<a>x &amp; &lt;y&gt;</a><b></b>"));
    }
}
