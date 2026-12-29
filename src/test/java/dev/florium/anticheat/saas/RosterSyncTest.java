package dev.florium.anticheat.saas;

import org.junit.jupiter.api.Test;
import dev.florium.anticheat.api.config.SaasEndpoint;
import java.net.URI;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class RosterSyncTest {
    @Test void externalPresenceOnlyUsesSecureSockets() {
        for (String endpoint : new String[]{"wss://panel.example.org/presence", "ws://localhost:9000", "ws://[::1]:8099"})
            assertEquals(URI.create(endpoint), SaasEndpoint.requireWebSocket(URI.create(endpoint)));
        for (String endpoint : new String[]{"ws://panel.example.org", "wss://user@panel.example.org",
                "ws://localhost.example.org", "wss://panel.example.org#frag", "https://panel.example.org"})
            assertThrows(IllegalArgumentException.class, () -> SaasEndpoint.requireWebSocket(URI.create(endpoint)));
    }

    @Test void checksRequireAFreshReportEvenWhenTheServerHasNoPlayers() {
        for (boolean managed : new boolean[]{true, false}) {
            var roster = new RosterSync();
            assertFalse(roster.confirmed(0));
            assertTrue(roster.acknowledged(Set.of(), managed, false, 1));
            assertTrue(roster.confirmed(TimeUnit.SECONDS.toNanos(32)));
            assertFalse(roster.confirmed(TimeUnit.SECONDS.toNanos(32) + 1));
            assertFalse(roster.ready(UUID.randomUUID(), TimeUnit.SECONDS.toNanos(32) + 1));
            roster.invalidate();
            assertFalse(roster.confirmed(2));
        }
    }

    @Test void aboveLimitPausesLocalAndCloudChecksUntilNextValidReport() {
        var roster = new RosterSync();
        var player = UUID.randomUUID();
        assertFalse(roster.acknowledged(Set.of(player), true, true, 1));
        assertFalse(roster.confirmed(2));
        assertFalse(roster.ready(player, 2));
        assertTrue(roster.acknowledged(Set.of(player), true, false, 3));
        assertTrue(roster.confirmed(4));
        assertTrue(roster.ready(player, 4));
    }

    @Test void revokedSessionPausesImmediatelyUntilFreshConfirmation() {
        var roster = new RosterSync();
        var player = UUID.randomUUID();
        assertTrue(roster.acknowledged(Set.of(player), true, false, 1));
        assertTrue(roster.ready(player, 2));
        roster.invalidate();
        assertFalse(roster.ready(player, 3));
        assertTrue(roster.acknowledged(Set.of(player), true, false, 4));
        assertTrue(roster.ready(player, 5));
    }

    @Test void changesAreCoalescedAndNewPlayersWaitForTheirOwnAcknowledgement() {
        var roster = new RosterSync();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        long t = TimeUnit.SECONDS.toNanos(10);
        assertTrue(roster.due(t));
        roster.capturing(t);
        assertFalse(roster.ready(first, t));
        IntStream.range(0, 250).parallel().forEach(i -> roster.changed());
        assertTrue(roster.acknowledged(Set.of(first), true, false, t));
        assertTrue(roster.ready(first, t));
        assertFalse(roster.ready(second, t));
        assertFalse(roster.due(t + 1_499_999_999L));
        t += 1_500_000_000L;
        assertTrue(roster.due(t));
        roster.capturing(t);
        assertFalse(roster.acknowledged(Set.of(second), true, false, t));
        assertFalse(roster.ready(first, t));
        assertTrue(roster.ready(second, t));
        assertFalse(roster.due(t + TimeUnit.SECONDS.toNanos(9)));
        assertTrue(roster.due(t + TimeUnit.SECONDS.toNanos(10)));
        assertFalse(roster.ready(second, t + TimeUnit.SECONDS.toNanos(32)));
    }
}
