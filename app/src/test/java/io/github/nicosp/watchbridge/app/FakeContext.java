package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** A Context for the unit tests: preferences in memory, files in a folder. Anything else throws, as android.jar does. */
final class FakeContext extends ContextWrapper {
    private final File files;
    private final Map<String, Prefs> prefs = new HashMap<>();
    FakeContext(File files) { super(null); this.files = files; }

    @Override public Context getApplicationContext() { return this; }
    @Override public File getFilesDir() { return files; }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs(name); }
    Prefs prefs(String name) { return prefs.computeIfAbsent(name, n -> new Prefs()); }

    /** As Android's: an edit shows only once applied, and string sets are copies. */
    static final class Prefs implements SharedPreferences {
        final Map<String, Object> map = new HashMap<>();
        @SuppressWarnings("unchecked") private <V> V get(String k, V or) { return map.containsKey(k) ? (V) map.get(k) : or; }
        @Override public Map<String, ?> getAll() { return new HashMap<>(map); }
        @Override public String getString(String k, String or) { return get(k, or); }
        @Override public Set<String> getStringSet(String k, Set<String> or) { return get(k, or); }
        @Override public int getInt(String k, int or) { return get(k, or); }
        @Override public long getLong(String k, long or) { return get(k, or); }
        @Override public float getFloat(String k, float or) { return get(k, or); }
        @Override public boolean getBoolean(String k, boolean or) { return get(k, or); }
        @Override public boolean contains(String k) { return map.containsKey(k); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public Editor edit() { return new Edit(); }

        private final class Edit implements Editor {
            private final Map<String, Object> set = new HashMap<>(); private boolean clear;
            private Editor put(String k, Object v) { set.put(k, v); return this; }
            @Override public Editor putString(String k, String v) { return put(k, v); }
            @Override public Editor putStringSet(String k, Set<String> v) { return put(k, v == null ? null : new HashSet<>(v)); }
            @Override public Editor putInt(String k, int v) { return put(k, v); }
            @Override public Editor putLong(String k, long v) { return put(k, v); }
            @Override public Editor putFloat(String k, float v) { return put(k, v); }
            @Override public Editor putBoolean(String k, boolean v) { return put(k, v); }
            @Override public Editor remove(String k) { return put(k, null); }
            @Override public Editor clear() { clear = true; return this; }
            @Override public boolean commit() { apply(); return true; }
            @Override public void apply() {
                if (clear) map.clear();
                set.forEach((k, v) -> { if (v == null) map.remove(k); else map.put(k, v); });
            }
        }
    }
}
