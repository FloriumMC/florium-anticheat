package dev.florium.anticheat.society;

import com.google.gson.JsonObject;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.society.SocietyStore.Signal;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class Society {
    static final int SAMPLE_SECONDS = 2;
    private static final int PERIOD = SAMPLE_SECONDS * 20;
    private static final int RADIUS = 12;
    private static volatile SocietyStore store;
    private final PlayerProfile profile;
    private final Map<UUID, Contact> contacts = new HashMap<>();
    private record Candidates(long generation, List<UUID> ids) { }
    record Position(UUID world, double x, double y, double z) {
        static Position of(Location loc) {
            return new Position(loc.getWorld().getUID(), loc.getX(), loc.getY(), loc.getZ());
        }
    }
    private record Nearby(UUID id, Position position) { }
    private volatile Candidates candidates;
    private long generation;
    private boolean indexed;
    private UUID lastAttacker;
    private long attackedAt;

    public record Profile(UUID id, String name, List<SocietyRecord> links) { }

    public Society(PlayerProfile profile) { this.profile = profile; }

    public static void start(JavaPlugin plugin) {
        SocietyAreas.reload(plugin);
        store = new SocietyStore(plugin.getDataFolder().toPath().resolve("society.db"), plugin.getLogger());
    }

    public static void stop() {
        var current = store;
        store = null;
        if (current != null) current.close();
    }

    public static void join(Player player) {
        var current = store;
        if (current == null) return;
        String texture = player.getPlayerProfile().getProperties().stream()
                .filter(p -> "textures".equals(p.getName())).map(p -> p.getValue()).findFirst().orElse(null);
        current.remember(player.getUniqueId(), player.getName(), texture);
    }

    public static CompletableFuture<Profile> lookup(UUID id, String name) {
        var current = store;
        return current == null ? CompletableFuture.failedFuture(new IllegalStateException("Society is offline"))
                : current.lookup(id, name);
    }

    /** Requested by an authorised server panel. Bukkit reads stay on each observer's region. */
    public static CompletableFuture<JsonObject> graph(JavaPlugin plugin) {
        var current = store;
        if (current == null) return CompletableFuture.failedFuture(new IllegalStateException("Society is offline"));
        Map<UUID, Player> players = new HashMap<>();
        for (var player : Bukkit.getOnlinePlayers()) players.put(player.getUniqueId(), player);
        return current.graph().thenComposeAsync(graph -> inspectGraph(plugin, players, graph));
    }

    private static CompletableFuture<JsonObject> inspectGraph(JavaPlugin plugin, Map<UUID, Player> players,
                                                               SocietyStore.Graph graph) {
        if (graph == SocietyStore.Graph.TOO_LARGE)
            return CompletableFuture.completedFuture(SocietyStore.Graph.limitNotice());
        var peers = graph.peers(players.keySet());
        var excluded = ConcurrentHashMap.<UUID>newKeySet();
        Map<UUID, Set<UUID>> hidden = new ConcurrentHashMap<>();
        var tasks = players.values().stream().map(player -> {
            var task = new CompletableFuture<Void>();
            Runnable skip = () -> {
                excluded.add(player.getUniqueId());
                task.complete(null);
            };
            Runnable inspect = () -> {
                try {
                    if (!participating(player)) {
                        skip.run();
                        return;
                    }
                    var invisible = new HashSet<UUID>();
                    for (UUID other : peers.getOrDefault(player.getUniqueId(), List.of())) {
                        if (!player.canSee(players.get(other))) invisible.add(other);
                    }
                    if (!invisible.isEmpty()) hidden.put(player.getUniqueId(), invisible);
                    task.complete(null);
                } catch (RuntimeException failure) {
                    task.completeExceptionally(failure);
                }
            };
            if (!PlatformScheduler.runEntity(plugin, player, inspect, skip)) skip.run();
            return task;
        }).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(tasks).orTimeout(4, TimeUnit.SECONDS)
                .thenApplyAsync(ignored -> graph.export(excluded, hidden));
    }

    public void clear() {
        generation++;
        candidates = null;
        lastAttacker = null;
        indexed = false;
        var current = store;
        if (current == null) return;
        UUID id = profile.getPlayer().getUniqueId();
        current.enqueue(() -> {
            current.neighbours.remove(id);
            contacts.clear();
        });
    }

    public static boolean participating(Player player) {
        var profile = Players.getProfile(player);
        return player.isOnline() && player.getGameMode() != GameMode.SPECTATOR
                && (profile == null || !profile.isSpectating());
    }

    public static boolean visiblePair(Player a, Player b) {
        return !a.getUniqueId().equals(b.getUniqueId()) && participating(a) && participating(b)
                && a.canSee(b) && b.canSee(a);
    }

    private static boolean eligible(Player a, Player b) {
        return a != null && b != null && PlatformScheduler.isOwned(a) && PlatformScheduler.isOwned(b)
                && Players.getProfile(a) != null && Players.getProfile(b) != null
                && a.getWorld() == b.getWorld() && visiblePair(a, b)
                && SocietyAreas.tracks(a, a.getLocation()) && SocietyAreas.tracks(b, b.getLocation());
    }

    /** Reuse the entity tick for visibility and snapshots. No world scans or extra region tasks. */
    public void tick(long tick) {
        var current = store;
        if (current == null || !profile.isOnline()) return;
        Player player = profile.getPlayer();
        UUID id = player.getUniqueId();
        var pending = candidates;
        if (pending != null) {
            candidates = null;
            if (pending.generation == generation && participating(player)) sample(current, player, id, pending.ids);
        }
        if (Math.floorMod(tick + id.hashCode(), PERIOD) != 0) return;
        var location = player.getLocation();
        if (!participating(player) || !SocietyAreas.tracks(player, location)) {
            if (indexed) clear();
            return;
        }
        indexed = true;
        var position = Position.of(location);
        long version = generation;
        long now = System.currentTimeMillis();
        current.enqueue(() -> {
            contacts.values().removeIf(contact -> now - contact.touched > 30_000);
            var ids = current.neighbours.update(id, position);
            if (!ids.isEmpty()) candidates = new Candidates(version, ids);
        });
    }

    private void sample(SocietyStore current, Player player, UUID id, List<UUID> ids) {
        var nearby = new ArrayList<Nearby>();
        Location here = player.getLocation();
        if (!SocietyAreas.tracks(player, here)) {
            clear();
            return;
        }
        Location there = here.clone();
        for (UUID otherId : ids) {
            var otherProfile = Players.find(otherId);
            if (otherProfile == null || !otherProfile.isOnline()) continue;
            Player other = otherProfile.getPlayer();
            if (!PlatformScheduler.isOwned(other) || player.getWorld() != other.getWorld()) continue;
            other.getLocation(there);
            if (here.distanceSquared(there) <= RADIUS * RADIUS && SocietyAreas.tracks(other, there) && visiblePair(player, other)) {
                nearby.add(new Nearby(otherId, Position.of(there)));
            }
        }
        if (nearby.isEmpty()) return;
        var origin = Position.of(here);
        long now = System.currentTimeMillis();
        current.enqueue(() -> {
            for (var peer : nearby) {
                var contact = contacts.computeIfAbsent(peer.id, ignored -> new Contact());
                var signal = contact.sample(origin, peer.position, now);
                if (signal != null) current.record(id, peer.id, signal, now);
            }
        });
    }

    public static void damage(Player attacker, Player victim) {
        if (!eligible(attacker, victim)) return;
        long now = System.currentTimeMillis();
        signal(attacker, victim, Signal.HIT, now);
        var target = Players.getProfile(victim).getSociety();
        if (target.lastAttacker != null && !attacker.getUniqueId().equals(target.lastAttacker)
                && now - target.attackedAt <= 5_000) {
            Player ally = Bukkit.getPlayer(target.lastAttacker);
            if (eligible(ally, victim) && eligible(attacker, ally)) signal(attacker, ally, Signal.ASSIST, now);
        }
        target.lastAttacker = attacker.getUniqueId();
        target.attackedAt = now;
    }

    public static void death(Player victim) {
        Player killer = victim.getKiller();
        if (eligible(killer, victim)) signal(killer, victim, Signal.KILL, System.currentTimeMillis());
        var profile = Players.getProfile(victim);
        if (profile != null) profile.getSociety().clear();
    }

    public static void pickup(Player receiver, Item item) {
        UUID thrower = item.getThrower();
        if (thrower == null || thrower.equals(receiver.getUniqueId()) || item.getTicksLived() > 600) return;
        Player giver = Bukkit.getPlayer(thrower);
        if (eligible(giver, receiver) && giver.getLocation().distanceSquared(receiver.getLocation()) <= RADIUS * RADIUS) {
            signal(giver, receiver, Signal.TRANSFER, System.currentTimeMillis());
        }
    }

    private static void signal(Player a, Player b, Signal signal, long now) {
        var current = store;
        if (current == null) return;
        Player first = a.getUniqueId().compareTo(b.getUniqueId()) < 0 ? a : b;
        UUID second = (first == a ? b : a).getUniqueId();
        var contacts = Players.getProfile(first).getSociety().contacts;
        UUID id = first.getUniqueId();
        current.enqueue(() -> {
            var contact = contacts.computeIfAbsent(second, ignored -> new Contact());
            if (contact.accept(signal, now)) current.record(id, second, signal, now);
        });
    }

    static final class Contact {
        private long touched, sampled, nextTransfer, nextAssist, nextHit;
        private double ax, az, bx, bz;
        private UUID world;

        boolean accept(Signal signal, long now) {
            touched = now;
            switch (signal) {
                case TRANSFER -> {
                    if (now < nextTransfer) return false;
                    nextTransfer = now + 15_000;
                }
                case ASSIST -> {
                    if (now < nextAssist) return false;
                    nextAssist = now + 8_000;
                }
                case HIT -> {
                    if (now < nextHit) return false;
                    nextHit = now + 750;
                }
                default -> { }
            }
            return true;
        }

        Signal sample(Position a, Position b, long now) {
            UUID currentWorld = a.world;
            long elapsed = now - sampled;
            boolean consecutive = currentWorld.equals(world) && elapsed >= 1_000 && elapsed < 3_800;
            double dx = a.x - ax, dz = a.z - az;
            double ex = b.x - bx, ez = b.z - bz;
            ax = a.x; az = a.z; bx = b.x; bz = b.z;
            world = currentWorld;
            sampled = touched = now;
            if (!consecutive) return null;
            double d = dx * dx + dz * dz, e = ex * ex + ez * ez;
            boolean moving = d >= 4 && e >= 4 && d <= 400 && e <= 400
                    && dx * ex + dz * ez > .8 * Math.sqrt(d * e);
            return moving ? Signal.MOVING : Signal.NEAR;
        }
    }
}
