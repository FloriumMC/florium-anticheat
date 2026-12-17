package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;

public final class RemoteManualRootGui extends RemoteManualBrowserGui {
    public RemoteManualRootGui(Player player) {
        super(player, 13);
        params(27, "%prefix% &7- all datasets");
    }

    @Override
    protected void clickMenu(InventoryClickEvent event, Player player) {
        if (event.getRawSlot() == 11) {
            next(player, () -> ManualReviewService.get().openPendingServers(player, 0));
        } else if (event.getRawSlot() == 15) {
            next(player, () -> ManualReviewService.get()
                    .openRemoteQueue(player, "ACTIVE", null, 0));
        }
    }

    @Override
    protected void createInventory(Inventory inventory) {
        showSections(inventory, "&8—", "&8—");
    }

    @Override
    protected void renderItems(Inventory inventory, List<SaasClient.ReviewItem> items) {
        long pending = items.stream().filter(item -> "PENDING".equalsIgnoreCase(item.state)).count();
        long active = items.stream().filter(item -> "ACTIVE".equalsIgnoreCase(item.state)).count();
        showSections(inventory, "&f" + pending, "&f" + active);
    }

    private void showSections(Inventory inventory, String pending, String active) {
        inventory.setItem(11, item(Material.CLOCK, "&eЗапросы (pending)",
                List.of("&7Ожидают проверки: " + pending,
                        "", "<white>Открыть список серверов")));
        inventory.setItem(15, item(Material.EMERALD_BLOCK, "&aАктивные",
                List.of("&7Активных датасетов: " + active,
                        "", "<white>Открыть датасеты")));
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(style(MessageUtils.wrapColors(name)));
        meta.lore(lore.stream().map(MessageUtils::wrapColors)
                .map(RemoteManualRootGui::style).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static Component style(Component value) {
        return value.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

}
