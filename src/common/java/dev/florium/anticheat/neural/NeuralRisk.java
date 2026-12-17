package dev.florium.anticheat.neural;

/** Display scale: odds relative to the decision boundary, not a new cheat probability. */
public final class NeuralRisk {
    private NeuralRisk() { }

    public static double relative(double probability, double threshold) {
        if (!Double.isFinite(probability) || probability < 0 || probability > 1
                || !Double.isFinite(threshold) || threshold < .5 || threshold > 1)
            throw new IllegalArgumentException("Invalid neural score or threshold");
        if (probability == 0) return 0;
        if (probability == threshold) return .5;
        if (probability == 1) return 1;
        double positive = probability * (1 - threshold);
        return positive / (positive + (1 - probability) * threshold);
    }
}
