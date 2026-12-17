package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.rotation.Rotation;
import lombok.Getter;

@Getter
public final class RotationEvent {
    private final PlayerProfile profile;
    private final Rotation from;
    private final Rotation to;
    private final Rotation delta;

    public RotationEvent(PlayerProfile profile, Rotation from, Rotation to) {
        this.profile = profile;
        this.from = from;
        this.to = to;
        this.delta = to.deltaFrom(from);
    }
}
