package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;
import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public final class NoRotationEvent {
    private PlayerProfile profile;
}
