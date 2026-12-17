package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.List;

public abstract class RemoteManualBrowserGui extends AbstractGui {
    private final int statusSlot;
    private Runnable retry;

    RemoteManualBrowserGui(Player player, int statusSlot) {
        super(player);
        this.statusSlot = statusSlot;
    }

    @Override
    protected final boolean populateSynchronously() {
        return true;
    }

    public final void showLoading() {
        retry = null;
        getInventory().setItem(statusSlot, statusItem(Material.GRAY_DYE, "&7Загрузка датасетов…", List.of()));
    }

    public final void showLoadError(Runnable retry) {
        this.retry = retry;
        getInventory().setItem(statusSlot, statusItem(Material.BARRIER,
                "&cНе удалось загрузить датасеты", List.of("&7Нажмите, чтобы повторить")));
    }

    public final void showItems(List<SaasClient.ReviewItem> items) {
        retry = null;
        Inventory view = getInventory();
        view.clear(statusSlot);
        renderItems(view, items);
    }

    protected abstract void renderItems(Inventory inventory, List<SaasClient.ReviewItem> items);

    @Override
    public final void click(InventoryClickEvent event) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !player.hasPermission("florium.manual")) return;
        if (event.getRawSlot() == statusSlot && retry != null) {
            Runnable action = retry;
            retry = null;
            next(player, action);
            return;
        }
        clickMenu(event, player);
    }

    protected abstract void clickMenu(InventoryClickEvent event, Player player);

    protected final void next(Player player, Runnable action) {
        PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> {
            if (getInventory().getViewers().contains(player)) action.run();
        });
    }

    private static ItemStack statusItem(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.displayName(MessageUtils.wrapColors(name).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(line -> MessageUtils.wrapColors(line).decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        return item;
    }
}
