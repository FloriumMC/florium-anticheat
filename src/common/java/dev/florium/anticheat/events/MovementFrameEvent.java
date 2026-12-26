package dev.florium.anticheat.events;

import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;

/** One validated flying packet, including look-only, position-only and ground-only packets. */
public record MovementFrameEvent(Rotation delta, boolean rotationChanged, boolean positionChanged,
                                 long capturedAt, Location location) {
    public MovementFrameEvent {
        if (!rotationChanged) delta = Rotation.ZERO;
        location = location.clone();
    }

    public Location eye(double height) {
        return location.clone().add(0, height, 0);
    }
}
