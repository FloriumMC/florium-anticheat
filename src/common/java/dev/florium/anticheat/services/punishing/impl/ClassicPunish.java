package dev.florium.anticheat.services.punishing.impl;

import dev.florium.anticheat.platform.inventory.ItemStackHelper;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.punishing.IPunishAnimator;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.concurrent.ThreadLocalRandom;

public class ClassicPunish extends IPunishAnimator {
    Location location;
    @Override
    public void startAnim(PlayerProfile profile) {
        location = profile.getPlayer().getLocation();
    }

    @Override
    public void tickAnim(PlayerProfile profile) {
        Player player = profile.getPlayer();
        Inventory inv = player.getInventory();
        World w = player.getWorld();
        player.teleportAsync(location);
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack content = inv.getItem(i);
            if (ItemStackHelper.isEmpty(content)) continue;
            inv.clear(i);
            dropItem(w, player.getLocation().add(0, 1, 0), content);
            w.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1, animation / 50);
            break;
        }
        if (inv.isEmpty()) animation = 1000;

        animation++;
    }

    @Override
    public void endAnim(PlayerProfile profile) {
        Player player = profile.getPlayer();
        Inventory inv = player.getInventory();
        World w = player.getWorld();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack content = inv.getItem(i);
            if (ItemStackHelper.isEmpty(content)) continue;
            inv.clear(i);
            dropItem(w, player.getLocation().add(0, 1, 0), content);
        }
    }

    private void dropItem(World w, Location loc, ItemStack content) {
        // The callback overload changed its binary signature after 1.16.
        Item item = w.dropItemNaturally(loc, content);
        item.setVelocity(
                new Vector(
                        ThreadLocalRandom.current().nextDouble(-0.1, 0.1),
                        ThreadLocalRandom.current().nextDouble(0.5, 1.2),
                        ThreadLocalRandom.current().nextDouble(-0.1, 0.1)
                ));
        item.setPickupDelay(200);
    }

    @Override
    public int duration() {
        return 100;
    }

    @Override
    public String name() {
        return "vulcan";
    }
}
