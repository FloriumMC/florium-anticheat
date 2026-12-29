package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.gui.AbstractGui;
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

import java.util.List;

public final class RemoteManualDecisionGui extends AbstractGui {

    private final String id;
    private final int page;
    private final boolean hasReplay;
    private boolean deleteArmed;
    private boolean busy;

    public RemoteManualDecisionGui(Player player, String id, int page, boolean hasReplay, String detector) {
        super(player);
        this.id = id;
        this.page = Math.max(0, page);
        this.hasReplay = hasReplay;
        params(45, "%prefix% &7- " + dev.florium.anticheat.manual.ManualDetectorTag.label(player, detector) + " &7dataset");
    }

    @Override
    protected boolean populateSynchronously() {
        return true;
    }

    @Override
    public void click(InventoryClickEvent event) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || busy) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 20 || slot == 24) {
            busy = true;
            submit(player, slot == 24 ? "CHEAT" : "LEGIT");
        } else if (slot == 22) {
            if (!deleteArmed) {
                deleteArmed = true;
                inventory.setItem(22, button(
                        Material.BARRIER,
                        "&4CLICK AGAIN TO QUARANTINE",
                        List.of("&7This is recoverable on the SaaS disk")));
                return;
            }
            busy = true;
            submit(player, "DELETE");
        } else if (slot == 31 && hasReplay) {
            next(player, () -> {
                player.closeInventory();
                ManualReviewService.get().startRemoteReplay(
                        player, id, page);
            });
        } else if (slot == 36) {
            next(player, () -> ManualReviewService.get()
                    .resumeRemoteQueue(player, page));
        }
    }

    private void submit(Player player, String action) {
        next(player, () -> {
            ManualReviewService.get().submitRemoteDecision(
                    player, id, action, page);
        });
    }

    @Override
    protected void createInventory(Inventory inventory) {
        inventory.setItem(20, button(Material.LIME_CONCRETE,
                "&aMark LEGIT",
                List.of("&7Pending: approve as LEGIT",
                        "&7Active: replace its current label")));
        inventory.setItem(22, button(Material.BARRIER,
                "&cQuarantine dataset",
                List.of("&7Requires a second click",
                        "&7The file is kept for recovery")));
        inventory.setItem(24, button(Material.RED_CONCRETE,
                "&cMark CHEAT",
                List.of("&7Pending: approve as CHEAT",
                        "&7Active: replace its current label")));
        if (hasReplay) {
            inventory.setItem(31, button(Material.ENDER_EYE,
                    "<white>Watch again", List.of()));
        }
        inventory.setItem(36, button(Material.ARROW,
                "&7Back", List.of()));
    }

    private static ItemStack button(
            Material material, String name, List<String> lore
    ) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(style(MessageUtils.wrapColors(name)));
        meta.lore(lore.stream().map(MessageUtils::wrapColors)
                .map(RemoteManualDecisionGui::style).toList());
        item.setItemMeta(meta);
        return item;
    }

    private static Component style(Component value) {
        return value.decoration(TextDecoration.ITALIC,
                TextDecoration.State.FALSE);
    }

    private static void next(Player player, Runnable action) {
        PlatformScheduler.runEntity(FloriumAC.getInstance(), player, action);
    }
}
