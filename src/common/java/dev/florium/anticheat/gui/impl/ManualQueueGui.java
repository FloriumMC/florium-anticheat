package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.manual.ManualReplaySummary;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class ManualQueueGui extends AbstractGui {

    private static final int PAGE_CAPACITY = 45;
    private static final int PREVIOUS_SLOT = 45;
    private static final int PAGE_SLOT = 49;
    private static final int NEXT_SLOT = 53;
    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm dd.MM.yyyy")
                    .withZone(ZoneId.systemDefault());

    private List<ManualReplaySummary> sessions;
    private final Map<Integer, UUID> replayBySlot = new HashMap<>();
    private final int page;
    private int pageCount;

    public ManualQueueGui(
            Player player,
            List<ManualReplaySummary> sessions,
            int requestedPage
    ) {
        super(player);
        this.sessions = sessions == null
                ? List.of()
                : List.copyOf(sessions);
        pageCount = Math.max(
                1,
                (this.sessions.size() + PAGE_CAPACITY - 1) / PAGE_CAPACITY
        );
        page = Math.max(0, Math.min(requestedPage, pageCount - 1));
        params(54, "%prefix% &7- manual review");
    }

    public void showItems(List<ManualReplaySummary> rows) {
        sessions = List.copyOf(rows);
        pageCount = Math.max(1, (sessions.size() + PAGE_CAPACITY - 1) / PAGE_CAPACITY);
        replayBySlot.clear();
        inventory.clear();
        createInventory(inventory);
    }

    @Override
    protected boolean populateSynchronously() {
        return true;
    }

    @Override
    public void click(InventoryClickEvent event) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= size) {
            return;
        }

        UUID replayId = replayBySlot.get(slot);
        if (replayId != null) {
            boolean verdictOnly = event.isShiftClick();
            runNextTick(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                player.closeInventory();
                if (verdictOnly) {
                    player.openInventory(new ManualDecisionGui(player, replayId, page, sessions.stream().filter(value -> value.replayId().equals(replayId)).findFirst().map(ManualReplaySummary::detector).orElse("aim")).getInventory());
                } else {
                    ManualReviewService.get().startReplay(
                            player, replayId, page);
                }
            });
            return;
        }
        if (slot == PREVIOUS_SLOT && page > 0) {
            runNextTick(player, () -> ManualReviewService.get()
                    .resumeQueue(player, page - 1));
        } else if (slot == NEXT_SLOT && page + 1 < pageCount) {
            runNextTick(player, () -> ManualReviewService.get()
                    .resumeQueue(player, page + 1));
        } else if (slot == PAGE_SLOT) {
            runNextTick(player, () -> ManualReviewService.get()
                    .openQueue(player, page));
        }
    }

    @Override
    protected void createInventory(Inventory inventory) {
        int start = page * PAGE_CAPACITY;
        int end = Math.min(sessions.size(), start + PAGE_CAPACITY);
        for (int index = start; index < end; index++) {
            int slot = index - start;
            ManualReplaySummary summary = sessions.get(index);
            replayBySlot.put(slot, summary.replayId());
            inventory.setItem(slot, sessionItem(summary));
        }

        if (page > 0) {
            inventory.setItem(
                    PREVIOUS_SLOT,
                    item(
                            Material.ARROW,
                            "&ePrevious page",
                            List.of("&7Open page " + page)
                    )
            );
        }
        inventory.setItem(
                PAGE_SLOT,
                item(
                        Material.COMPASS,
                        "<white>Page " + (page + 1) + " of " + pageCount,
                        List.of(
                                "&7Pending sessions: &f" + sessions.size(),
                                "&7Click to refresh"
                        )
                )
        );
        if (page + 1 < pageCount) {
            inventory.setItem(
                    NEXT_SLOT,
                    item(
                            Material.ARROW,
                            "&eNext page",
                            List.of("&7Open page " + (page + 2))
                    )
            );
        }
    }

    private ItemStack sessionItem(ManualReplaySummary summary) {
        String playerName = summary.playerName() == null
                || summary.playerName().isBlank()
                ? "unknown"
                : summary.playerName();
        String suggestion = String.valueOf(summary.suggestion())
                .toUpperCase(Locale.ROOT);
        if ("SKIP".equals(suggestion)) {
            suggestion = "UNKNOWN";
        }
        String suggestionColor = "CHEAT".equals(suggestion)
                ? "&c"
                : "LEGIT".equals(suggestion) ? "&a" : "&e";
        double rawProbability = summary.probability();
        double probability = Double.isFinite(rawProbability)
                ? Math.max(0.0D, Math.min(1.0D, rawProbability))
                : 0.0D;
        List<String> lore = new ArrayList<>();
        lore.add("&7samples: &f" + Math.max(0, summary.sampleCount()));
        lore.add(String.format(
                Locale.US,
                "&7duration: &f%.1fs",
                Math.max(0L, summary.durationMillis()) / 1000.0D
        ));
        lore.add("&7attacks: &f" + Math.max(0, summary.attackCount()));
        lore.add("&7hits: &a" + Math.max(0, summary.hitCount())
                + " &8| &7misses: &c" + Math.max(0, summary.missCount()));
        lore.add(String.format(
                Locale.US,
                "&7supposedly: %s%s &8(%.1f%%)",
                suggestionColor,
                suggestion,
                probability * 100.0D
        ));
        lore.add(String.format(
                Locale.US,
                "&7peak probability: &f%.1f%% &8| threshold %.1f%%",
                summary.prediction().maximum() * 100.0D,
                summary.prediction().threshold() * 100.0D
        ));
        lore.add("");
        lore.add("<white>Click to watch replay");
        return item(
                dev.florium.anticheat.neural.NeuralCheckRegistry.guiMaterial(summary.detector()),
                dev.florium.anticheat.manual.ManualDetectorTag.label(target, summary.detector()) + "<white>" + playerName + " &7- "
                        + DATE_FORMAT.format(
                        Instant.ofEpochMilli(summary.capturedAt())),
                lore
        );
    }

    private static ItemStack item(
            Material material,
            String name,
            List<String> lore
    ) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(plainStyle(MessageUtils.wrapColors(name)));
        List<Component> components = new ArrayList<>(lore.size());
        for (String line : lore) {
            components.add(plainStyle(MessageUtils.wrapColors(line)));
        }
        meta.lore(components);
        item.setItemMeta(meta);
        return item;
    }

    private static Component plainStyle(Component component) {
        return component.decoration(
                TextDecoration.ITALIC,
                TextDecoration.State.FALSE
        );
    }

    private static void runNextTick(Player player, Runnable action) {
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        PlatformScheduler.runEntity(plugin, player, action);
    }
}
