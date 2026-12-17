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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RemotePendingServersGui extends RemoteManualBrowserGui {
    private static final int CAPACITY = 45;
    private final Map<Integer, String> bySlot = new LinkedHashMap<>();
    private final int requestedPage;
    private int page;
    private int pages = 1;

    public RemotePendingServersGui(Player player, int requestedPage) {
        super(player, 22);
        this.requestedPage = requestedPage;
        params(54, "%prefix% &7- pending servers");
    }

    @Override
    protected void renderItems(Inventory inventory, List<SaasClient.ReviewItem> items) {
        Map<String, Long> grouped = items
                .stream().filter(item -> "PENDING".equalsIgnoreCase(item.state))
                .collect(java.util.stream.Collectors.groupingBy(
                        item -> item.serverName == null || item.serverName.isBlank()
                                ? "unknown" : item.serverName,
                        java.util.TreeMap::new,
                        java.util.stream.Collectors.counting()));
        var servers = List.copyOf(grouped.entrySet());
        pages = Math.max(1, (servers.size() + CAPACITY - 1) / CAPACITY);
        page = Math.max(0, Math.min(requestedPage, pages - 1));
        int from = page * CAPACITY;
        int to = Math.min(servers.size(), from + CAPACITY);
        for (int index = from; index < to; index++) {
            int slot = index - from;
            Map.Entry<String, Long> server = servers.get(index);
            bySlot.put(slot, server.getKey());
            inventory.setItem(slot, item(Material.OAK_SIGN,
                    "<white>" + server.getKey(),
                    List.of("&7Pending datasets: &f" + server.getValue(),
                            "", "<white>Открыть датасеты сервера")));
        }
        if (page > 0) inventory.setItem(45, item(Material.ARROW, "&eНазад", List.of()));
        inventory.setItem(49, item(Material.BARRIER, "&7Главное меню", List.of("&7Страница " + (page + 1) + "/" + pages)));
        if (page + 1 < pages) inventory.setItem(53, item(Material.ARROW, "&eВперёд", List.of()));
    }

    @Override
    protected void clickMenu(InventoryClickEvent event, Player player) {
        String server = bySlot.get(event.getRawSlot());
        if (server != null) {
            next(player, () -> ManualReviewService.get()
                    .openRemoteQueue(player, "PENDING", server, 0));
        } else if (event.getRawSlot() == 45 && page > 0) {
            next(player, () -> ManualReviewService.get().openPendingServers(player, page - 1));
        } else if (event.getRawSlot() == 53 && page + 1 < pages) {
            next(player, () -> ManualReviewService.get().openPendingServers(player, page + 1));
        } else if (event.getRawSlot() == 49) {
            next(player, () -> ManualReviewService.get().openRemoteRoot(player));
        }
    }

    @Override
    protected void createInventory(Inventory inventory) {
        inventory.setItem(49, item(Material.BARRIER, "&7Главное меню", List.of()));
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(style(MessageUtils.wrapColors(name)));
        meta.lore(lore.stream().map(MessageUtils::wrapColors)
                .map(RemotePendingServersGui::style).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static Component style(Component value) {
        return value.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

}
