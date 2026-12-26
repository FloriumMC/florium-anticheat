package dev.florium.anticheat.gui.impl;

import com.destroystokyo.paper.profile.ProfileProperty;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.society.SocietyRecord;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Level;

public final class TeamGui extends AbstractGui {
    private static final int PAGE_SIZE = 45;
    private static final int PREVIOUS = 45, BACK = 47, REFRESH = 49, NEXT = 53;
    private record Route(UUID id, int page) { }

    private final Route current;
    private final List<Route> history;
    private final List<SocietyRecord> rows;
    private final int pages;
    private boolean loading;

    private TeamGui(Society.Profile subject, List<SocietyRecord> rows, int page, List<Route> history) {
        super(null);
        this.rows = rows;
        this.history = history;
        pages = Math.max(1, (rows.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        current = new Route(subject.id(), Math.clamp(page, 0, pages - 1));
        params(54, text("title", "player", subject.name()));
    }

    private static String text(String key, String... values) {
        return Translation.format("team." + key, values);
    }

    public static void open(Player viewer, String name) {
        var online = Bukkit.getPlayerExact(name);
        load(viewer, online == null ? null : online.getUniqueId(), name, 0, List.of(), null);
    }

    private static boolean allowed(Player viewer, Player subject) {
        return subject == null || viewer.canSee(subject) && Society.participating(subject);
    }

    private static boolean visible(Player viewer, Player subject, UUID id) {
        Player other = Bukkit.getPlayer(id);
        return allowed(viewer, other) && (subject == null || other == null || Society.visiblePair(subject, other));
    }

    private static void load(Player viewer, UUID id, String name, int page, List<Route> history, TeamGui previous) {
        if (!viewer.hasPermission(FloriumAC.permissionStaff)) return;
        var plugin = FloriumAC.getInstance();
        if (previous != null) previous.loading = true;
        Society.lookup(id, name).whenComplete((result, failure) -> {
            if (!plugin.isEnabled()) return;
            PlatformScheduler.runEntity(plugin, viewer, () -> {
                if (previous != null) {
                    previous.loading = false;
                    if (FloriumAC.inventoryTop(viewer).getHolder() != previous) return;
                }
                if (!viewer.isOnline() || !viewer.hasPermission(FloriumAC.permissionStaff)) return;
                if (failure != null) {
                    plugin.getLogger().log(Level.WARNING, "Could not read Society profile", failure);
                    viewer.sendMessage(MessageUtils.wrapColors(text("error")));
                    return;
                }
                var subject = result == null ? null : Bukkit.getPlayer(result.id());
                if (result == null || !allowed(viewer, subject)) {
                    viewer.sendMessage(MessageUtils.wrapColors(Translation.get("common.player-not-found")));
                    return;
                }
                var rows = result.links().stream().filter(row -> visible(viewer, subject, row.id())).toList();
                viewer.openInventory(new TeamGui(result, rows, page, history).getInventory());
            });
        });
    }

    @Override protected boolean populateSynchronously() { return true; }

    @Override protected void createInventory(Inventory inv) {
        long now = System.currentTimeMillis();
        int start = current.page() * PAGE_SIZE;
        for (int i = start; i < Math.min(start + PAGE_SIZE, rows.size()); i++) {
            inv.setItem(i - start, head(rows.get(i), now));
        }
        if (rows.isEmpty()) inv.setItem(22, menuItem(Material.PAPER, text("empty"), List.of()));
        if (current.page() > 0) inv.setItem(PREVIOUS, menuItem(Material.ARROW, text("previous"),
                List.of(text("open-page", "page", Integer.toString(current.page())))));
        if (current.page() + 1 < pages) inv.setItem(NEXT, menuItem(Material.ARROW, text("next"),
                List.of(text("open-page", "page", Integer.toString(current.page() + 2)))));
        if (!history.isEmpty()) inv.setItem(BACK, menuItem(Material.ARROW, text("back"), List.of()));
        inv.setItem(REFRESH, menuItem(Material.COMPASS,
                text("page", "page", Integer.toString(current.page() + 1), "pages", Integer.toString(pages)),
                List.of(text("total", "count", Integer.toString(rows.size())), text("refresh"))));
    }

    static int rowIndex(int page, int slot, int count) {
        if (slot < 0 || slot >= PAGE_SIZE) return -1;
        int index = page * PAGE_SIZE + slot;
        return index < count ? index : -1;
    }

    @Override public void click(InventoryClickEvent event) {
        event.setCancelled(true);
        if (loading || !(event.getWhoClicked() instanceof Player viewer)
                || !viewer.hasPermission(FloriumAC.permissionStaff)) return;
        int slot = event.getRawSlot();
        int index = rowIndex(current.page(), slot, rows.size());
        if (index >= 0) {
            var next = rows.get(index);
            var subject = Bukkit.getPlayer(current.id());
            if (!allowed(viewer, subject) || !visible(viewer, subject, next.id())) {
                load(viewer, current.id(), null, current.page(), history, this);
                return;
            }
            var stack = new ArrayList<>(history);
            if (stack.size() == 32) stack.removeFirst();
            stack.add(current);
            load(viewer, next.id(), null, 0, List.copyOf(stack), this);
        } else if (slot == BACK && !history.isEmpty()) {
            var back = history.getLast();
            load(viewer, back.id(), null, back.page(), List.copyOf(history.subList(0, history.size() - 1)), this);
        } else if (slot == REFRESH || slot == PREVIOUS && current.page() > 0
                || slot == NEXT && current.page() + 1 < pages) {
            int delta = slot == PREVIOUS ? -1 : slot == NEXT ? 1 : 0;
            load(viewer, current.id(), null, current.page() + delta, history, this);
        }
    }

    private static ItemStack head(SocietyRecord link, long now) {
        double probability = link.probability(now);
        String score = "&" + MessageUtils.probabilityColor(probability).asHexString()
                + String.format(Locale.ROOT, "%.1f%%", probability * 100);
        var item = menuItem(Material.PLAYER_HEAD, "<gradient:#8EF56A:#37D67A:#00C2A8>" + link.name(), List.of(
                text("probability", "score", score), "",
                text("nearby", "time", duration(link.nearbySeconds())),
                text("moving", "time", duration(link.movingSeconds())),
                text("transfers", "count", Long.toString(link.transfers())),
                text("assists", "count", Long.toString(link.assists())),
                text("combat", "hits", Long.toString(link.hits()), "kills", Long.toString(link.kills())),
                "", text("open")));
        var meta = (SkullMeta) item.getItemMeta();
        var skin = Bukkit.createProfile(link.id(), link.name().length() <= 16 ? link.name() : null);
        if (link.texture() != null) skin.setProperty(new ProfileProperty("textures", link.texture()));
        meta.setPlayerProfile(skin);
        item.setItemMeta(meta);
        return item;
    }

    private static String duration(long seconds) {
        if (seconds < 60) return text("seconds", "s", Long.toString(seconds));
        if (seconds < 3600) return text("minutes", "m", Long.toString(seconds / 60));
        return text("hours", "h", Long.toString(seconds / 3600), "m", Long.toString(seconds % 3600 / 60));
    }
}
