package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.manual.ManualLabel;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ManualDecisionGui extends AbstractGui {

    private static final int LEGIT_SLOT = 20;
    private static final int SKIP_SLOT = 22;
    private static final int CHEAT_SLOT = 24;
    private static final int REPLAY_SLOT = 31;
    private static final int BACK_SLOT = 36;

    private final boolean trainable;
    private final UUID replayId;
    private final int returnPage;
    private final Map<Integer, ManualLabel> decisionBySlot = new HashMap<>();
    private boolean decisionInFlight;

    public ManualDecisionGui(Player player, UUID replayId, int returnPage) {
        this(player,replayId,returnPage,"aim");
    }

    public ManualDecisionGui(Player player, UUID replayId, int returnPage, String detector) {
        this(player, replayId, returnPage, detector, true);
    }

    public ManualDecisionGui(Player player, UUID replayId, int returnPage, String detector, boolean trainable) {
        super(player);
        this.trainable = trainable;
        this.replayId = replayId;
        this.returnPage = Math.max(0, returnPage);
        params(45, "%prefix% &7- " + dev.florium.anticheat.manual.ManualDetectorTag.label(player,detector) + "decision");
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
        if (slot < 0 || slot >= size || decisionInFlight) {
            return;
        }

        ManualLabel decision = decisionBySlot.get(slot);
        if (decision != null) {
            decisionInFlight = true;
            runNextTick(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                ManualReviewService.get().submitDecision(
                        player, replayId, decision, returnPage);
            });
            return;
        }
        if (slot == REPLAY_SLOT) {
            runNextTick(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                player.closeInventory();
                ManualReviewService.get().startReplay(
                        player, replayId, returnPage);
            });
        } else if (slot == BACK_SLOT) {
            runNextTick(player, () -> ManualReviewService.get()
                    .resumeQueue(player, returnPage));
        }
    }

    @Override
    protected void createInventory(Inventory inventory) {
        decisionBySlot.put(LEGIT_SLOT, ManualLabel.LEGIT);
        decisionBySlot.put(SKIP_SLOT, ManualLabel.SKIP);
        decisionBySlot.put(CHEAT_SLOT, ManualLabel.CHEAT);

        inventory.setItem(
                LEGIT_SLOT,
                item(
                        Material.LIME_CONCRETE,
                        "&aLEGIT",
                        List.of(trainable ? "&7Add this session as legitimate data" : "&7Только локальная метка, без обучения")
                )
        );
        inventory.setItem(
                SKIP_SLOT,
                item(
                        Material.YELLOW_CONCRETE,
                        "&eSKIP",
                        List.of("&7Leave this session for later review")
                )
        );
        inventory.setItem(
                CHEAT_SLOT,
                item(
                        Material.RED_CONCRETE,
                        "&cCHEAT",
                        List.of(trainable ? "&7Add this session as cheat data" : "&7Только локальная метка, без обучения")
                )
        );
        inventory.setItem(
                REPLAY_SLOT,
                item(
                        Material.ENDER_EYE,
                        "<white>Watch again",
                        List.of("&7Replay this session one more time")
                )
        );
        inventory.setItem(
                BACK_SLOT,
                item(
                        Material.ARROW,
                        "&7Back to queue",
                        List.of("&7Return without making a decision")
                )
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
        meta.lore(lore.stream()
                .map(MessageUtils::wrapColors)
                .map(ManualDecisionGui::plainStyle)
                .toList());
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
