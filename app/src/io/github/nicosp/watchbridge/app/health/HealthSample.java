package io.github.nicosp.watchbridge.app.health;

/**
 * Neutral health sample decoded from a watch health record, ready to write to
 * Android Health Connect (androidx.health.connect) — the open, standard on-device
 * health store that FOSS apps and Gadgetbridge read/write. This replaces the
 * Samsung Health dependency on the storage side: we never need Samsung Health's
 * proprietary format, only the data values the watch reports.
 */
public final class HealthSample {
    public enum Type { STEPS, HEART_RATE, SLEEP_SESSION, DISTANCE, ACTIVE_CALORIES, STRESS }

    public final Type type;
    public final long startEpochMs;   // record start (or sample time)
    public final long endEpochMs;     // record end (== start for instantaneous)
    public final double value;        // steps count / bpm / metres / kcal / stress score
    public final String unit;         // "count","bpm","m","kcal","session","score"

    public HealthSample(Type type, long startEpochMs, long endEpochMs, double value, String unit) {
        this.type = type; this.startEpochMs = startEpochMs; this.endEpochMs = endEpochMs;
        this.value = value; this.unit = unit;
    }

    /** The Health Connect record class name this maps to (for the writer). */
    public String healthConnectRecord() {
        switch (type) {
            case STEPS:           return "StepsRecord";
            case HEART_RATE:      return "HeartRateRecord";
            case SLEEP_SESSION:   return "SleepSessionRecord";
            case DISTANCE:        return "DistanceRecord";
            case ACTIVE_CALORIES: return "ActiveCaloriesBurnedRecord";
            case STRESS:          return null; // no HC type; keep in app DB or omit
            default:              return null;
        }
    }

    @Override public String toString() {
        return type + "[" + startEpochMs + ".." + endEpochMs + "]=" + value + unit;
    }
}
