package dev.florium.anticheat.neural;

import dev.florium.anticheat.geometry.MathUtil;

import java.util.*;

/** Independent model histories, with overall risk following the model currently providing results. */
public final class NeuralPlayerState {
    public static final int HISTORY_SIZE = 20;
    private final Map<String, List<Double>> histories = new LinkedHashMap<>();
    private final Map<String, List<String>> scoreModelIds = new HashMap<>();
    private final Map<String, List<Double>> modelRisks = new LinkedHashMap<>();
    private final Map<String, Double> decisionThresholds = new HashMap<>();
    private final List<Double> overall = new ArrayList<>();
    private final List<Double> risks = new ArrayList<>();
    private String activeModel = "";
    private String flaggedModel = "";
    private double activeBuffer;
    private double activeBufferDelta;

    public record MonitorSnapshot(List<Double> history, double buffer, double bufferDelta) { }

    public synchronized MonitorSnapshot monitorSnapshot() {
        return new MonitorSnapshot(List.copyOf(histories.getOrDefault(activeModel, List.of())),
                activeBuffer, activeBufferDelta);
    }

    public record Snapshot(List<Double> history, Map<String, List<Double>> models, String activeModel, boolean confirmed,
                           double decisionThreshold, List<Double> riskHistory, Map<String, List<Double>> modelRisks,
                           Map<String, List<String>> scoreModelIds) {
        /** Raw results of the model currently providing predictions, oldest first. */
        public List<Double> activeHistory() { return models.getOrDefault(activeModel, List.of()); }
        public double activeLatest() { return activeHistory().isEmpty() ? 0 : activeHistory().getLast(); }
        public double activeAverage() { return MathUtil.average(activeHistory()); }
        public double latest() { return history.isEmpty() ? 0 : history.getLast(); }
        public double average() { return MathUtil.average(history); }
        public double latestRisk() { return riskHistory.isEmpty() ? 0 : riskHistory.getLast(); }
        public double averageRisk() { return MathUtil.average(riskHistory); }
    }
    public synchronized void record(String detector, String modelId, double probability, double buffer) {
        appendPrediction(NeuralCheckRegistry.require(detector).modelName(), modelId, probability, buffer, 0.0D);
    }

    private void appendPrediction(String model, String modelId, double probability, double buffer, double bufferDelta) {
        if (!Double.isFinite(probability) || probability < 0 || probability > 1)
            throw new IllegalArgumentException("Invalid neural probability");
        double risk=NeuralRisk.relative(probability,decisionThresholds.getOrDefault(model,.7));
        append(histories.computeIfAbsent(model, ignored -> new ArrayList<>()), probability);
        append(scoreModelIds.computeIfAbsent(model, ignored -> new ArrayList<>()), modelId);
        append(modelRisks.computeIfAbsent(model, ignored -> new ArrayList<>()), risk);
        activeModel = model;
        activeBuffer = buffer;
        activeBufferDelta = bufferDelta;
        append(overall, probability);
        append(risks, risk);
    }
    public synchronized Snapshot snapshot() {
        Map<String, List<Double>> models = new LinkedHashMap<>();
        Map<String, List<Double>> relative = new LinkedHashMap<>();
        Map<String, List<String>> ids = new HashMap<>();
        for (var definition : NeuralCheckRegistry.all()) {
            models.put(definition.modelName(), List.copyOf(histories.getOrDefault(definition.modelName(), List.of())));
            relative.put(definition.modelName(), List.copyOf(modelRisks.getOrDefault(definition.modelName(), List.of())));
            ids.put(definition.modelName(), List.copyOf(scoreModelIds.getOrDefault(definition.modelName(), List.of())));
        }
        return new Snapshot(List.copyOf(overall), Collections.unmodifiableMap(models), activeModel, activeModel.equals(flaggedModel) && !activeModel.isEmpty(),
                decisionThresholds.getOrDefault(activeModel, .7), List.copyOf(risks), Collections.unmodifiableMap(relative),
                Map.copyOf(ids));
    }
    public synchronized void record(String detector, String modelId, double probability, double threshold, boolean flagged,
                                    double buffer, double bufferDelta) {
        String model = NeuralCheckRegistry.require(detector).modelName();
        decisionThresholds.put(model, threshold);
        if (flagged) {
            flaggedModel = model;
        } else if (flaggedModel.equals(model)) {
            flaggedModel = "";
        }
        appendPrediction(model, modelId, probability, buffer, bufferDelta);
    }

    public synchronized void resetBuffer(String detector) {
        String model = NeuralCheckRegistry.require(detector).modelName();
        if (flaggedModel.equals(model)) {
            flaggedModel = "";
        }
        if (activeModel.equals(model)) {
            activeBuffer = 0.0D;
            activeBufferDelta = 0.0D;
        }
    }

    private static <T> void append(List<T> history, T value) {
        history.add(value);
        if (history.size() > HISTORY_SIZE) history.removeFirst();
    }
}
