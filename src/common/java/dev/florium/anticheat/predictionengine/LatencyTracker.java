package dev.florium.anticheat.predictionengine;

public final class LatencyTracker {

    static final long MAX_FRESH_SAMPLE_AGE_MILLIS = 3_000L;
    static final long MAX_ACCEPTED_RTT_MILLIS = 1_500L;
    private static final double RTT_ALPHA = 0.125;
    private static final double JITTER_ALPHA = 0.25;

    private boolean initialized;
    private long lastSampleAt;
    private double smoothedRttMillis;
    private double jitterMillis;

    public synchronized void record(long rttMillis, long sampleAtMillis) {
        if (sampleAtMillis <= lastSampleAt
                || rttMillis <= 0L
                || rttMillis > MAX_ACCEPTED_RTT_MILLIS) {
            return;
        }

        if (!initialized) {
            smoothedRttMillis = rttMillis;
            jitterMillis = 0.0;
            initialized = true;
        } else {
            double deviation = Math.abs(rttMillis - smoothedRttMillis);
            jitterMillis += JITTER_ALPHA * (deviation - jitterMillis);
            smoothedRttMillis += RTT_ALPHA
                    * (rttMillis - smoothedRttMillis);
        }
        lastSampleAt = sampleAtMillis;
    }

    public synchronized Snapshot snapshot(long nowMillis) {
        boolean fresh = initialized
                && lastSampleAt > 0L
                && nowMillis >= lastSampleAt
                && nowMillis - lastSampleAt
                <= MAX_FRESH_SAMPLE_AGE_MILLIS;
        if (!fresh) {
            return Snapshot.unavailable();
        }
        return new Snapshot(
                true,
                Math.round(smoothedRttMillis),
                Math.round(jitterMillis),
                lastSampleAt
        );
    }

    public synchronized void reset() {
        initialized = false;
        lastSampleAt = 0L;
        smoothedRttMillis = 0.0;
        jitterMillis = 0.0;
    }

    public record Snapshot(
            boolean fresh,
            long pingMillis,
            long jitterMillis,
            long sampledAtMillis
    ) {
        private static Snapshot unavailable() {
            return new Snapshot(false, 0L, 0L, 0L);
        }
    }
}
