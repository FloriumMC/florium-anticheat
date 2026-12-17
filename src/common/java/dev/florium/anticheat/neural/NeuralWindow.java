package dev.florium.anticheat.neural;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.florium.anticheat.api.neural.NeuralSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/** Immutable observations. The archive layout is only for local replays and passive profiles. */
public record NeuralWindow(String detector, Map<String, List<Double>> fields) {
    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("[a-zA-Z][a-zA-Z0-9_]{0,39}");
    private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("[a-z][a-z0-9-]*");

    public NeuralWindow {
        if (!ID.matcher(detector).matches() || fields.isEmpty()) {
            throw new IllegalArgumentException("Invalid neural window");
        }
        var copy = new LinkedHashMap<String, List<Double>>();
        fields.forEach((key, values) -> copy.put(key, List.copyOf(values)));
        fields = Map.copyOf(copy);
        int length = fields.values().iterator().next().size();
        if (length < 1 || length > 32 || fields.size() > 64) throw new IllegalArgumentException("Invalid window size");
        fields.forEach((name, values) -> {
            if (!NAME.matcher(name).matches() || values.size() != length || values.stream().anyMatch(value -> !Double.isFinite(value))) {
                throw new IllegalArgumentException("Invalid values for " + name);
            }
        });
    }

    public static <T> Builder<T> from(List<T> frames) { return new Builder<>(frames); }

    public static final class Builder<T> {
        private final List<T> frames;
        private final Map<String, List<Double>> fields = new LinkedHashMap<>();

        private Builder(List<T> frames) { this.frames = frames; }

        public Builder<T> field(String name, ToDoubleFunction<T> read) {
            var values = new ArrayList<Double>(frames.size());
            for (T frame : frames) values.add(read.applyAsDouble(frame));
            if (fields.putIfAbsent(name, values) != null) throw new IllegalArgumentException("Duplicate field " + name);
            return this;
        }

        public NeuralWindow build(String detector) {
            return new NeuralWindow(detector, fields);
        }
    }

    public List<List<Double>> archivedChannels(NeuralSchema archive) {
        var ordered = archive.channels().stream().map(fields::get).toList();
        archive.validate(ordered);
        return ordered;
    }

    public static NeuralWindow archived(NeuralSchema schema, List<List<Double>> channels) {
        schema.validate(channels);
        var fields = new LinkedHashMap<String, List<Double>>();
        for (int i = 0; i < channels.size(); i++) fields.put(schema.channels().get(i), channels.get(i));
        return new NeuralWindow(schema.detector(), fields);
    }

    public static JsonObject samples(List<NeuralWindow> windows) {
        var first = windows.getFirst();
        var body = new JsonObject();
        body.addProperty("protocol", 1);
        var samples = new JsonArray(windows.size());
        for (var window : windows) {
            if (!first.detector.equals(window.detector)) {
                throw new IllegalArgumentException("Mixed neural batch");
            }
            var sample = new JsonObject();
            window.fields.forEach((name, values) -> {
                var array = new JsonArray(values.size());
                values.forEach(array::add);
                sample.add(name, array);
            });
            samples.add(sample);
        }
        body.add("samples", samples);
        return body;
    }
}
