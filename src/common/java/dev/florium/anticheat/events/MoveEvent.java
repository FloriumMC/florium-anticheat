package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import lombok.Data;
import org.bukkit.Location;

@Data
public final class MoveEvent {
    private final PlayerProfile profile;
    private final Location from;
    private final Location to;
    private final boolean positionChanged;

    public MoveEvent(
            PlayerProfile profile,
            Location from,
            Location to
    ) {
        this(profile, from, to, true);
    }

    public MoveEvent(
            PlayerProfile profile,
            Location from,
            Location to,
            boolean positionChanged
    ) {
        this.profile = profile;
        this.from = from;
        this.to = to;
        this.positionChanged = positionChanged;
    }
}
