package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient.ManagedModel;
import dev.florium.anticheat.saas.SaasClient.ManagedToken;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class ManageCommand extends Command {
    public ManageCommand() { super("manage"); }

    @Override
    public String getDescription() { return "Manage SaaS model access per token"; }
    @Override
    public int getMinArgs() { return 0; }
    @Override
    public int getMaxArgs() { return 0; }
    @Override
    public boolean onlyPlayerCanUse() { return true; }
    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) { return List.of(); }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        fetch(player, null, SaasClient.managedTokens(),
                tokens -> player.openInventory(new Menu(player, tokens, null, List.of(), 0, 0).getInventory()));
        return true;
    }

    private static <T> void fetch(Player player, Menu source, CompletableFuture<T> request, Consumer<T> apply) {
        request.whenComplete((data, failure) -> {
            var plugin = FloriumAC.getInstance();
            if (plugin == null || !plugin.isEnabled()) return;
            PlatformScheduler.runEntity(plugin, player, () -> {
                if (!player.isOnline() || !player.hasPermission(FloriumAC.permission)
                        || source != null && player.getOpenInventory().getTopInventory().getHolder() != source) return;
                if (source != null) source.busy = false;
                if (failure != null) SaasCommandSupport.sendFailure(player, failure);
                else apply.accept(data);
            });
        });
    }

    private static final class Menu extends AbstractGui {
        private static final int PAGE_SIZE = 45;
        private final List<ManagedToken> tokens;
        private final ManagedToken selected;
        private final List<ManagedModel> models;
        private final int tokenPage;
        private final int page;
        private final int lastPage;
        private boolean busy;

        Menu(Player player, List<ManagedToken> tokens, ManagedToken selected, List<ManagedModel> models,
             int tokenPage, int page) {
            super(player);
            this.tokens = tokens;
            this.selected = selected;
            this.models = models;
            this.tokenPage = tokenPage;
            lastPage = Math.max(0, (count() - 1) / PAGE_SIZE);
            this.page = Math.clamp(page, 0, lastPage);
            params(54, (selected == null ? "SaaS tokens" : "Model access: #" + selected.id())
                    + " &7(" + (this.page + 1) + "/" + (lastPage + 1) + ")");
        }

        private int count() { return selected == null ? tokens.size() : models.size(); }

        @Override
        protected void createInventory(Inventory inventory) {
            int from = page * PAGE_SIZE;
            for (int i = from; i < Math.min(from + PAGE_SIZE, count()); i++) {
                ItemStack item;
                if (selected == null) {
                    var token = tokens.get(i);
                    item = item(Material.NAME_TAG, token.server() + " #" + token.id(),
                            Component.text(token.trusted() ? "Trusted" : "Collector", NamedTextColor.GRAY),
                            Component.text(token.active() ? "Active" : "Expired or revoked",
                                    token.active() ? NamedTextColor.GREEN : NamedTextColor.RED));
                } else {
                    var model = models.get(i);
                    item = item(model.allowed() ? Material.LIME_DYE : Material.RED_DYE,
                            model.detector() + " / " + model.model(),
                            Component.text(model.allowed() ? "Allowed" : "Denied",
                                    model.allowed() ? NamedTextColor.GREEN : NamedTextColor.RED),
                            Component.text(model.ready() ? "Ready" : "No trained weights", NamedTextColor.GRAY),
                            Component.text(model.plan() != null ? "Minimum subscription: " + model.plan()
                                    : model.defaultModel() ? "Free model: automatic access" : "Click to change access",
                                    NamedTextColor.GRAY));
                }
                inventory.setItem(i - from, item);
            }
            if (page > 0) inventory.setItem(45, item(Material.ARROW, "Previous page"));
            if (selected != null) inventory.setItem(48, item(Material.ARROW, "Back to tokens"));
            if (page < lastPage) inventory.setItem(53, item(Material.ARROW, "Next page"));
        }

        @Override
        public void click(InventoryClickEvent event) {
            event.setCancelled(true);
            if (busy || !(event.getWhoClicked() instanceof Player player)
                    || !player.hasPermission(FloriumAC.permission)) return;
            int slot = event.getRawSlot();
            if (slot == 45 && page > 0) openPage(player, selected, models, page - 1);
            else if (slot == 53 && page < lastPage) openPage(player, selected, models, page + 1);
            else if (slot == 48 && selected != null) openPage(player, null, List.of(), tokenPage);
            else if (slot >= 0 && slot < PAGE_SIZE) {
                int index = page * PAGE_SIZE + slot;
                if (index >= count()) return;
                if (selected == null) {
                    var token = tokens.get(index);
                    busy = true;
                    fetch(player, this, SaasClient.managedModels(token.id()), entries ->
                            player.openInventory(new Menu(player, tokens, token, entries, page, 0).getInventory()));
                } else {
                    var model = models.get(index);
                    if (model.defaultModel()) return;
                    busy = true;
                    fetch(player, this, SaasClient.setModelAccess(selected.id(), model, !model.allowed()), entries ->
                            player.openInventory(new Menu(player, tokens, selected, entries, tokenPage, page).getInventory()));
                }
            }
        }

        private void openPage(Player player, ManagedToken token, List<ManagedModel> entries, int next) {
            fetch(player, this, CompletableFuture.completedFuture(entries), models ->
                    player.openInventory(new Menu(player, tokens, token, models, tokenPage, next).getInventory()));
        }

        private static ItemStack item(Material material, String name, Component... lore) {
            ItemStack item = new ItemStack(material);
            var meta = item.getItemMeta();
            meta.displayName(MessageUtils.wrapColors("<!i>".concat(name)));
            meta.lore(Arrays.stream(lore).map(src -> src.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
            item.setItemMeta(meta);
            return item;
        }
    }
}
