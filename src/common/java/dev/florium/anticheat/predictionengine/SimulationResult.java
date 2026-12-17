package dev.florium.anticheat.predictionengine;

import org.bukkit.util.Vector;

public record SimulationResult(String mode, Vector actualMovement, Vector predictedMovement,
                               Vector predictedVelocity, boolean onGround, boolean velocityApplied,
                               String exemption) {
    public SimulationResult {
        actualMovement = actualMovement.clone();
        predictedMovement = predictedMovement.clone();
        predictedVelocity = predictedVelocity.clone();
    }

    @Override public Vector actualMovement() { return actualMovement.clone(); }
    @Override public Vector predictedMovement() { return predictedMovement.clone(); }
    @Override public Vector predictedVelocity() { return predictedVelocity.clone(); }

    public boolean isChecked() { return exemption == null; }
    public double getOffset() { return predictedMovement.distance(actualMovement); }

    static SimulationResult unavailable(String reason) {
        return new SimulationResult("NONE", new Vector(), new Vector(), new Vector(), false, false, reason);
    }
}
