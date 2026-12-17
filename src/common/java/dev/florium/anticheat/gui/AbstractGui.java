package dev.florium.anticheat.gui;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

public abstract class AbstractGui implements InventoryHolder {
    protected Inventory inventory;
    protected int size = 54;
    protected Component title = Component.empty();
    protected Player target;
    protected PlayerProfile profile;
    public AbstractGui(Player target) {
        if (target == null) return;
        this.target = target;
        this.profile = Players.getProfile(target);
    }
    public void click(InventoryClickEvent slot) {
        slot.setCancelled(true);
    }
    protected abstract void createInventory(Inventory inv);
    protected boolean populateSynchronously() {
        return false;
    }
    protected void params(int size, String title) {
        this.size = size;
        this.title = MessageUtils.wrapColors(title);
    }

    @Override
    public @NotNull Inventory getInventory() {
        if (inventory == null) {
            inventory = Bukkit.createInventory(this, size, title);
            if (populateSynchronously()) createInventory(inventory);
            else PlatformScheduler.runAsync(FloriumAC.getInstance(), () -> createInventory(inventory));
        }
        return inventory;
    }
}
