package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.rotation.Rotation;
import dev.florium.anticheat.predictionengine.MovementInputState;
import org.bukkit.Location;

/**
 * One movement or stationary tick for the AimML pipeline.
 *
 * <p>Unlike {@link RotationEvent}, this event is emitted even when the client
 * did not rotate. Keeping those zero-rotation frames and their timing prevents
 * the model from treating an irregular event stream as uniformly sampled.</p>
 */
public record AimFrameEvent(
        PlayerProfile profile,
        Rotation delta,
        boolean rotationChanged,
        boolean positionChanged,
        long capturedAt,
        Location location,
        MovementInputState.Snapshot input
) {

    public AimFrameEvent {
        delta = delta == null ? Rotation.ZERO : delta;
        location = location == null ? null : location.clone();
    }
}
