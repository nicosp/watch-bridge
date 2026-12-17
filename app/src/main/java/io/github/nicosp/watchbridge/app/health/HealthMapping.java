package io.github.nicosp.watchbridge.app.health;

import java.util.ArrayList;
import java.util.List;

/**
 * Maps the watch's health record field values (see docs/services/health/HEALTH.md:
 * PedoResultRecord, SHeartRateResultRecord, SleepResultRecord, StressResultRecord)
 * to neutral HealthSamples for Android Health Connect. Pure value/unit/timestamp
 * logic — unit-testable without a device or androidx. Field extraction from the
 * raw watch wire format is TODO(capture); these take the already-decoded values.
 */
public final class HealthMapping {
    private HealthMapping() {}

    /** PedoResultRecord -> steps + distance + active-calories samples for one window. */
    public static List<HealthSample> fromPedometer(long startMs, long endMs,
            int totalSteps, double distanceMeters, double calories) {
        List<HealthSample> out = new ArrayList<>();
        if (totalSteps > 0)     out.add(new HealthSample(HealthSample.Type.STEPS, startMs, endMs, totalSteps, "count"));
        if (distanceMeters > 0) out.add(new HealthSample(HealthSample.Type.DISTANCE, startMs, endMs, distanceMeters, "m"));
        if (calories > 0)       out.add(new HealthSample(HealthSample.Type.ACTIVE_CALORIES, startMs, endMs, calories, "kcal"));
        return out;
    }

    /** A single heart-rate sample (bpm) at a point in time. */
    public static HealthSample fromHeartRate(long timeMs, int bpm) {
        return new HealthSample(HealthSample.Type.HEART_RATE, timeMs, timeMs, bpm, "bpm");
    }

    /** Sleep session (start..end). Stages (deep/shallow/REM) map to stage records
     *  inside the session in Health Connect; kept simple here as one session. */
    public static HealthSample fromSleep(long startMs, long endMs) {
        return new HealthSample(HealthSample.Type.SLEEP_SESSION, startMs, endMs, 1, "session");
    }

    /** Stress has no Health Connect type -> keep as a STRESS sample (app DB or drop). */
    public static HealthSample fromStress(long timeMs, int score) {
        return new HealthSample(HealthSample.Type.STRESS, timeMs, timeMs, score, "score");
    }

    /** Google's guidance: don't write zero/placeholder data (device not worn,
     *  missing, battery died). Filter those out before insert. */
    public static boolean isWritable(HealthSample s) {
        if (s == null) return false;
        if (s.healthConnectRecord() == null) return false;      // no HC type (e.g. stress)
        if (s.endEpochMs < s.startEpochMs) return false;         // invalid window
        if (s.type != HealthSample.Type.SLEEP_SESSION && s.value <= 0) return false;
        return true;
    }
}
