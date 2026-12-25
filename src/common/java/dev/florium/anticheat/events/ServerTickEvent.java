package dev.florium.anticheat.events;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public final class ServerTickEvent {
    public long tick;
}
