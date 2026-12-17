package io.github.nicosp.watchbridge.services;

import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * The watch's own settings, as Samsung's phone mirrors them (docs/services/hostmanager/SETTINGS.md):
 * one XML file per category, which the watch's settings app (com.samsung.clocksetting.service)
 * sends whole after the phone asks, and changes one value at a time.
 * <pre>
 *   P mgr_host_message_delivery_req {to: com.samsung.clocksetting.service,
 *       data: "{msgId: gear_setting_mirroring_sync_req, category: all, action: fullsync}"}
 *   W mgr_app_message_delivery_req {from, data: "{msgId: gear_setting_mirroring_sync_req,
 *       category: sound|display|advancedfeatures|…, action: fullsync, value: &lt;the category's XML&gt;}"}
 *   P/W the same with action "changed", tag, parenttag (the element's parent; the root for a
 *       top-level one), [attribute,] value: one setting. No answer.
 * </pre>
 * (Samsung: SettingManager.sendToWMS / createJsonObject / updateElement / updateAttribute.)
 * The phone may change only the settings in {@link #SETTINGS}; everything else (accessibility,
 * quick settings, keyboard, a whole file) is never sent.
 */
public final class WatchSettings {
    public static final String TARGET = "com.samsung.clocksetting.service";
    public static final String MSG = "gear_setting_mirroring_sync_req";

    public enum Kind { BOOL, CHOICE, LEVEL, DAYS }
    /**
     * A setting the phone may change. CHOICE: values (text) or, with attribute "index", the watch's item list; LEVEL: min..max;
     * DAYS: days of the week, "0,1,…,6" with 0 = Sunday, ascending, at least one.
     */
    public static final class Def {
        public final String id, category, tag, parent, attribute; public final Kind kind;
        public final List<String> values; public final int min, max;
        Def(String id, String category, String tag, String parent, String attribute, Kind kind, List<String> values, int min, int max) {
            this.id = id; this.category = category; this.tag = tag; this.parent = parent; this.attribute = attribute;
            this.kind = kind; this.values = values; this.min = min; this.max = max;
        }
    }
    private static Def bool(String id, String cat, String tag, String parent) { return new Def(id, cat, tag, parent, null, Kind.BOOL, List.of(), 0, 1); }

    public static final String DND_NOW = "dnd_now", DND_SCHEDULED = "dnd_scheduled", DND_START = "dnd_start", DND_END = "dnd_end", DND_DAYS = "dnd_days", DND_UNTIL = "dnd_until",
        THEATER = "theater", THEATER_HOURS = "theater_hours", GOODNIGHT = "goodnight", SOUND_MODE = "sound_mode", VIBRATION = "vibration", VIBRATE_WITH_SOUND = "vibrate_with_sound",
        TOUCH_SOUND = "touch_sound", BRIGHTNESS = "brightness", AUTO_LOW_BRIGHTNESS = "auto_low_brightness", SCREEN_TIMEOUT = "screen_timeout",
        ALWAYS_ON = "always_on", NOTI_INDICATOR = "noti_indicator", WAKE_GESTURE = "wake_gesture", WAKE_BEZEL = "wake_bezel", WAKE_TOUCH = "wake_touch",
        EASY_MUTE = "easy_mute", GESTURE_ANSWER = "gesture_answer", TOUCH_SENSITIVITY = "touch_sensitivity", GOODNIGHT_DAILY = "goodnight_daily",
        DOUBLE_PRESS = "double_press", PRESS_AND_HOLD = "press_and_hold",
        VOL_RINGTONE = "vol_ringtone", VOL_MEDIA = "vol_media", VOL_NOTIFICATION = "vol_notification", VOL_SYSTEM = "vol_system", VOL_BIXBY = "vol_bixby",
        NOTI_VIBRATION = "noti_vibration", RING_VIBRATION = "ring_vibration", LONG_VIBRATION = "long_vibration", HOURLY_CHIME = "hourly_chime",
        TICKING_SOUND = "ticking_sound", SCREEN_LOCK_SOUND = "screen_lock_sound", CHARGING_SOUND = "charging_sound", KEYPAD_TONE = "keypad_tone",
        VIBRATION_FEEDBACK = "vibration_feedback", CHARGING_INFO = "charging_info", STATUS_ICONS = "status_icons", ONGOING_ICON = "ongoing_icon",
        ONGOING_POSITION = "ongoing_position", SHOW_LAST_APP = "show_last_app", RINGTONE = "ringtone", NOTI_SOUND = "noti_sound";
    /**
     * The notification sounds by number: a fixed table in each watch's setting-service (_setCurrentNotiTone), which differs
     * between generations, so Samsung's plugins carry one list each (HostManagerUtils): the Gear S plugin's (Gear S2, S3,
     * Sport; read from the Gear S3's R760XXU2FTD4) has Ding Dong and Tick Tock where the others' (Galaxy Watch, Watch
     * Active, Active2, Watch3; read from the Watch3's R850XXU1DWK2) have Sky and Soft Chime. The watch reports 0 for any
     * other sound.
     */
    public static final List<String> NOTI_SOUND_NAMES = List.of("Beep", "Chirp", "Flicker", "Handbell", "Knock Knock", "Music Box", "Sky", "Soft Chime", "Ticking Clock", "Wine Cork"),
        NOTI_SOUND_NAMES_GEAR_S = List.of("Beep", "Chirp", "Ding Dong", "Flicker", "Handbell", "Knock Knock", "Music Box", "Tick Tock", "Ticking Clock", "Wine Cork");
    /** The notification sound names for this model (mgr_watch_info_res model_name, e.g. "SM-R850"): the Gear S plugin's
     *  watches (SM-R7xx: Gear S2 and S3; SM-R600: Gear Sport) have their own; null or another model: the newer list. */
    public static List<String> notiSoundNames(String model) {
        String m = model == null ? "" : model.trim().toUpperCase(java.util.Locale.ROOT);
        return m.matches("SM-R7\\d\\d.*") || m.startsWith("SM-R600") ? NOTI_SOUND_NAMES_GEAR_S : NOTI_SOUND_NAMES;
    }
    /** The volumes, as the watch's sound settings list them. */
    public static final List<String> VOLUMES = List.of(VOL_RINGTONE, VOL_MEDIA, VOL_NOTIFICATION, VOL_SYSTEM, VOL_BIXBY);
    /** The settings Watch Bridge shows and may change, as Samsung's settings screens send them. */
    public static final Map<String, Def> SETTINGS;
    static {
        Map<String, Def> m = new LinkedHashMap<>();
        for (Def d : new Def[] {
            bool(DND_NOW, "advancedfeatures", "enabled", "dndTurnOnNow"),
            // "Turn on now" until a time, "HH:mm" (the next day if it has passed): the watch sets an end alarm and turns DND on.
            new Def(DND_UNTIL, "advancedfeatures", "endTime", "dndTurnOnNow", null, Kind.CHOICE, List.of(), 0, 0),
            bool(DND_SCHEDULED, "advancedfeatures", "enabled", "dndScheduled"),
            new Def(DND_START, "advancedfeatures", "startTime", "dndScheduled", null, Kind.CHOICE, List.of(), 0, 0),   // "HH:mm"
            new Def(DND_END, "advancedfeatures", "endTime", "dndScheduled", null, Kind.CHOICE, List.of(), 0, 0),
            new Def(DND_DAYS, "advancedfeatures", "day", "dndScheduled", null, Kind.DAYS, List.of(), 0, 6),
            bool(THEATER, "advancedfeatures", "theaterMode", "advancedFeatures"),
            // How long theater mode stays on, in hours: the watch accepts 1-4 (its own list) and refuses anything else.
            new Def(THEATER_HOURS, "advancedfeatures", "theaterMode", "advancedFeatures", "index", Kind.LEVEL, List.of(), 1, 4),
            bool(GOODNIGHT, "advancedfeatures", "goodNightMode", "advancedFeatures"),
            bool(WAKE_GESTURE, "advancedfeatures", "wakeUpGesture", "advancedFeatures"),
            bool(WAKE_BEZEL, "advancedfeatures", "bezelWakeUp", "advancedFeatures"),
            bool(WAKE_TOUCH, "advancedfeatures", "touchWakeUp", "advancedFeatures"),
            new Def(SOUND_MODE, "sound", "soundmode", "soundSetting", null, Kind.CHOICE, List.of("sound", "vibrate", "mute"), 0, 0),
            new Def(VIBRATION, "sound", "vibrationIntensity", "soundSetting", "index", Kind.CHOICE, List.of(), 0, 0),
            bool(VIBRATE_WITH_SOUND, "sound", "vibrateWithSound", "soundSetting"),
            bool(TOUCH_SOUND, "sound", "touchSound", "soundSetting"),
            new Def(BRIGHTNESS, "display", "brightness", "displaySetting", null, Kind.LEVEL, List.of(), 1, 10),
            bool(AUTO_LOW_BRIGHTNESS, "display", "autoLowBrightness", "displaySetting"),
            new Def(SCREEN_TIMEOUT, "display", "screenTimeout", "displaySetting", "index", Kind.CHOICE, List.of(), 0, 0),
            bool(ALWAYS_ON, "watchface", "watchAlwaysOn", "watchface"),
            bool(NOTI_INDICATOR, "watchface", "notiIndicator", "watchface"),
            // Samsung's other settings screens (HOSTMANAGER.md §5.3); tags as the Watch3 lists them.
            bool(EASY_MUTE, "advancedfeatures", "smartGestureEasyMute", "advancedFeatures"),       // cover the screen or turn the wrist to mute calls and alarms
            bool(GESTURE_ANSWER, "advancedfeatures", "smartGesturePhone", "advancedFeatures"),     // shake twice to answer a call
            bool(TOUCH_SENSITIVITY, "advancedfeatures", "touchSensitivity", "advancedFeatures"),   // works with gloves
            bool(GOODNIGHT_DAILY, "advancedfeatures", "turnOnDaily", "advancedFeatures"),          // goodnight mode with the bedtime DND schedule
            // The Home key: an index into the watch's own list; items it marks enabled="0" are refused.
            new Def(DOUBLE_PRESS, "advancedfeatures", "doublePress", "advancedFeatures", "index", Kind.CHOICE, List.of(), 0, 0),
            new Def(PRESS_AND_HOLD, "advancedfeatures", "pressAndHold", "advancedFeatures", "index", Kind.CHOICE, List.of(), 0, 0),
            // Volumes: the Watch3 sent 7-11; Tizen's range 0-15 is inferred.
            new Def(VOL_RINGTONE, "sound", "ringtone", "volume", null, Kind.LEVEL, List.of(), 0, 15),
            new Def(VOL_MEDIA, "sound", "media", "volume", null, Kind.LEVEL, List.of(), 0, 15),
            new Def(VOL_NOTIFICATION, "sound", "notification", "volume", null, Kind.LEVEL, List.of(), 0, 15),
            new Def(VOL_SYSTEM, "sound", "system", "volume", null, Kind.LEVEL, List.of(), 0, 15),
            new Def(VOL_BIXBY, "sound", "bixby", "volume", null, Kind.LEVEL, List.of(), 0, 15),
            new Def(NOTI_VIBRATION, "sound", "notificationVibration", "soundSetting", "index", Kind.CHOICE, List.of(), 0, 0),
            new Def(RING_VIBRATION, "sound", "ringtoneVibration", "soundSetting", "index", Kind.CHOICE, List.of(), 0, 0),
            bool(LONG_VIBRATION, "sound", "longVibration", "soundSetting"),
            bool(HOURLY_CHIME, "sound", "hourlyChime", "soundSetting"),                           // Samsung sends it under sound (HMSystemSounds)
            bool(TICKING_SOUND, "sound", "tickingSound", "soundSetting"),
            bool(SCREEN_LOCK_SOUND, "sound", "screenLockSound", "soundSetting"),
            bool(CHARGING_SOUND, "sound", "chargingSound", "soundSetting"),
            bool(KEYPAD_TONE, "sound", "dialingKeypadTone", "soundSetting"),
            bool(VIBRATION_FEEDBACK, "sound", "vibrationFeedback", "soundSetting"),
            bool(CHARGING_INFO, "display", "showChargingInfo", "displaySetting"),
            // How long the watch reopens the last app when the screen comes back on: 0 within 20 s, 1 within 2 min,
            // 2 within 1 h (the watch's own three options; the number is the text of showLastApp, no list is sent).
            new Def(SHOW_LAST_APP, "display", "showLastApp", "displaySetting", null, Kind.LEVEL, List.of(), 0, 2),
            bool(STATUS_ICONS, "watchface", "showStatus", "watchface"),
            bool(ONGOING_ICON, "watchface", "ongoingIcon", "watchface"),
            // Where the ongoing-activity icon sits: 0 bottom centre, 1 bottom right, 2 bottom left.
            new Def(ONGOING_POSITION, "watchface", "ongoingPosition", "watchface", null, Kind.LEVEL, List.of(), 0, 2),
            // The ringtone: an index into the watch's own list (its names; user tones too), then highlightsOnly "false" (HMRingToneListAdapter).
            new Def(RINGTONE, "sound", "ringtoneList", "soundSetting", "index", Kind.CHOICE, List.of(), 0, 0),
            // The notification sound: a number into a list the watch doesn't send (NOTI_SOUND_NAMES).
            new Def(NOTI_SOUND, "sound", "notificationSound", "soundSetting", null, Kind.CHOICE, List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9"), 0, 0),
        }) m.put(d.id, d);
        SETTINGS = Collections.unmodifiableMap(m);
    }

    /** One element of a category: its text, attributes and &lt;item&gt; children. */
    private static final class Value { String text; final Map<String, String> attrs = new HashMap<>(); final List<String> items = new ArrayList<>(); final Set<Integer> disabled = new HashSet<>(); }
    private final Map<String, Map<String, Value>> cats = new LinkedHashMap<>();   // category -> "parent/tag" -> value
    private boolean lastFull;

    /**
     * The inner message that stops the watch's volume preview: a volume change makes it play a sample
     * tone until this (Samsung's volume screen sends it when it closes: HMVolumeFragment.onStop,
     * SettingManager action 5).
     */
    public static String prelistenFinish() { return prelistenFinish(true); }
    /** volume false: the same for a ringtone or notification sound's sample, without tag or parenttag (HMRingToneListFragment.onStop). */
    public static String prelistenFinish(boolean volume) {
        try {
            JSONObject o = new JSONObject().put("msgId", MSG).put("category", "sound").put("action", "prelisten");
            if (volume) o.put("tag", "volume").put("parenttag", "soundSetting");
            return o.put("value", "finish").toString();
        } catch (JSONException e) { throw new RuntimeException(e); }
    }
    /** Messages that go right after a change: for the ringtone, highlightsOnly "false", as Samsung. */
    public synchronized List<String> followUps(String id) {
        if (!RINGTONE.equals(id)) return List.of();
        Def d = SETTINGS.get(id); Value v = value(d);
        if (v == null) return List.of();
        v.attrs.put("highlightsOnly", "false");
        try {
            return List.of(new JSONObject().put("msgId", MSG).put("category", d.category).put("action", "changed").put("tag", d.tag)
                .put("parenttag", d.parent).put("attribute", "highlightsOnly").put("value", "false").toString());
        } catch (JSONException e) { throw new RuntimeException(e); }
    }
    /** The inner message that asks the watch for every category (no value: it only reads). */
    public static String fullSyncRequest() {
        try { return new JSONObject().put("msgId", MSG).put("category", "all").put("action", "fullsync").toString(); }
        catch (JSONException e) { throw new RuntimeException(e); }
    }

    /** A settings message from the watch (the inner JSON). Returns the category it changed, or null. */
    public synchronized String accept(JSONObject in) {
        if (in == null || !MSG.equals(in.optString("msgId"))) return null;
        String cat = in.optString("category", ""), action = in.optString("action", "");
        if (cat.isEmpty()) return null;
        if ("fullsync".equals(action)) {
            Map<String, Value> read = parse(in.optString("value", ""));
            if (read == null) return null;
            cats.put(cat, read); lastFull = true;
            return cat;
        }
        if ("changed".equals(action)) {
            Map<String, Value> c = cats.get(cat);
            String tag = in.optString("tag", ""), parent = in.optString("parenttag", ""), attr = in.optString("attribute", "");
            if (c == null || tag.isEmpty()) return null;
            Value v = c.computeIfAbsent(parent + "/" + tag, k -> new Value());
            String value = in.optString("value", "");
            if (attr.isEmpty()) v.text = value; else v.attrs.put(attr, value);
            lastFull = false;
            return cat;
        }
        return null;
    }

    private static Map<String, Value> parse(String xml) {
        if (xml == null || xml.isEmpty()) return null;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setExpandEntityReferences(false);
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}   // the watch's XML has none
            Document d = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            Map<String, Value> out = new LinkedHashMap<>();
            walk(d.getDocumentElement(), out);
            return out;
        } catch (Exception e) { return null; }
    }
    private static void walk(Element e, Map<String, Value> out) {
        NodeList k = e.getChildNodes();
        for (int i = 0; i < k.getLength(); i++) {
            Node n = k.item(i);
            if (!(n instanceof Element)) continue;
            Element c = (Element) n;
            if ("item".equals(c.getTagName())) continue;
            Value v = new Value();
            for (int a = 0; a < c.getAttributes().getLength(); a++) v.attrs.put(c.getAttributes().item(a).getNodeName(), c.getAttributes().item(a).getNodeValue());
            boolean hasElements = false;
            NodeList g = c.getChildNodes();
            for (int j = 0; j < g.getLength(); j++) if (g.item(j) instanceof Element) {
                hasElements = true;
                Element it = (Element) g.item(j);
                if ("item".equals(it.getTagName())) {
                    if ("0".equals(it.getAttribute("enabled"))) v.disabled.add(v.items.size());   // listed, but not offered now
                    v.items.add(itemText(it));
                }
            }
            if (!hasElements) v.text = c.getTextContent().trim();
            else if (v.items.isEmpty()) v.text = directText(c);
            out.put(e.getTagName() + "/" + c.getTagName(), v);
            walk(c, out);
        }
    }
    /** An item's text, or for &lt;item&gt;&lt;name/&gt;…&lt;/item&gt; its name. */
    private static String itemText(Element it) {
        NodeList names = it.getElementsByTagName("name");
        return (names.getLength() > 0 ? names.item(0).getTextContent() : it.getTextContent()).trim();
    }
    private static String directText(Element c) {
        StringBuilder b = new StringBuilder();
        NodeList g = c.getChildNodes();
        for (int j = 0; j < g.getLength(); j++) if (g.item(j).getNodeType() == Node.TEXT_NODE) b.append(g.item(j).getNodeValue());
        return b.toString().trim();
    }

    public synchronized boolean known() { return !cats.isEmpty(); }
    /** Whether the last message accepted was a whole file (fullsync), not one change made on the watch. */
    public synchronized boolean lastWasFullSync() { return lastFull; }
    public synchronized boolean known(String category) { return cats.containsKey(category); }
    private Value value(Def d) { Map<String, Value> c = cats.get(d.category); return c == null ? null : c.get(d.parent + "/" + d.tag); }
    /** Whether the watch has this setting (its category arrived and lists it). */
    public synchronized boolean has(String id) { Def d = SETTINGS.get(id); return d != null && value(d) != null; }
    /** The setting's value as the watch sent it (the attribute's for an indexed choice), or null. */
    public synchronized String get(String id) {
        Def d = SETTINGS.get(id); Value v = d == null ? null : value(d);
        if (v == null) return null;
        return d.attribute != null ? v.attrs.get(d.attribute) : v.text;
    }
    public synchronized boolean on(String id) { return "true".equalsIgnoreCase(get(id)); }
    /** DND_DAYS as a set of days, 0 = Sunday … 6 = Saturday (empty when unknown). */
    public synchronized boolean[] days(String id) {
        boolean[] d = new boolean[7]; String v = get(id);
        if (v != null) for (String x : v.split(",")) { x = x.trim(); if (x.matches("[0-6]")) d[x.charAt(0) - '0'] = true; }
        return d;
    }
    /** The DND_DAYS value for a set of days, or null when none is chosen. */
    public static String daysValue(boolean[] d) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 7; i++) if (d[i]) b.append(b.length() == 0 ? "" : ",").append(i);
        return b.length() == 0 ? null : b.toString();
    }
    /** Whether the watch marks this option of an indexed choice as not available (enabled="0"). */
    public synchronized boolean disabled(String id, int index) {
        Def d = SETTINGS.get(id); Value v = d == null ? null : value(d);
        return v != null && v.disabled.contains(index);
    }
    /** An indexed choice's options as the watch lists them (empty otherwise). */
    public synchronized List<String> items(String id) {
        Def d = SETTINGS.get(id); Value v = d == null ? null : value(d);
        return v == null ? List.of() : new ArrayList<>(v.items);
    }

    /**
     * The inner "changed" message that sets this setting, or null when the phone may not change it, the
     * watch hasn't listed it, or the value is out of range. The phone's copy is updated at once, as Samsung's.
     */
    public synchronized String change(String id, String value) {
        Def d = SETTINGS.get(id); Value v = d == null ? null : value(d);
        if (v == null || value == null || !valid(d, v, value)) return null;
        if (d.attribute != null) v.attrs.put(d.attribute, value); else v.text = value;
        Value now = value(SETTINGS.get(DND_NOW));                       // what the watch does as well (setValueDndTurnOnNow)
        if (id.equals(DND_UNTIL) && now != null) now.text = "true";
        Value until = value(SETTINGS.get(DND_UNTIL));
        if (id.equals(DND_NOW) && until != null) until.text = "";       // on or off by hand: no end time
        try {
            JSONObject o = new JSONObject().put("msgId", MSG).put("category", d.category).put("action", "changed")
                .put("tag", d.tag).put("parenttag", d.parent);
            if (d.attribute != null) o.put("attribute", d.attribute);
            return o.put("value", value).toString();
        } catch (JSONException e) { throw new RuntimeException(e); }
    }
    private static boolean valid(Def d, Value v, String value) {
        switch (d.kind) {
            case BOOL: return "true".equals(value) || "false".equals(value);
            case DAYS: {
                if (!value.matches("[0-6](,[0-6])*")) return false;
                int last = -1;
                for (String x : value.split(",")) { int n = x.charAt(0) - '0'; if (n <= last) return false; last = n; }
                return true;
            }
            case LEVEL:
                try { int n = Integer.parseInt(value); return n >= d.min && n <= d.max; } catch (NumberFormatException e) { return false; }
            default:
                if (d.attribute != null) {
                    try { int n = Integer.parseInt(value); return n >= 0 && n < v.items.size() && !v.disabled.contains(n); } catch (NumberFormatException e) { return false; }
                }
                if (!d.values.isEmpty()) return d.values.contains(value);
                return value.matches("([01][0-9]|2[0-3]):[0-5][0-9]");                            // DND times, "HH:mm"
        }
    }
}
