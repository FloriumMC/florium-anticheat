package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.neural.NeuralCheckRegistry.Definition;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient.ModelMenuItem;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class ModelsCommand extends Command {
    public ModelsCommand() { super("models"); }

    @Override
    public String getDescription() { return "Select a model for each neural check"; }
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
        if (sender instanceof Player player) {
            player.openInventory(new Menu(player, NeuralCheckRegistry.all(), null, List.of(), 0, 0).getInventory());
        }
        return true;
    }

    private static final class Menu extends AbstractGui {
        private static final int PAGE_SIZE = 45;
        private final Player player;
        private final List<Definition> checks;
        private final Definition detector;
        private final List<ModelMenuItem> models;
        private final int page;
        private final int detectorPage;
        private final int lastPage;
        private boolean loading;

        Menu(Player player, List<Definition> checks, Definition detector, List<ModelMenuItem> models,
             int page, int detectorPage) {
            super(player);
            this.player = player;
            this.checks = checks;
            this.detector = detector;
            this.models = models;
            this.detectorPage = detectorPage;
            lastPage = Math.max(0, (count() - 1) / PAGE_SIZE);
            this.page = Math.clamp(page, 0, lastPage);
            String title = detector == null ? "Neural checks" : "Models for " + detector.id();
            params(54, title + " &7(" + (this.page + 1) + "/" + (lastPage + 1) + ")");
        }

        private int count() { return detector == null ? checks.size() : models.size(); }

        @Override
        public @NotNull Inventory getInventory() {
            if (inventory == null) {
                inventory = Bukkit.createInventory(this, size, title);
                createInventory(inventory);
            }
            return inventory;
        }

        @Override
        protected void createInventory(Inventory inventory) {
            if (detector != null && models.isEmpty()) {
                inventory.setItem(22, item(Material.PAPER, Component.text("No models available"), List.of()));
            }
            int from = page * PAGE_SIZE;
            for (int i = from; i < Math.min(from + PAGE_SIZE, count()); i++) {
                ItemStack entry;
                if (detector == null) {
                    Definition check = checks.get(i);
                    entry = item(NeuralCheckRegistry.guiMaterial(check.id()), Component.text(check.id()),
                            List.of(Component.text("Selected model: " + selectedModel(check), NamedTextColor.GRAY)));
                } else {
                    entry = modelItem(models.get(i), selectedModel(detector));
                }
                inventory.setItem(i - from, entry);
            }
            if (page > 0) inventory.setItem(45, navigation("Previous page"));
            if (detector != null) inventory.setItem(48, navigation("Back to checks"));
            if (page < lastPage) inventory.setItem(53, navigation("Next page"));
        }

        @Override
        public void click(InventoryClickEvent event) {
            event.setCancelled(true);
            if (loading || !player.hasPermission(FloriumAC.permission)) return;
            int slot = event.getRawSlot();
            if (slot == 45 && page > 0) {
                open(detector, models, page - 1, detectorPage);
            } else if (slot == 53 && page < lastPage) {
                open(detector, models, page + 1, detectorPage);
            } else if (slot == 48 && detector != null) {
                open(null, List.of(), detectorPage, 0);
            } else if (slot >= 0 && slot < PAGE_SIZE) {
                int index = page * PAGE_SIZE + slot;
                if (index >= count()) return;
                if (detector == null) {
                    Definition check = checks.get(index);
                    fetch(check, entries -> open(check, entries, 0, page));
                } else {
                    ModelMenuItem model = models.get(index);
                    if (model.allowed() && !isSelected(model, selectedModel(detector))) {
                        fetch(detector, entries -> select(model, entries));
                    }
                }
            }
        }

        private void select(ModelMenuItem requested, List<ModelMenuItem> entries) {
            var current = entries.stream().filter(model -> requested.id().equals(model.id()) && model.allowed()).findFirst();
            if (current.isEmpty()) {
                player.sendMessage(Component.text("This model is unavailable for this token.", NamedTextColor.RED));
                open(detector, entries, page, detectorPage);
                return;
            }
            try {
                String selection = current.get().defaultModel() ? "default" : current.get().id();
                Checks.selectModel(detector.check(), selection);
                player.sendMessage(Component.text("Selected " + current.get().id() + " for " + detector.id(), NamedTextColor.GREEN));
                open(detector, entries, page, detectorPage);
            } catch (Checks.ManagedModelException managed) {
                player.sendMessage(Component.text(managed.getMessage(), NamedTextColor.RED));
            } catch (Exception failure) {
                FloriumAC.getInstance().getLogger().log(Level.WARNING, "Cannot save model selection", failure);
                player.sendMessage(Component.text("Could not save the selected model to checks.yml.", NamedTextColor.RED));
            }
        }

        private void fetch(Definition check, Consumer<List<ModelMenuItem>> apply) {
            loading = true;
            SaasClient.modelMenu(check.id()).whenComplete((entries, failure) -> onPlayer(() -> {
                loading = false;
                if (failure != null) {
                    SaasCommandSupport.sendFailure(player, failure);
                } else {
                    apply.accept(entries);
                }
            }));
        }

        private void onPlayer(Runnable action) {
            var plugin = FloriumAC.getInstance();
            if (plugin == null || !plugin.isEnabled()) return;
            PlatformScheduler.runEntity(plugin, player, () -> {
                if (player.isOnline() && player.hasPermission(FloriumAC.permission)
                        && player.getOpenInventory().getTopInventory().getHolder() == this) action.run();
            });
        }

        private void open(Definition check, List<ModelMenuItem> entries, int page, int detectorPage) {
            player.openInventory(new Menu(player, checks, check, entries, page, detectorPage).getInventory());
        }

        private static String selectedModel(Definition detector) {
            return Checks.getInstances().get(detector.check()) instanceof NeuralCheck check
                    ? check.model() : "default";
        }

        private static ItemStack modelItem(ModelMenuItem model, String selected) {
            var lore = new ArrayList<Component>();
            if (model.lore() != null) {
                for (String line : model.lore()) {
                    if (line != null) lore.add(MessageUtils.wrapColors(line));
                }
            }

            if (!model.allowed()) lore.add(Component.text("No access.", NamedTextColor.RED));
            String name = model.name();
            Component title = MessageUtils.wrapColors((isSelected(model, selected) ? "&a✔ &r" : "").concat(name == null || name.isBlank() ? model.id() : name));
            Material material = model.allowed() ? menuMaterial(model.material()) : Material.BARRIER;
            ItemStack is = item(material, title, lore);
            ItemMeta meta = is.getItemMeta();
            meta.setEnchantmentGlintOverride(isSelected(model, selected));
            is.setItemMeta(meta);
            return is;
        }

        private static boolean isSelected(ModelMenuItem model, String selection) {
            return model.id().equals(selection) || (model.defaultModel() && "default".equals(selection));
        }

        private static Material menuMaterial(String name) {
            Material material = name == null || name.isBlank() ? null : Material.matchMaterial(name);
            return material == null || material.isLegacy() || material.isAir() || !material.isItem()
                    ? Material.PAPER : material;
        }

        private static ItemStack navigation(String name) {
            return item(Material.ARROW, Component.text(name), List.of());
        }

        private static ItemStack item(Material material, Component name, List<Component> lore) {
            var item = new ItemStack(material);
            var meta = item.getItemMeta();
            meta.displayName(name.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            meta.lore(lore.stream().map(src -> src.decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
            item.setItemMeta(meta);
            return item;
        }
    }
}
