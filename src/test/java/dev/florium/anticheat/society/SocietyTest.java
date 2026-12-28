package dev.florium.anticheat.society;

import dev.florium.anticheat.society.SocietyStore.Signal;
import org.bukkit.GameMode;
import dev.florium.anticheat.society.Society.Position;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SocietyTest {
    private static Player player(boolean visible, GameMode mode) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getGameMode" -> mode;
                    case "isOnline" -> true;
                    case "canSee" -> visible;
                    default -> throw new AssertionError(method.getName());
                });
    }

    @Test void eitherDirectionOfVanishAndBothSpectatorsAreExcluded() {
        var a = player(true, GameMode.SURVIVAL);
        var b = player(true, GameMode.SURVIVAL);
        var hidden = player(false, GameMode.SURVIVAL);
        var spectator = player(true, GameMode.SPECTATOR);
        assertTrue(Society.visiblePair(a, b));
        assertFalse(Society.visiblePair(a, a));
        for (var ignored : new Player[]{hidden, spectator}) {
            assertFalse(Society.visiblePair(a, ignored));
            assertFalse(Society.visiblePair(ignored, a));
        }
    }

    @Test void movementNeedsConsecutiveSamplesInTheSameDirection() {
        var id = UUID.randomUUID();
        var a = new Position(id, 1, 0, 0);
        var b = new Position(id, 2, 0, 0);
        var contact = new Society.Contact();
        assertNull(contact.sample(a, b, 0));
        assertEquals(Signal.NEAR, contact.sample(a, b, 2000));
        assertEquals(Signal.MOVING, contact.sample(new Position(id,4,0,0), new Position(id,5,0,0), 4000));
        assertEquals(Signal.NEAR, contact.sample(new Position(id,7,0,0), new Position(id,2,0,0), 6000));
        assertNull(contact.sample(a, b, 10000));
        assertTrue(contact.accept(Signal.TRANSFER, 10000));
        assertFalse(contact.accept(Signal.TRANSFER, 10200));
        assertTrue(contact.accept(Signal.HIT, 10200));
    }

    @Test void indexOnlyReturnsOneDirectionAndDropsDisconnectedPlayers() {
        var index = new NeighbourIndex();
        var world = UUID.randomUUID();
        var a = new UUID(0, 1);
        var b = new UUID(0, 2);
        var origin = new Position(world, -1, 0, 0);
        index.update(a, origin);
        assertTrue(index.update(b, new Position(world, 1, 0, 0)).isEmpty());
        assertEquals(java.util.List.of(b), index.update(a, origin));
        index.update(b, new Position(world, 128, 0, 0));
        assertTrue(index.update(a, origin).isEmpty());
        index.update(b, new Position(UUID.randomUUID(), -1, 0, 0));
        assertTrue(index.update(a, origin).isEmpty());
        index.update(b, origin);
        index.remove(b);
        assertTrue(index.update(a, origin).isEmpty());
    }

    @Test void slowHourlyDecayAndReunionWithoutRestoringOldScore(@TempDir Path temp) throws Exception {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        long hour = TimeUnit.HOURS.toMillis(1);
        double expectedAfterHour;
        long now = System.currentTimeMillis();
        var path = temp.resolve("society.db");
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            store.remember(a, "Alice", null);
            store.remember(b, "Bob", null);
            store.record(a, b, Signal.TRANSFER, now-hour);
            var row = store.lookup(b, null).get().links().getFirst();
            expectedAfterHour = row.strength() * .9999;
            assertEquals(expectedAfterHour, row.probability(now), 1e-10);
            assertEquals(row.strength() * .99980001, row.probability(now+hour), 1e-10);
            double shown = store.graph().get().export(Set.of(), Map.of()).getAsJsonArray("links")
                    .get(0).getAsJsonArray().get(2).getAsInt() / 1000.;
            assertEquals(row.probability(now), shown, .001);
        }
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            store.record(a, b, Signal.NEAR, now);
            var row = store.lookup(b, null).get().links().getFirst();
            assertEquals(expectedAfterHour, row.probability(now), 1e-10);
            assertEquals(1, row.transfers());
        }
    }

    @Test void skinUsesOnlyTheOfficialTextureKey() {
        String key = "a".repeat(64);
        java.util.function.Function<String, String> encode = url -> java.util.Base64.getEncoder().encodeToString(
                ("""
                {"textures":{"SKIN":{"url":"%s"}}}
                """).formatted(url).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(key, SocietyStore.skinKey(encode.apply("http://textures.minecraft.net/texture/" + key)));
        assertNull(SocietyStore.skinKey(encode.apply("https://example.org/texture/" + key)));
        assertNull(SocietyStore.skinKey("unknown"));
    }

    @Test void shutdownDrainsBackgroundQueueInMultipleBatches(@TempDir Path temp) throws Exception {
        var path = temp.resolve("society.db");
        var ids = java.util.stream.IntStream.range(0, 100).mapToObj(i -> new UUID(0, i)).toList();
        var owner = Thread.currentThread();
        var thread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            for (var id : ids) store.remember(id, "User" + id.getLeastSignificantBits(), null);
            for (var a : ids) store.enqueue(() -> {
                thread.set(Thread.currentThread());
                for (var b : ids) if (!a.equals(b)) store.record(a, b, Signal.MOVING, System.currentTimeMillis());
            });
        }
        assertNotNull(thread.get());
        assertNotSame(owner, thread.get());
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            var graph = store.graph().get().export(Set.of(), Map.of());
            assertEquals(4950, graph.getAsJsonArray("links").size());
            var profile = store.lookup(ids.getFirst(), null).get();
            assertEquals(99, profile.links().size());
            assertTrue(profile.links().stream().allMatch(link -> link.movingSeconds() == 4));
        }
    }

    @Test void symmetricPersistentProfilesAndFilteredExport(@TempDir Path temp) throws Exception {
        var path = temp.resolve("society.db");
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var c = UUID.randomUUID();
        long now = System.currentTimeMillis();
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            store.remember(a, "Alice", "local-texture");
            store.remember(b, "Bob", null);
            store.remember(c, "Solo", null);
            store.record(a, b, Signal.MOVING, now);
            store.record(b, a, Signal.TRANSFER, now);
            store.record(b, b, Signal.HIT, now);
            var view = store.lookup(null, "aLiCe").get(5, TimeUnit.SECONDS);
            assertEquals(1, view.links().size());
            var row = view.links().getFirst();
            assertEquals(b, row.id());
            assertEquals(2, row.movingSeconds());
            assertEquals(1, row.transfers());
            assertTrue(row.probability(now) > .4);
            var snapshot = store.graph().get();
            assertTrue(snapshot.peers(Set.of(b, c)).isEmpty());
            assertEquals(java.util.List.of(b), snapshot.peers(Set.of(a, b, c)).get(a));
            var graph = snapshot.export(Set.of(), Map.of());
            assertEquals(3, graph.getAsJsonArray("players").size());
            assertEquals(1, graph.getAsJsonArray("links").size());
            assertFalse(graph.toString().contains("local-texture"));
            assertFalse(graph.toString().contains(a.toString()));
            assertEquals(0, snapshot.export(Set.of(), Map.of(b, Set.of(a))).getAsJsonArray("links").size());
            var excluded = snapshot.export(Set.of(a), Map.of());
            assertEquals(2, excluded.getAsJsonArray("players").size());
            assertEquals(0, excluded.getAsJsonArray("links").size());
            store.record(a, b, Signal.KILL, now);
            store.remember(a, "Alice2", null);
        }
        try (var store = new SocietyStore(path, Logger.getAnonymousLogger())) {
            assertNull(store.lookup(null, "Alice").get());
            var row = store.lookup(b, null).get().links().getFirst();
            assertEquals("Alice2", row.name());
            assertEquals("local-texture", row.texture());
            assertEquals(1, row.kills());
            assertEquals(1, row.transfers());
            assertTrue(row.probability(now) < .2);
        }
    }
}
