package io.github.nicosp.watchbridge.services;

/** Writing the small XML documents the watch's host manager takes. */
final class Xml {
    private Xml() {}
    /** <name>value</name>, the value escaped; null: empty. */
    static void el(StringBuilder b, String name, String value) {
        b.append('<').append(name).append('>').append(value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</").append(name).append('>');
    }
}
