package dev.florium.anticheat.api.neural;

import java.util.List;
import java.util.Objects;

/** Positional layout for checkpoint compatibility, archived samples and legacy clients. */
public record NeuralSchema(String detector, String version, List<String> channels,
                           int maximumFrames) {
    public NeuralSchema {
        if (detector == null || !detector.matches("[a-z][a-z0-9-]*")) {
            throw new IllegalArgumentException("Invalid detector id");
        }
        Objects.requireNonNull(version, "version");
        channels = List.copyOf(channels);
        if (version.isBlank() || channels.isEmpty() || maximumFrames < 1) {
            throw new IllegalArgumentException("Invalid neural schema");
        }
    }

    /** Out-of-range yaw used by signed horizontal features when target geometry is unavailable. */
    public static final double UNAVAILABLE_TARGET_YAW = 181;

    public static NeuralSchema custom(String id, int maximumFrames, List<String> features) {
        var schema = new NeuralSchema(id, id + "-v1", features, maximumFrames);
        schema.validateCustom();
        return schema;
    }

    public void validateCustom() {
        if (detector.length() > 40 || List.of("aim", "crystal", "xray", "anchor", "train", "register", "models", "review", "dataset").contains(detector)
                || !version.equals(detector + "-v1") || maximumFrames > 32 || channels.size() > 32
                || channels.stream().anyMatch(name -> !name.matches("[a-zA-Z][a-zA-Z0-9_]{0,39}"))
                || channels.stream().distinct().count() != channels.size()) {
            throw new IllegalArgumentException("Invalid custom neural schema");
        }
    }

    public void validate(List<? extends List<Double>> values) {
        if (values == null || values.size() != channels.size()) {
            throw new IllegalArgumentException(version + " requires " + channels.size() + " channels");
        }
        int length = -1;
        for (List<Double> channel : values) {
            if (channel == null || channel.isEmpty() || channel.size() > maximumFrames) {
                throw new IllegalArgumentException("Channel length must be 1-" + maximumFrames);
            }
            if (length != -1 && length != channel.size()) {
                throw new IllegalArgumentException("All channels must have equal length");
            }
            length = channel.size();
            for (Double value : channel) {
                if (value == null || !Double.isFinite(value)) {
                    throw new IllegalArgumentException("Channel values must be finite");
                }
            }
        }
    }
}
