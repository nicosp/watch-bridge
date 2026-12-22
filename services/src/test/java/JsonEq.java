import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.Set;
import java.util.TreeSet;

/** Whether two JSON values hold the same, whatever the order of the keys. */
final class JsonEq {
    private JsonEq() {}
    // Works with both desktop org.json and Android's built-in copy (no keySet() or similar() there).
    static Set<String> keysOf(JSONObject o) { Set<String> s = new TreeSet<>(); for (Iterator<String> i = o.keys(); i.hasNext(); ) s.add(i.next()); return s; }
    static boolean eq(Object a, Object b) {
        try {
            if (a instanceof JSONObject && b instanceof JSONObject) {
                JSONObject x = (JSONObject) a, y = (JSONObject) b;
                if (!keysOf(x).equals(keysOf(y))) return false;
                for (String k : keysOf(x)) if (!eq(x.get(k), y.get(k))) return false;
                return true;
            }
            if (a instanceof JSONArray && b instanceof JSONArray) {
                JSONArray x = (JSONArray) a, y = (JSONArray) b;
                if (x.length() != y.length()) return false;
                for (int i = 0; i < x.length(); i++) if (!eq(x.get(i), y.get(i))) return false;
                return true;
            }
            if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
            return a == null ? b == null : a.equals(b);
        } catch (Exception e) { return false; }
    }
}
