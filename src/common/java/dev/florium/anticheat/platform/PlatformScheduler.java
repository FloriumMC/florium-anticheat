package dev.florium.anticheat.platform;

import dev.florium.anticheat.compat.common.ServerCompatibility;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/** Keeps Folia APIs out of the legacy scheduler path. */
public final class PlatformScheduler {
    private PlatformScheduler() {}
    public interface Task { void cancel(); }
    private static boolean legacy() { return !ServerCompatibility.get().supportsSimulation(); }
    private static Task wrap(BukkitTask task) { return task == null ? null : task::cancel; }
    public static void runGlobal(Plugin plugin, Runnable action) {
        if (legacy()) Bukkit.getScheduler().runTask(plugin, guarded(action));
        else ModernPlatformScheduler.runGlobal(plugin, action);
    }
    public static Task runGlobalLater(Plugin plugin, Runnable action, long delay) {
        return legacy() ? wrap(Bukkit.getScheduler().runTaskLater(plugin, guarded(action), Math.max(1, delay)))
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.runGlobalLater(plugin, action, delay));
    }
    public static Task repeatGlobal(Plugin plugin, Runnable action, long delay, long period) {
        return legacy() ? wrap(Bukkit.getScheduler().runTaskTimer(plugin, guarded(action), Math.max(1, delay), Math.max(1, period)))
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.repeatGlobal(plugin, action, delay, period));
    }
    public static void runEntity(Plugin plugin, Entity entity, Runnable action) {
        runEntity(plugin, entity, action, null);
    }
    public static boolean runEntity(Plugin plugin, Entity entity, Runnable action, Runnable retired) {
        if (entity == null) return false;
        if (!legacy()) return ModernPlatformScheduler.runEntity(plugin, entity, action, retired);
        Bukkit.getScheduler().runTask(plugin, guarded(() -> {
            if (entity.isValid()) action.run();
            else if (retired != null) retired.run();
        }));
        return true;
    }
    public static Task runEntityLater(Plugin plugin, Entity entity, Runnable action, long delay) {
        if (entity == null) return null;
        return legacy() ? runGlobalLater(plugin, () -> { if (entity.isValid()) action.run(); }, delay)
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.runEntityLater(plugin, entity, action, delay));
    }
    public static Task repeatEntity(Plugin plugin, Entity entity, Runnable action, long delay, long period) {
        if (entity == null) return null;
        return legacy() ? repeatGlobal(plugin, () -> { if (entity.isValid()) action.run(); }, delay, period)
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.repeatEntity(plugin, entity, action, delay, period));
    }
    public static void runRegion(Plugin plugin, Location location, Runnable action) {
        if (location == null || location.getWorld() == null) return;
        if (legacy()) runGlobal(plugin, action);
        else ModernPlatformScheduler.runRegion(plugin, location, action);
    }
    public static Task repeatRegion(Plugin plugin, Location location, Runnable action, long delay, long period) {
        if (location == null || location.getWorld() == null) return null;
        return legacy() ? repeatGlobal(plugin, action, delay, period)
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.repeatRegion(plugin, location, action, delay, period));
    }
    public static Task runAsync(Plugin plugin, Runnable action) {
        return legacy() ? wrap(Bukkit.getScheduler().runTaskAsynchronously(plugin, guarded(action)))
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.runAsync(plugin, action));
    }
    public static Task runAsyncLater(Plugin plugin, Runnable action, long delay) {
        return legacy() ? wrap(Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, guarded(action), Math.max(1, delay)))
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.runAsyncLater(plugin, action, delay));
    }
    public static Task repeatAsync(Plugin plugin, Runnable action, long delay, long period) {
        return legacy() ? wrap(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, guarded(action), Math.max(1, delay), Math.max(1, period)))
                : ModernPlatformScheduler.wrap(ModernPlatformScheduler.repeatAsync(plugin, action, delay, period));
    }
    public static void runForSender(Plugin plugin, CommandSender sender, Runnable action) {
        if (sender instanceof Entity entity) runEntity(plugin, entity, action);
        else runGlobal(plugin, action);
    }
    public static boolean isOwned(Entity entity) {
        return entity != null && (legacy() ? Bukkit.isPrimaryThread() : ModernPlatformScheduler.isOwned(entity));
    }
    public static boolean isOwned(Location location) {
        return location != null && location.getWorld() != null
                && (legacy() ? Bukkit.isPrimaryThread() : ModernPlatformScheduler.isOwned(location));
    }
    public static void cancelAll(Plugin plugin) {
        if (legacy()) Bukkit.getScheduler().cancelTasks(plugin);
        else ModernPlatformScheduler.cancelAll(plugin);
    }
    private static Runnable guarded(Runnable action) {
        return () -> {
            try { action.run(); }
            catch (Throwable failure) { Bukkit.getLogger().log(java.util.logging.Level.SEVERE, "Florium scheduled task failed", failure); }
        };
    }
}
