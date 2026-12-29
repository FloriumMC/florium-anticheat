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

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RemoteManualQueueGui extends RemoteManualBrowserGui {

    private static final int CAPACITY = 45;
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("HH:mm dd.MM.yyyy")
                    .withZone(ZoneId.systemDefault());
    private final Map<Integer, SaasClient.ReviewItem> bySlot =
            new HashMap<>();
    private final String state;
    private final String serverName;
    private final int requestedPage;
    private int page;
    private int pages = 1;
    private boolean loaded;

    public RemoteManualQueueGui(
            Player player,
            String state,
            String serverName,
            int requestedPage
    ) {
        super(player, 22);
        this.state = state;
        this.serverName = serverName;
        this.requestedPage = requestedPage;
        String section = "PENDING".equalsIgnoreCase(state)
                ? "pending / " + safe(serverName) : "active";
        params(54, "%prefix% &7- " + section);
    }

    @Override
    protected void clickMenu(InventoryClickEvent event, Player player) {
        int slot = event.getRawSlot();
        SaasClient.ReviewItem item = bySlot.get(slot);
        if (item != null) {
            boolean verdictOnly = event.isShiftClick();
            next(player, () -> {
                player.closeInventory();
                if (!verdictOnly && item.hasReplay) {
                    ManualReviewService.get().startRemoteReplay(
                            player, item.id, page);
                } else {
                    player.openInventory(new RemoteManualDecisionGui(player, item.id, page, item.hasReplay, item.detector).getInventory());
                }
            });
        } else if (slot == 45 && page > 0) {
            next(player, () -> ManualReviewService.get()
                    .resumeRemoteQueue(player, page - 1));
        } else if (slot == 53 && page + 1 < pages) {
            next(player, () -> ManualReviewService.get()
                    .resumeRemoteQueue(player, page + 1));
        } else if (slot == 49 && loaded) {
            next(player, () -> ManualReviewService.get()
                    .openRemoteQueue(player, page));
        } else if (slot == 48) {
            next(player, () -> ManualReviewService.get().openRemoteParent(player));
        }
    }

    @Override
    protected void createInventory(Inventory inventory) {
        inventory.setItem(48, item(Material.ARROW,
                "&7Back", List.of("&7Return to previous menu")));
    }

    public boolean isLoaded() {
        return loaded;
    }

    @Override
    protected void renderItems(Inventory inventory, List<SaasClient.ReviewItem> source) {
        bySlot.clear();
        inventory.clear();
        createInventory(inventory);
        List<SaasClient.ReviewItem> filtered = source.stream()
                .filter(item -> state.equalsIgnoreCase(item.state))
                .filter(item -> serverName == null || serverName.equalsIgnoreCase(safe(item.serverName)))
                .toList();
        int total = filtered.size();
        pages = Math.max(1, (total + CAPACITY - 1) / CAPACITY);
        page = Math.max(0, Math.min(loaded ? page : requestedPage, pages - 1));
        int from = page * CAPACITY;
        List<SaasClient.ReviewItem> items = filtered.subList(from, Math.min(total, from + CAPACITY));
        loaded = true;
        int end = Math.min(items.size(), CAPACITY);
        for (int index = 0; index < end; index++) {
            SaasClient.ReviewItem value = items.get(index);
            int slot = index;
            bySlot.put(slot, value);
            boolean pend = "PENDING".equals(value.state);
            String pending = pend
                    ? "&ePENDING" : "&aACTIVE";
            String label = "CHEAT".equals(value.label)
                    ? "&cCHEAT" : "&aLEGIT";
            boolean scored = Double.isFinite(value.probability)
                    && value.probability >= 0 && value.probability <= 1
                    && value.contradictionScore >= 0.0D;
            inventory.setItem(slot, item(
                    dev.florium.anticheat.neural.NeuralCheckRegistry.guiMaterial(value.detector),
                    dev.florium.anticheat.manual.ManualDetectorTag.label(target, value.detector) + "<white>" + safe(value.playerName) + " &7- "
                            + DATE.format(Instant.ofEpochMilli(
                            value.capturedAt)),
                    List.of(
                            "&7state: " + pending,
                            "&7label: " + label,
                            "&7server: &f" + safe(value.serverName),
                            "&7context: &f" + safe(value.context),
                            "&7session: &8" + abbreviate(value.sessionId),
                            "&7samples: &f" + value.sampleCount,
                            scored ? String.format(
                                    Locale.US,
                                    "&7cheat probability: &f%.1f%%",
                                    value.probability * 100.0D)
                                    : "&7cheat probability: &8unavailable",
                            scored ? String.format(
                                    Locale.US,
                                    "&7label contradiction: &e%.1f%%",
                                    value.contradictionScore * 100.0D)
                                    : "&7label contradiction: &8unavailable",
                            "&7replay: " + (value.hasReplay
                                    ? "&ayes" : "&cno"),
                            "",
                            value.hasReplay
                                    ? "<white>Click to watch and edit"
                                    : "<white>Click to edit"
                    )));
        }
        if (page > 0) {
            inventory.setItem(45, item(Material.ARROW,
                    "&ePrevious", List.of()));
        }
        inventory.setItem(49, item(Material.COMPASS,
                "<white>Refresh", List.of(
                        "&7Page: &f" + (page + 1) + "/" + pages,
                        "&7All SaaS entries: &f" + total)));
        if (page + 1 < pages) {
            inventory.setItem(53, item(Material.ARROW,
                    "&eNext", List.of()));
        }
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private static String abbreviate(String value) {
        String safe = safe(value);
        return safe.length() <= 20
                ? safe
                : safe.substring(0, 8) + "…"
                + safe.substring(safe.length() - 8);
    }

    private static ItemStack item(
            Material material, String name, List<String> lore
    ) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(style(MessageUtils.wrapColors(name)));
        meta.lore(lore.stream().map(MessageUtils::wrapColors)
                .map(RemoteManualQueueGui::style).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static Component style(Component value) {
        return value.decoration(TextDecoration.ITALIC,
                TextDecoration.State.FALSE);
    }

}
