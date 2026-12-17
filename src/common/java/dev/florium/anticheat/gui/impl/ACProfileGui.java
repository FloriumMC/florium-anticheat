package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.SuppressionEffects;
import dev.florium.anticheat.compat.viaversion.ViaVersionCompat;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Locale;

public class ACProfileGui extends AbstractGui {
    static Material[] STATES = new Material[]{
            Material.LIME_STAINED_GLASS_PANE, Material.GREEN_STAINED_GLASS_PANE,
            Material.YELLOW_STAINED_GLASS_PANE, Material.ORANGE_STAINED_GLASS_PANE,
            Material.RED_STAINED_GLASS_PANE
    };

    boolean openedFromList = false;

    public ACProfileGui(Player target, PlayerProfile profile, boolean openedFromList) {
        super(target);
        this.profile = profile;
        this.openedFromList = openedFromList;
        params(27, "Profile " + profile.getPlayer().getName());
    }

    @Override
    public void click(InventoryClickEvent slot) {
        if (slot.getRawSlot() == 22 && slot.getWhoClicked() instanceof Player viewer) {
            PassiveProfileGui.openLocal(viewer, profile.getPlayer().getName());
        }
        if (slot.getSlot() == 0 && slot.getWhoClicked() instanceof Player plr) {
            plr.openInventory(new TopFlagsGui(plr).getInventory());
        }
        slot.setCancelled(true);
    }

    @Override
    protected void createInventory(Inventory inv) {
        var neural = profile.getNeural().snapshot();
        var history = neural.activeHistory();
        double avg = neural.activeAverage();
        if (openedFromList) {
            ItemStack item = new ItemStack(Material.ARROW);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(MessageUtils.wrapColors("<gray>Back to list").decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            ArrayList<Component> lore = new ArrayList<>();
            meta.lore(lore);
            item.setItemMeta(meta);
            inv.setItem(0, item);
        }
        {
            ItemStack item = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) item.getItemMeta();
            meta.setPlayerProfile(profile.getPlayer().getPlayerProfile());
            meta.setOwningPlayer(profile.getPlayer());

            meta.displayName(
                    MessageUtils.wrapColors("<gradient:#8EF56A:#37D67A:#00C2A8>" + profile.getPlayer().getName() + (profile.isOnline() ? " <green>⏺" : " <gray>⏺")).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            ArrayList<Component> lore = new ArrayList<>();
            lore.add(MessageUtils.wrapColors("<reset><gray>Model probability: "
                    + (history.isEmpty() ? "<yellow>no data" : String.format(Locale.ROOT, "&r&%s%.2f%%", MessageUtils.probabilityColor(neural.activeLatest()).asHexString(), neural.activeLatest() * 100)))
                    .decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            lore.add(MessageUtils.wrapColors("<reset><gray>Average model probability: "
                    + (history.isEmpty() ? "<yellow>no data" : String.format(Locale.ROOT, "&r&%s%.2f%%", MessageUtils.probabilityColor(avg).asHexString(), avg * 100)))
                    .decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            lore.add(MessageUtils.wrapColors(String.format("<gray>Damage multiplier (outbound): <white>%.1f", SuppressionEffects.multiplier(profile, System.currentTimeMillis(), true))).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            lore.add(MessageUtils.wrapColors(String.format("<gray>Damage multiplier (inbound): <white>%.1f", SuppressionEffects.multiplier(profile, System.currentTimeMillis(), false))).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            lore.add(MessageUtils.wrapColors("<reset><gray>Ping: <white>~" + MathUtil.average(profile.getPing())).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            lore.add(MessageUtils.wrapColors("<reset><gray>Brand: <white>" + profile.getPlayer().getClientBrandName()).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));

            if (ViaVersionCompat.installed) {
                lore.add(MessageUtils.wrapColors("<reset><gray>Version: <white>" + profile.lastKnownVersion).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            }

            meta.lore(lore);
            item.setItemMeta(meta);
            inv.setItem(4, item);
        }

        {
            ItemStack item = new ItemStack(Material.PAPER);
            ItemMeta meta = item.getItemMeta();

            meta.displayName(MessageUtils.wrapColors("Checks / flags").decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            ArrayList<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            Checks.getInstances().values().stream()
                    .sorted(java.util.Comparator.comparing(check -> check.name))
                    .forEach(check -> {
                        long flags = profile.getCheckFlags().getOrDefault(check.label, 0L);
                        lore.add(MessageUtils.wrapColors("<gray>" + check.name + ": <white>" + flags)
                                .decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
                    });
            meta.lore(lore);

            item.setItemMeta(meta);
            inv.setItem(11, item);
        }

        {
            ItemStack item = new ItemStack(Material.BOOK);
            ItemMeta meta = item.getItemMeta();

            meta.displayName(MessageUtils.wrapColors("Model probability history (" + history.size() + "/20)").decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            ArrayList<Component> lore = new ArrayList<>();
            lore.add(Component.empty());
            for (double probability : history.reversed()) {
                lore.add(MessageUtils.wrapColors(String.format(Locale.ROOT, "&r&%s%.2f%%", MessageUtils.probabilityColor(probability).asHexString(), probability * 100)).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            }
            meta.lore(lore);

            item.setItemMeta(meta);
            inv.setItem(13, item);
        }
        {
            ItemStack item = new ItemStack(Material.POPPED_CHORUS_FRUIT);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(MessageUtils.wrapColors("Model probabilities").decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            ArrayList<Component> lore = new ArrayList<>();
            neural.models().forEach((model, modelHistory) -> {
                String values = modelHistory.reversed().stream().limit(15).map(value -> String.format(Locale.ROOT, "&%s%.2f%%", MessageUtils.probabilityColor(value).asHexString(), value * 100))
                        .collect(java.util.stream.Collectors.joining("<gray>,</gray> ", "<white>[</white>", "<white>]</white>"));
                lore.add(MessageUtils.wrapColors("<gray>" + model + ": <white>" + values).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            });
            meta.lore(lore); item.setItemMeta(meta); inv.setItem(15, item);
        }
        var archive = new ItemStack(Material.CHEST);
        var meta = archive.getItemMeta();
        meta.displayName(MessageUtils.wrapColors("&bModel Windows").decoration(TextDecoration.ITALIC, false));
        meta.lore(java.util.List.of(MessageUtils.wrapColors("&7Browse archived ML windows")
                .decoration(TextDecoration.ITALIC, false)));
        archive.setItemMeta(meta);
        inv.setItem(22, archive);
    }
}
