package dev.florium.anticheat.checks.movement;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.PredictionCompleteEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.predictionengine.SimulationResult;
import org.bukkit.Location;

import java.util.Locale;
import java.util.Map;

public class PredictionCheck extends Check {
    private static final double IMMEDIATE_OFFSET = 0.1;
    private int confirmationTicks;
    private long delayAlert;
    private volatile boolean setbackPending;

    public PredictionCheck(PlayerProfile profile) {
        super(profile, "prediction", Category.MOVEMENT, "Prediction", "Simulation engine");
        enabled = false;
        localCfg.put("flagstep", true);
    }

    @Override
    public void applyConfig(Map<String, Object> params) {
        super.applyConfig(params);
        if (profile != null) {
            profile.getMovementCheckRunner().setEnabled(enabled);
            if (!enabled) confirmationTicks = 0;
        }
    }

    @Override
    public void event(Object event) {
        if (!enabled || !(event instanceof PredictionCompleteEvent prediction) || setbackPending) return;
        SimulationResult result = prediction.result();
        if (!result.isChecked()) {
            confirmationTicks = 0;
            return;
        }
        double offset = result.getOffset();
        if (offset <= 0.05) {
            if (confirmationTicks > 0) confirmationTicks--;
            return;
        }
        if (offset < IMMEDIATE_OFFSET && confirmationTicks == 0) {
            confirmationTicks = 2;
            return;
        }
        confirmationTicks = 0;
        long now = System.currentTimeMillis();
        if (now - delayAlert > 1000) {
            delayAlert = now;
            var delta = result.actualMovement().subtract(result.predictedMovement());
            alert(String.format(Locale.ROOT, "%s | offset=%.5f | XZ=%.5f | Y=%+.5f",
                    result.mode(), offset, Math.hypot(delta.getX(), delta.getZ()), delta.getY()), 1);
        }
        Location setback = prediction.destination()
                .subtract(result.actualMovement())
                .add(result.predictedMovement());
        setbackPending = true;
        try {
            profile.getPlayer().teleportAsync(setback).whenComplete((success, error) -> setbackPending = false);
        } catch (RuntimeException error) {
            setbackPending = false;
            throw error;
        }
    }
}
