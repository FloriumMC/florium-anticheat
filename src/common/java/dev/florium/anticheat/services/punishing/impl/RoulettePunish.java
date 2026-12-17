package dev.florium.anticheat.services.punishing.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.platform.inventory.ItemStackHelper;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class RoulettePunish extends IPunishAnimator {
    private static final int THROW_INTERVAL = 5;
    private final List<OrbitItem> rolling = new ArrayList<>();
    private Location location;
    private int ticks;
    private int totalItems;
    private volatile boolean playerTeleportPending;

    @Override
    public void startAnim(PlayerProfile profile) {
        Player player = profile.getPlayer();
        location = player.getLocation().clone();
        Inventory inventory = player.getInventory();
        // Use the actual inventory size: armor and offhand are included as well.
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (ItemStackHelper.isEmpty(stack)) continue;
            Item item = location.getWorld().dropItem(location.clone().add(0, 1.2, 0), stack.clone());
            item.setGravity(false);
            item.setVelocity(new Vector());
            item.setPickupDelay(Integer.MAX_VALUE);
            item.setCanMobPickup(false);
            item.setCanPlayerPickup(false);
            rolling.add(new OrbitItem(item, slot, stack.clone()));
            inventory.clear(slot);
        }

        totalItems = rolling.size();
        for (OrbitItem orbit : rolling) {
            double angle = ticks * 0.12 + orbit.index * Math.PI * 2 / totalItems;
            Location target = location.clone().add(Math.cos(angle) * 1.6,
                    1.2, Math.sin(angle) * 1.6);
            orbit.item.teleport(target);
            orbit.move(target);
        }
        if (rolling.isEmpty()) animation = duration() + 1;
    }

    @Override
    public void tickAnim(PlayerProfile profile) {
        if (rolling.isEmpty()) {
            animation = duration() + 1;
            return;
        }
        Player player = profile.getPlayer();
        player.setFallDistance(0);
        if (!playerTeleportPending) {
            playerTeleportPending = true;
            player.teleportAsync(location).whenComplete((success, failure) -> playerTeleportPending = false);
        }
        ticks++;
        for (OrbitItem orbit : rolling) {
            double angle = ticks * 0.12 + orbit.index * Math.PI * 2 / totalItems;
            Location target = location.clone().add(Math.cos(angle) * 1.6,
                    1.2, Math.sin(angle) * 1.6);
            orbit.move(target);
        }
        if (ticks % THROW_INTERVAL == 0) {
            OrbitItem thrown = rolling.remove(ThreadLocalRandom.current().nextInt(rolling.size()));
            thrown.release();
            location.getWorld().playSound(location, Sound.BLOCK_DISPENSER_DISPENSE, 1, 1.2f);
        }
        if (rolling.isEmpty()) animation = duration() + 1;
    }

    @Override
    public void endAnim(PlayerProfile profile) {
        // Also release the remaining real items if the animation is interrupted.
        for (OrbitItem orbit : rolling) orbit.release();
        rolling.clear();
        Inventory inventory = profile.getPlayer().getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (ItemStackHelper.isEmpty(stack)) continue;
            profile.getPlayer().getWorld().dropItemNaturally(location.clone().add(0, 1.2, 0), stack);
            inventory.clear(slot);
        }
    }

    @Override
    public void cancelAnim(PlayerProfile profile) {
        Inventory inventory = profile.getPlayer().getInventory();
        for (OrbitItem orbit : rolling) {
            orbit.cancelled = true;
            PlatformScheduler.runEntity(FloriumAC.getInstance(), orbit.item, orbit.item::remove);
            if (ItemStackHelper.isEmpty(inventory.getItem(orbit.slot))) {
                inventory.setItem(orbit.slot, orbit.stack);
            } else {
                for (ItemStack remaining : inventory.addItem(orbit.stack).values()) {
                    location.getWorld().dropItemNaturally(location, remaining);
                }
            }
        }
        rolling.clear();
    }

    @Override
    public int duration() {
        // Completion is driven by the last throw, rather than a fixed five-second timer.
        return Math.max(1, totalItems * THROW_INTERVAL);
    }

    @Override
    public String name() {
        return "roulette";
    }

    private final class OrbitItem {
        private final Item item;
        private final int index;
        private final int slot;
        private final ItemStack stack;
        private volatile boolean released;
        private volatile boolean cancelled;
        // These fields are only accessed by the item's entity scheduler.
        private boolean launched;

        private OrbitItem(Item item, int slot, ItemStack stack) {
            this.item = item;
            this.index = rolling.size();
            this.slot = slot;
            this.stack = stack;
        }

        private void move(Location target) {
            PlatformScheduler.runEntity(FloriumAC.getInstance(), item, () -> {
                if (cancelled) return;
                if (released) {
                    launch();
                    return;
                }
                // Send motion every tick so clients interpolate the orbit continuously.
                // Repeated async teleports can leave dropped-item rendering stationary.
                if (!item.getWorld().equals(target.getWorld())) return;
                item.setVelocity(target.toVector().subtract(item.getLocation().toVector()));
            });
        }

        private void release() {
            released = true;
            PlatformScheduler.runEntity(FloriumAC.getInstance(), item, this::launch);
        }

        private void launch() {
            if (launched) return;
            launched = true;
            ThreadLocalRandom random = ThreadLocalRandom.current();
            item.setGravity(true);
            item.setCanMobPickup(true);
            item.setCanPlayerPickup(true);
            item.setPickupDelay(40);
            item.setVelocity(new Vector(random.nextDouble(-0.2, 0.2),
                    random.nextDouble(0.3, 0.65), random.nextDouble(-0.2, 0.2)));
        }
    }
}
