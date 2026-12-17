package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.predictionengine.SimulationResult;
import org.bukkit.Location;

public record PredictionCompleteEvent(PlayerProfile profile, SimulationResult result, Location destination) {
    public PredictionCompleteEvent {
        destination = destination.clone();
    }

    @Override public Location destination() { return destination.clone(); }
}
