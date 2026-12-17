package dev.florium.anticheat.events;

import dev.florium.anticheat.player.PlayerProfile;

public record TransactionAck(PlayerProfile player, long receivedAt, long roundTripMillis) {}
