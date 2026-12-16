package io.github.nicosp.watchbridge.services;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * The options of one of the watch's built-in faces (ClockType pre-watchface), from the two files the
 * watch sends in mgr_apps_info_res (WATCHFACES.md, "Customising a face"):
 *   &lt;pkg&gt;_settings.xml: Application/Settings/Item name setting_type, with a Title and its Selection ids
 *     (DisplayContent type="name" a label, type="icon_color" "#AARRGGBB");
 *   &lt;pkg&gt;_result.xml: Application/Result version="2.0"/Item name/Selection id, the current choices.
 * A change is the whole result file with one Selection id replaced (mgr_watchface_modify_req "data").
 *
 * Only plain choices are offered: an Item of one of the list types below, and of it only the
 * Selections with no sub-options (SubItem), no text to enter ("editable") and no condition on the
 * phone's apps ("conditional"). Backgrounds, colour pickers and switches are left alone; their result
 * entries are kept as the watch sent them. Ids and names are checked against the settings file and
 * a safe character set, since the watch writes them to its files as they are. Pure Java.
 */
public final class FaceOptions {
    /** setting_type values offered: styles, colours, complications and plain lists. */
    static final Set<String> TYPES = Set.of("layer_bigicon", "layer_coloricon", "layer_smallicon_text", "layer_radio_button",
        "layer_horizontal_list", "listbox");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]{1,120}");

    public static final class Choice {
        /** id: as the watch names it; label: for display; color: 0xAARRGGBB, or null when it isn't a colour. */
        public final String id, label; public final Integer color;
        Choice(String id, String label, Integer color) { this.id = id; this.label = label; this.color = color; }
        @Override public String toString() { return id; }
    }
    public static final class Option {
        public final String name, title, type; public final List<Choice> choices;
        final String dflt;
        Option(String name, String title, String type, List<Choice> choices, String dflt) {
            this.name = name; this.title = title; this.type = type; this.choices = Collections.unmodifiableList(choices); this.dflt = dflt;
        }
        public Choice choice(String id) { for (Choice c : choices) if (c.id.equals(id)) return c; return null; }
    }

    public final String packageName, displayName;
    private final List<Option> options;
    private final String resultXml;
    private final Map<String, String> current = new LinkedHashMap<>();

    private FaceOptions(String pkg, String display, List<Option> options, String resultXml) {
        packageName = pkg; displayName = display; this.options = options; this.resultXml = resultXml;
    }

    /** The face's options, or null when the files don't parse, don't belong to pkg, or offer nothing. */
    public static FaceOptions parse(String pkg, String settingsXml, String resultXml) {
        if (pkg == null || !SAFE.matcher(pkg).matches() || settingsXml == null || resultXml == null) return null;
        try {
            Element app = parseXml(settingsXml), res = parseXml(resultXml);
            if (!pkg.equals(text(child(app, "PackageName"))) || !pkg.equals(text(child(res, "PackageName")))) return null;
            Element settings = child(app, "Settings"), result = child(res, "Result");
            if (settings == null || result == null) return null;
            List<Option> opts = new ArrayList<>();
            Map<String, Integer> titles = new LinkedHashMap<>();
            for (Element item : children(settings, "Item")) {
                String name = item.getAttribute("name"), type = item.getAttribute("setting_type");
                if (!SAFE.matcher(name).matches() || !TYPES.contains(type)) continue;
                List<Choice> cs = new ArrayList<>(); String dflt = null;
                for (Element s : children(item, "Selection")) {
                    String id = s.getAttribute("id");
                    if (!SAFE.matcher(id).matches() || !children(s, "SubItem").isEmpty() || has(s, "editable") || has(s, "conditional")) continue;
                    String label = null; Integer color = null;
                    for (Element d : children(s, "DisplayContent")) {
                        String t = d.getAttribute("type"), v = text(d);
                        if ("name".equals(t) && v != null && !v.isEmpty()) label = label(v);
                        if ("icon_color".equals(t)) color = argb(v);
                    }
                    cs.add(new Choice(id, label != null ? label : label(id), color));
                    if ("true".equals(s.getAttribute("default"))) dflt = id;
                }
                if (cs.size() < 2) continue;                              // nothing to choose
                String title = label(text(child(item, "Title")));
                String sub = text(child(item, "SubTitle"));
                if (sub != null && !sub.isEmpty()) title = (title == null ? "" : title + ": ") + label(sub);
                if (title == null || title.isEmpty()) title = label(name);
                opts.add(new Option(name, title, type, cs, dflt != null ? dflt : cs.get(0).id));
                titles.merge(title, 1, Integer::sum);
            }
            // Two options with the same title (two complication slots, say): number them.
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (int i = 0; i < opts.size(); i++) {
                Option o = opts.get(i);
                if (titles.get(o.title) < 2) continue;
                int n = seen.merge(o.title, 1, Integer::sum);
                opts.set(i, new Option(o.name, o.title + " " + n, o.type, o.choices, o.dflt));
            }
            if (opts.isEmpty()) return null;
            FaceOptions f = new FaceOptions(pkg, label(text(child(res, "DisplayName"))), opts, resultXml);
            for (Element item : children(result, "Item")) {
                Element sel = child(item, "Selection");
                if (sel != null) f.current.put(item.getAttribute("name"), sel.getAttribute("id"));
            }
            return f;
        } catch (Exception e) { return null; }
    }

    public List<Option> options() { return Collections.unmodifiableList(options); }
    public Option option(String name) { for (Option o : options) if (o.name.equals(name)) return o; return null; }
    /** The chosen id of an option: the result file's, else the settings file's default. */
    public String current(String name) {
        Option o = option(name); if (o == null) return null;
        String v = current.get(name);
        return v != null ? v : o.dflt;
    }
    public String resultXml() { return resultXml; }

    /**
     * The whole result file with option name set to choice id, or null when either isn't offered.
     * Everything else is kept byte for byte; the option's entry is replaced (with its sub-options,
     * which belong to the old choice) or added at the end of Result.
     */
    public String changed(String name, String id) {
        Option o = option(name);
        if (o == null || o.choice(id) == null) return null;
        String sel = "<Selection id=\"" + id + "\"/>";
        Matcher r = Pattern.compile("<Result\\b[^>]*>(.*?)</Result>", Pattern.DOTALL).matcher(resultXml);
        if (!r.find()) return null;
        String body = r.group(1);
        Matcher it = Pattern.compile("(<Item\\s+name=\"" + Pattern.quote(name) + "\"\\s*>)(.*?)(</Item>)", Pattern.DOTALL).matcher(body);
        String newBody;
        if (it.find()) newBody = body.substring(0, it.end(1)) + "\n        " + sel + "\n    " + body.substring(it.start(3));
        else {
            String add = "    <Item name=\"" + name + "\">\n        " + sel + "\n    </Item>\n";
            String trimmed = body.replaceAll("\\s+$", "");
            newBody = trimmed + "\n" + add;
        }
        return resultXml.substring(0, r.start(1)) + newBody + resultXml.substring(r.end(1));
    }

    /** A copy with name set to id, once the watch has taken it. */
    public FaceOptions with(String name, String id) {
        String xml = changed(name, id);
        if (xml == null) return this;
        FaceOptions f = new FaceOptions(packageName, displayName, options, xml);
        f.current.putAll(current); f.current.put(name, id);
        return f;
    }

    /**
     * A readable label for a string id the watch didn't translate ("@WDS_CLOCK_MBODY_COLOR" -> "Color",
     * "color_1" -> "Color 1"); text that isn't an id is kept.
     */
    static String label(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return s;
        boolean id = s.startsWith("@") || s.matches("[A-Za-z0-9_.-]+") && !s.contains(" ");
        if (!id) return s;
        if (s.startsWith("@")) s = s.substring(1);
        List<String> words = new ArrayList<>();
        for (String w : s.split("[_.-]+")) {
            if (w.isEmpty() || NOISE.contains(w.toUpperCase(Locale.ROOT)) && s.equals(s.toUpperCase(Locale.ROOT))) continue;
            words.add(w.toLowerCase(Locale.ROOT));
        }
        if (words.isEmpty()) return raw;
        String out = String.join(" ", words);
        return Character.toUpperCase(out.charAt(0)) + out.substring(1);
    }
    private static final Set<String> NOISE = Set.of("WDS", "IDS", "CLOCK", "MBODY", "OPT", "BODY", "TMBODY", "HEADER", "BUTTON", "BUTTON2",
        "SBODY", "ABB", "ABB2", "PD", "M", "HEALTH", "ALM", "S", "ST", "TPLATFORM", "COM", "MHEADER", "TBODY", "OPT2", "HMAX");

    private static Integer argb(String v) {
        if (v == null || !v.trim().matches("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")) return null;
        String h = v.trim().substring(1);
        long x = Long.parseLong(h, 16);
        return h.length() == 6 ? (int) (0xFF000000L | x) : (int) x;
    }
    private static boolean has(Element sel, String displayType) {
        for (Element d : children(sel, "DisplayContent")) if (displayType.equals(d.getAttribute("type"))) return true;
        return false;
    }
    private static Element parseXml(String xml) throws Exception {
        // The watch's files have no doctype; refuse one (entities), as Android's parser ignores disallow-doctype-decl.
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) throw new IllegalArgumentException("doctype");
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        Document d = b.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        return d.getDocumentElement();
    }
    private static Element child(Element e, String tag) {
        if (e == null) return null;
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element && tag.equals(((Element) n).getTagName())) return (Element) n;
        return null;
    }
    private static List<Element> children(Element e, String tag) {
        List<Element> out = new ArrayList<>();
        if (e == null) return out;
        NodeList l = e.getChildNodes();
        for (int i = 0; i < l.getLength(); i++) if (l.item(i) instanceof Element && tag.equals(((Element) l.item(i)).getTagName())) out.add((Element) l.item(i));
        return out;
    }
    private static String text(Element e) { return e == null ? null : e.getTextContent().trim(); }
}
