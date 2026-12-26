package dev.florium.anticheat.society;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/** Filters new observations only. Historical profiles remain available to staff anywhere. */
public final class SocietyAreas {
    record Zone(String world, double x, double z, double radius) {
        boolean contains(double px, double pz) {
            double dx = px - x, dz = pz - z;
            return radius > 0 && dx * dx + dz * dz <= radius * radius;
        }
    }

    private static volatile SocietyAreas active;
    private final String primary;
    private final double radius;
    private final List<Zone> exclusions;
    private final Map<UUID, List<Zone>> cache = new ConcurrentHashMap<>();

    SocietyAreas(String primary, ConfigurationSection config, Logger log) {
        this.primary = primary;
        double configured = config.getDouble("society.spawn-radius", 64);
        radius = Double.isFinite(configured) && configured >= 0 ? configured : 64;
        exclusions = new ArrayList<>();
        for (var entry : config.getMapList("society.excluded-areas")) {
            if (entry.get("world") instanceof String name && !name.isBlank()
                    && entry.get("x") instanceof Number x && entry.get("z") instanceof Number z
                    && entry.get("radius") instanceof Number r && r.doubleValue() > 0
                    && Double.isFinite(x.doubleValue()) && Double.isFinite(z.doubleValue())
                    && Double.isFinite(r.doubleValue())) {
                exclusions.add(new Zone(name, x.doubleValue(), z.doubleValue(), r.doubleValue()));
            } else log.warning("Ignoring invalid society.excluded-areas entry in config.yml");
        }
    }

    public static void reload(JavaPlugin plugin) {
        var worlds = plugin.getServer().getWorlds();
        active = worlds.isEmpty() ? null : new SocietyAreas(worlds.getFirst().getName(), plugin.getConfig(), plugin.getLogger());
    }

    public static void invalidate(World world) {
        var areas = active;
        if (areas != null) areas.cache.remove(world.getUID());
    }

    boolean standard(String name, World.Environment type) {
        return switch (type) {
            case NORMAL -> primary.equals(name);
            case NETHER -> (primary + "_nether").equals(name);
            case THE_END -> (primary + "_the_end").equals(name);
            default -> false;
        };
    }

    private List<Zone> zones(World world) {
        String name = world.getName();
        if (!standard(name, world.getEnvironment())) return List.of();
        var spawn = world.getSpawnLocation();
        var zones = new ArrayList<Zone>();
        zones.add(new Zone(name, spawn.getX(), spawn.getZ(), radius));
        for (var zone : exclusions) if (zone.world.equals(name)) zones.add(zone);
        return List.copyOf(zones);
    }

    boolean allows(World world, double x, double z) {
        var zones = cache.get(world.getUID());
        if (zones == null) zones = cache.computeIfAbsent(world.getUID(), ignored -> zones(world));
        if (zones.isEmpty()) return false;
        for (int i = 0; i < zones.size(); i++) if (zones.get(i).contains(x, z)) return false;
        return true;
    }

    static boolean tracks(Player player, Location at) {
        var areas = active;
        return areas != null && areas.allows(at.getWorld(), at.getX(), at.getZ())
                && !player.getScoreboardTags().contains("fac_event");
    }
}
