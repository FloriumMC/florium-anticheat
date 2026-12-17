package dev.florium.anticheat.api.neural;

public final class NeuralFlagBuffer {
    public static final double DEFAULT_LIMIT = 50.0;
    private static final double LEGIT_THRESHOLD = 0.1;
    private static final double MULTIPLIER = 100.0;
    private static final double DECREASE = 1.0;
    private volatile double value;

    public double getValue() { return value; }

    public synchronized double updateBuffer(double probability, double threshold) {
        if (!Double.isFinite(probability) || probability < 0 || probability > 1
                || !Double.isFinite(threshold) || threshold <= 0 || threshold > 1) return value;
        if (probability > threshold) value += (probability - threshold) * MULTIPLIER;
        else if (probability < LEGIT_THRESHOLD) value = Math.max(0, value - DECREASE);
        return value;
    }

    public double updateCalibratedBuffer(double probability, double threshold) {
        return updateBuffer(probability, threshold);
    }

    public synchronized boolean feed(double probability, double threshold, double limit) {
        if (!Double.isFinite(limit) || limit <= 0) return false;
        double accumulated = updateBuffer(probability, threshold);
        // Five 1.0 scores at threshold 0.9 round to two ulps below 50.
        return accumulated >= limit || (accumulated > 0 && limit - accumulated <= 4 * Math.ulp(limit));
    }

    public synchronized void afterFlag(double limit) {
        value = limit * 0.5;
    }

    public synchronized void reset() {
        value = 0;
    }
}
