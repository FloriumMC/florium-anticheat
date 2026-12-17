package dev.florium.anticheat.api.neural;

/** Concrete checkpoint ID and the wire schema it accepts. */
public record NeuralModelInput(String modelId, NeuralSchema schema) { }
