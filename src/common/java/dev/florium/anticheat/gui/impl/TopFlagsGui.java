package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

public class TopFlagsGui extends AbstractGui {
    public TopFlagsGui(Player target) {
        super(target);
        params(54, "Top cheaters");
    }

    static final ItemStack EMPTY = new ItemStack(Material.GRAY_DYE);
    static {
        ItemMeta meta = EMPTY.getItemMeta();
        meta.displayName(MessageUtils.wrapColors("<reset><gray>Loading..."));
    }

    HashMap<Integer, PlayerProfile> map = new HashMap<>();

    @Override
    protected void createInventory(Inventory inv) {
        inv.setItem(0, EMPTY);
        PlatformScheduler.runAsync(FloriumAC.getInstance(), () -> {
            ArrayList<PlayerProfile> profiles = new ArrayList<>(Players.all());
            var scores = new HashMap<PlayerProfile, Double>();
            for (PlayerProfile profile : profiles) {
                double score = 0.0D;
                for (var check : profile.getChecks()) {
                    if (check instanceof NeuralCheck neural) {
                        long flags = profile.getCheckFlags().getOrDefault(neural.label, 0L);
                        score += neural.flagBuffer.getValue() + flags * neural.flagBufferLimit();
                    }
                }
                scores.put(profile, score);
            }
            profiles.sort(Comparator.comparingDouble((PlayerProfile profile) -> scores.get(profile)).reversed());

            int index = 0;
            for (PlayerProfile profile : profiles) {
                if (index >= inv.getSize()) break;
                ItemStack item = profile.isOnline() ? new ItemStack(Material.PLAYER_HEAD) : EMPTY.clone();
                ItemMeta meta = item.getItemMeta();
                if (profile.isOnline()) {
                    SkullMeta skull = (SkullMeta) item.getItemMeta();
                    skull.setPlayerProfile(profile.getPlayer().getPlayerProfile());
                    skull.setOwningPlayer(profile.getPlayer());
                    meta = skull;
                }
                meta.displayName(
                        MessageUtils.wrapColors("<gradient:#8EF56A:#37D67A:#00C2A8>" + profile.getPlayer().getName() + (profile.isOnline() ? " <green>⏺" : " <gray>⏺")).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
                meta.lore(List.of(MessageUtils.wrapColors(String.format(Locale.ROOT,
                        "<gray>ML buffer: %.1f", scores.get(profile)))
                        .decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE)));
                item.setItemMeta(meta);
                inv.setItem(index, item);
                map.put(index, profile);
                index++;
            }
        });
    }

    @Override
    public void click(InventoryClickEvent slot) {
        if (map.get(slot.getSlot()) instanceof PlayerProfile profile) {
            slot.setCancelled(true);
            slot.getWhoClicked().openInventory(new ACProfileGui(null, profile, true).getInventory());
        }
    }
}
