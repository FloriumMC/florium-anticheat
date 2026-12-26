package dev.florium.anticheat.listeners;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.SuppressionEffects;
import dev.florium.anticheat.checks.movement.PredictionCheck;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.compat.grimac.GrimCompat;
import dev.florium.anticheat.compat.viaversion.ViaVersionCompat;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.CriticalHitEvent;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.services.MonitorHologramService;
import dev.florium.anticheat.services.RecentBlockPlacements;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.society.SocietyAreas;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Location;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FireworkExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;

public final class BukkitEventListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSpawnChange(org.bukkit.event.world.SpawnChangeEvent event) {
        SocietyAreas.invalidate(event.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(org.bukkit.event.world.WorldUnloadEvent event) {
        SocietyAreas.invalidate(event.getWorld());
    }

    @EventHandler
    public void onServer(ServerLoadEvent event) {
        GrimCompat.check();
        ViaVersionCompat.check();
    }

    public static final class PaperAttackListener implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST)
        public void enforceBeforeAttack(PrePlayerAttackEntityEvent event) {
            if (!CheckEvents.isRemoteEnabled()) return;
            Player player = event.getPlayer();
            PacketEventScheduler.beforeServerAction(player);
            PlayerProfile profile = Players.getProfile(player);
            if (profile == null) return;

            long now = System.currentTimeMillis();
            boolean rejected = profile.getUseEntityCancellation().consume(now, event.getAttacked().getEntityId(), true);
            if (rejected || profile.getAttackBlockToTime() > now) event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforceAttack(EntityDamageByEntityEvent event) {
        if (!dev.florium.anticheat.events.CheckEvents.isRemoteEnabled()) return;
        if (!(event.getDamager() instanceof Player player)) return;
        PacketEventScheduler.beforeServerAction(player);
        PlayerProfile damager = Players.getProfile(player);
        if (damager == null) return;
        long now = System.currentTimeMillis();
        boolean rejected = !ServerCompatibility.get().supportsSimulation()
                && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && damager.getUseEntityCancellation().consume(now, event.getEntity().getEntityId(), true);
        if (rejected || damager.getAttackBlockToTime() > now) {
            event.setCancelled(true);
            return;
        }
        if (event.getEntity() instanceof Player target) {
            PlayerProfile victim = Players.getProfile(target);
            double factor = SuppressionEffects.multiplier(damager, now, true) * SuppressionEffects.multiplier(victim, now, false);
            event.setDamage(event.getDamage() * factor);
            damager.damageCutter = Math.max(damager.damageCutter - 0.01f, 0);
            dispatch(target, event);
        }
        dispatch(player, event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforceEntityInteraction(PlayerInteractEntityEvent event) {
        if (!dev.florium.anticheat.events.CheckEvents.isRemoteEnabled()) return;
        PacketEventScheduler.beforeServerAction(event.getPlayer());
        PlayerProfile profile = Players.getProfile(event.getPlayer());
        if (profile != null && profile.getUseEntityCancellation().consume(
                System.currentTimeMillis(), event.getRightClicked().getEntityId(), false))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void enforceEntityInteractionAt(PlayerInteractAtEntityEvent event) {
        enforceEntityInteraction(event);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Players.init(event.getPlayer());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        ManualReviewService.forgetViewer(event.getPlayer().getUniqueId());
        MonitorHologramService.remove(event.getPlayer());
        PacketEventScheduler.retire(event.getPlayer().getUniqueId());
        ManualReviewService.handleBoundary(event.getPlayer());
        Players.unload(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player player)
            PacketEventScheduler.beforeServerAction(player);
        if (e.getInventory().getHolder()
                instanceof AbstractGui gui) {
            e.setCancelled(true);
            if (e.getRawSlot() >= 0
                    && e.getRawSlot()
                    < e.getInventory().getSize()) {
                gui.click(e);
            }
            return;
        }
        dispatch(e.getWhoClicked() instanceof Player player ? player : null, e);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getInventory().getHolder()
                instanceof AbstractGui)) {
            return;
        }
        int topSize = event.getInventory().getSize();
        if (event.getRawSlots().stream().anyMatch(slot -> slot < topSize)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBedEnter(PlayerBedEnterEvent event) {
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        dispatch(event.getEntity() instanceof Player player ? player : null, event);
        if (event instanceof EntityDamageByEntityEvent damage
                && damage.getDamager() instanceof Player attacker) {
            if (Players.getProfile(attacker) instanceof PlayerProfile profile) {
                profile.damageCutter = Math.clamp(profile.damageCutter - 0.01f, 0f, 1f);
            }
            boolean critical = dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()
                    && damage.isCritical();
            ManualReviewService.captureHit(attacker, damage.getEntity(), critical);
            if (damage.getEntity() instanceof Player victim && damage.getFinalDamage() > 0) {
                Society.damage(attacker, victim);
            }
            dispatch(
                    attacker,
                    new CriticalHitEvent(
                            damage.getEntity(),
                            critical
                    )
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitySpawn(EntitySpawnEvent event) {
        if (!predictionEnabled()) return;
        if (!(event.getEntity() instanceof Firework firework)
                || !(firework.getAttachedTo() instanceof Player player)) {
            return;
        }
        PlayerProfile profile = Players.getProfile(player);
        if (profile == null || !profile.getMovementCheckRunner().active()) {
            return;
        }
        int remainingTicks = Math.max(
                1,
                firework.getTicksToDetonate() - firework.getTicksFlown() + 1
        );
        profile.getMovementCheckRunner().startRocket(firework.getUniqueId(), remainingTicks);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFireworkExplode(FireworkExplodeEvent event) {
        if (!predictionEnabled()) return;
        Firework firework = event.getEntity();
        if (!(firework.getAttachedTo() instanceof Player player)) {
            return;
        }
        PlayerProfile profile = Players.getProfile(player);
        if (profile != null) profile.getMovementCheckRunner().stopRocket(firework.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        PlayerProfile profile = Players.getProfile(event.getPlayer());
        if (profile != null) {
            profile.getUseEntityCancellation().clear();
            profile.getMovementCheckRunner().reset();
            profile.getSociety().clear();
        }
        ManualReviewService.handleBoundary(event.getPlayer());
        dispatch(event.getPlayer(), event);
        if (profile != null) teleportSpectators(profile, event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        PlayerProfile profile = Players.getProfile(event.getPlayer());
        if (profile != null) {
            profile.getUseEntityCancellation().clear();
            profile.getMovementCheckRunner().reset();
            profile.getSociety().clear();
        }
        ManualReviewService.handleBoundary(event.getPlayer());
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProjectile(PlayerLaunchProjectileEvent event) {
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        ManualReviewService.handleBoundary(event.getPlayer());
        PlayerProfile profile = Players.getProfile(event.getPlayer());
        if (profile != null) profile.getMovementCheckRunner().reset();
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Society.death(event.getEntity());
        ManualReviewService.handleBoundary(event.getEntity());
        dispatch(event.getEntity(), event);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        PacketEventScheduler.beforeServerAction(event.getPlayer());
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCompletedBlockPlace(BlockPlaceEvent event) {
        if (!event.canBuild()) return;
        var placer = event.getPlayer().getUniqueId();
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (var replaced : multi.getReplacedBlockStates()) {
                RecentBlockPlacements.record(replaced.getBlock(), placer);
            }
        } else {
            RecentBlockPlacements.record(event.getBlockPlaced(), placer);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        PacketEventScheduler.beforeServerAction(event.getPlayer());
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCompletedMiningBreak(BlockBreakEvent event) {
        dispatch(event.getPlayer(),
                new dev.florium.anticheat.checks.neural.xray.XrayMLCheck.CompletedBlockBreak(event));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        PacketEventScheduler.beforeServerAction(event.getPlayer());
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        piston(event.getBlock().getLocation(),
                event.getDirection().getDirection()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(PlayerAttemptPickupItemEvent event) {
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCompletedPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) Society.pickup(player, event.getItem());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        var profile = Players.getProfile(event.getPlayer());
        if (profile != null) profile.getSociety().clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        piston(event.getBlock().getLocation(),
                event.getDirection().getDirection().multiply(-1.0)
        );
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAnimation(PlayerAnimationEvent event) {
        ManualReviewService.captureSwing(event.getPlayer());
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        dispatch(event.getPlayer(), event);
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJump(PlayerJumpEvent event) {
        dispatch(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onVehicleExit(VehicleExitEvent event) {
        if (event.getExited() instanceof Player rider) {
            var profile = Players.getProfile(rider);
            if (profile != null) profile.getMovementCheckRunner().reset();
        }
        dispatch(
                event.getExited() instanceof Player player ? player : null,
                event
        );
    }

    private static void teleportSpectators(PlayerProfile profile, Location loc) {
        if (loc == null) return;
        for (PlayerProfile spec : profile.getSpectators()) {
            if (spec.isSpectating()) {
                spec.getPlayer().teleport(loc);
            }
        }
    }

    private static void dispatch(Player player, Object event) {
        if (player == null) {
            return;
        }
        PlayerProfile profile = Players.getProfile(player);
        if (profile != null) {
            profile.run(event);
        }
    }

    private static boolean predictionEnabled() {
        var check = Checks.getInstances().get(PredictionCheck.class);
        return check != null && check.enabled && CheckEvents.isRemoteEnabled()
                && ServerCompatibility.get().supportsSimulation();
    }

    private static void piston(Location origin, org.bukkit.util.Vector pistonDirection) {
        if (!predictionEnabled()) return;
        for (Player player : origin.getWorld().getNearbyPlayers(origin, 5)) {
            if (!PlatformScheduler.isOwned(player)) continue;
            PlayerProfile profile = Players.getProfile(player);
            if (profile != null) profile.getMovementCheckRunner().piston(pistonDirection);
        }
    }
}
