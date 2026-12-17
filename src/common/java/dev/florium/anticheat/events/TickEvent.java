package dev.florium.anticheat.events;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public final class TickEvent {
    public long tick;
}
