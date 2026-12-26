package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.api.neural.CrystalCapture;
import static dev.florium.anticheat.utils.MessageUtils.probabilityColor;
import static dev.florium.anticheat.utils.MessageUtils.wrapColors;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.api.neural.PassiveProfile;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.gui.AbstractGui;
import dev.florium.anticheat.manual.ManualReplayService;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.neural.PassiveProfileArchive;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.saas.SaasClient;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

public final class PassiveProfileGui extends AbstractGui {
    private static final String MANUAL_PERMISSION = "florium.manual";
    private static final int SUBMIT_LEGIT = 20;
    private static final int DATASET_INFO = 22;
    private static final int SUBMIT_CHEAT = 24;
    private enum Mode {
        LOCAL, PROFILE, MANUAL, MANUAL_LOCAL;

        boolean manual() {
            return this == MANUAL || this == MANUAL_LOCAL;
        }

        boolean labelable() {
            return this == PROFILE || manual();
        }
    }

    private final PassiveProfile.Page page;
    private final Mode mode;
    private boolean processing;
    private Boolean currentLabel;

    private PassiveProfileGui(PassiveProfile.Page page, Mode mode) {
        super(null);
        this.page = page;
        this.mode = mode;
        this.currentLabel = page.entry() == null ? null : page.entry().cheatLabel();
        params(page.entry() == null ? 54 : 27, "%prefix% &7- " + switch (mode) {
            case LOCAL -> "&eLocal Profile";
            case PROFILE -> "&bSaaS Profile";
            case MANUAL, MANUAL_LOCAL -> "&dDataset Review";
        });
    }

    public static void openProfile(Player viewer, String name) {
        if (!canView(viewer, Mode.LOCAL)) return;
        try {
            PassiveProfile.nameKey(name);
        } catch (IllegalArgumentException invalid) {
            error(viewer, invalid);
            return;
        }
        var live = Players.getProfileByName(name);
        if (live != null) {
            openLocalProfile(viewer, name);
            return;
        }
        lookup(name, Mode.LOCAL, 0, true).whenComplete(onViewer(viewer, (page, failure) -> {
            if (!canView(viewer, Mode.LOCAL)) return;
            if (failure == null && page.summary() != null) {
                viewer.openInventory(new PassiveProfileGui(page, Mode.LOCAL).getInventory());
            } else {
                open(viewer, name, Mode.PROFILE, 0);
            }
        }));
    }

    public static void openManual(Player viewer, String name) {
        if (!canView(viewer, Mode.MANUAL)) return;
        try {
            PassiveProfile.nameKey(name);
        } catch (IllegalArgumentException invalid) {
            error(viewer, invalid);
            return;
        }
        lookup(name, Mode.LOCAL, 0, true).whenComplete(onViewer(viewer, (local, failure) -> {
            if (!canView(viewer, Mode.MANUAL)) return;
            if (failure == null && local.summary() != null && local.total() > 0) {
                viewer.openInventory(new PassiveProfileGui(local, Mode.MANUAL_LOCAL).getInventory());
            } else {
                open(viewer, name, Mode.MANUAL, 0);
            }
        }));
    }

    public static void openLocal(Player viewer, String name) {
        open(viewer, name, Mode.LOCAL, 0);
    }

    private static void openLocalProfile(Player viewer, String name) {
        var live = Players.getProfileByName(name);
        if (live != null) {
            viewer.openInventory(new ACProfileGui(null, live, false).getInventory());
        } else {
            openLocal(viewer, name);
        }
    }

    private static void open(Player viewer, String name, Mode mode, int index) {
        if (!canView(viewer, mode)) return;
        try {
            PassiveProfile.nameKey(name);
        } catch (IllegalArgumentException invalid) {
            error(viewer, invalid);
            return;
        }
        lookup(name, mode, index, true).whenComplete(onViewer(viewer, (page, failure) -> {
            if (!canView(viewer, mode)) return;
            if (mode == Mode.PROFILE && index == 0 && (failure != null || page.summary() == null)) {
                openLocalProfile(viewer, name);
            } else if (failure != null) {
                error(viewer, failure);
            } else if (page.summary() == null) {
                viewer.sendMessage(wrapColors("&eNo archived profile found for &f" + name + "&e."));
            } else {
                viewer.openInventory(new PassiveProfileGui(page, mode).getInventory());
            }
        }));
    }

    private static CompletableFuture<PassiveProfile.Page> lookup(String name, Mode mode, int index, boolean reports) {
        return switch (mode) {
            case LOCAL, MANUAL_LOCAL -> PassiveProfileArchive.lookup(name, index, reports);
            case PROFILE -> SaasClient.getOwnPassiveProfile(name, index, reports);
            case MANUAL -> SaasClient.getPassiveProfile(name, index, reports);
        };
    }

    @Override
    protected boolean populateSynchronously() {
        return true;
    }

    @Override
    protected void createInventory(Inventory inventory) {
        var entry = page.entry();
        if (entry == null) {
            createReportList(inventory);
            return;
        }
        var summary = entry.summary();
        var overview = new ArrayList<String>();
        overview.add("&7Archived windows &8» &f" + page.total());
        var card = PassiveProfile.Card.from(entry);
        var histories = new ArrayList<Component>();
        var scores = displayScores(card);
        if (scores.isEmpty()) histories.add(wrapColors("&7Нет доступных оценок модели"));
        else {
            histories.add(wrapColors("&7Newest scores first"));
            for (int i = scores.size() - 1; i >= 0; i--) {
                histories.add(scoreRow(score(scores.get(i)), card.modelIdAt(i)));
            }
        }
        put(inventory, 4, Material.PLAYER_HEAD, "&a" + summary.playerName(), overview);
        putComponents(inventory, 11, Material.BOOK, "&bModel History", histories);
        if (mode == Mode.PROFILE) {
            put(inventory, 22, Material.CHEST, "&eLocal Profile", List.of("&7Open the profile stored on this server"));
        }
        if (!mode.labelable()) {
            put(inventory, 15, Material.WRITABLE_BOOK, "&6Shared Dataset", List.of(
                    "&7To submit a window, open &f/" + FloriumAC.command + " manual player " + summary.playerName(),
                    "&7Requires a trusted SaaS token and &f" + MANUAL_PERMISSION));
        }
        var window = entry.window();
        var details = new ArrayList<String>();
        details.add("&7Schema &8» &f" + window.featureSchema());
        details.add("&7Frames &8» &f" + window.frames());
        put(inventory, 13, Material.PAPER, "&b" + window.detector().toUpperCase(Locale.ROOT)
                + " Window &8(&f" + (page.index() + 1) + "&7/&f" + page.total() + "&8)", details);
        if (entry.report() != null && entry.report().replay() != null) {
            put(inventory, 14, Material.ENDER_EYE, "&bWatch Replay", List.of("&7Play this combat report again"));
        }
        if (mode.labelable() && window.frames() > 0) {
            put(inventory, 15, Material.COMPASS, "&bRun ML Inference",
                    List.of("&7Show the current model's score in chat"));
            showLabelControls(inventory);
        }
        if (mode.labelable() && window.frames() == 0) {
            put(inventory, DATASET_INFO, Material.BARRIER, "&cNo training data", List.of(
                    "&7This report has no captured feature window.",
                    "&7Replay and model history cannot be submitted as a dataset.",
                    "&7Record a new window to submit training data."));
        }
        put(inventory, 18, Material.ARROW, "&eBack to Reports", List.of());
    }

    private void showLabelControls(Inventory inventory) {
        showLabelButton(inventory, SUBMIT_LEGIT, false);
        showLabelButton(inventory, SUBMIT_CHEAT, true);
        put(inventory, DATASET_INFO, Material.WRITTEN_BOOK, "&6Shared Dataset",
                List.of("&7Метка: " + labelText(currentLabel)));
    }

    private void showLabelButton(Inventory inventory, int slot, boolean cheat) {
        String label = labelText(cheat);
        boolean selected = Boolean.valueOf(cheat).equals(currentLabel);
        String title = selected ? label + " &7(текущая)"
                : currentLabel == null ? "&fРазметить как " + label : "&fСменить метку на " + label;
        put(inventory, slot, cheat ? Material.RED_CONCRETE : Material.LIME_CONCRETE, title,
                selected ? List.of() : List.of("&eНажмите, чтобы сохранить метку"));
    }

    private static List<Double> displayScores(PassiveProfile.Card card) {
        var scores = card.probabilities();
        if (scores == null || scores.stream().anyMatch(value -> value == null
                || !Double.isFinite(value) || value < 0 || value > 1)) return List.of();
        return scores;
    }

    record ReportPanel(Material material, String title, List<Component> lore) { }

    static ReportPanel reportPanel(PassiveProfile.Card card, boolean manual) {
        var scores = displayScores(card);
        var lore = new ArrayList<Component>();
        lore.add(Component.empty());
        lore.add(Component.text("Детектор: ", NamedTextColor.GRAY)
                .append(Component.text(card.detector() == null || card.detector().isBlank()
                        ? "неизвестно" : card.detector(), NamedTextColor.WHITE)));
        Material panel = Material.GRAY_STAINED_GLASS_PANE;
        String title = "&fБез оценки модели";
        if (!scores.isEmpty()) {
            lore.add(wrapColors("&7Вер.     &8| &7Модель"));
            lore.add(wrapColors("&8&m------------------------"));
            for (int j = 0; j < scores.size(); j++) {
                lore.add(scoreRow(decimalScore(scores.get(j)), card.modelIdAt(j)));
            }
            lore.add(wrapColors("&8&m------------------------"));
            double average = MathUtil.average(scores);
            title = "&fAVG: " + decimalScore(average);
            panel = average < 0.25 ? Material.LIME_STAINED_GLASS_PANE
                    : average < 0.50 ? Material.YELLOW_STAINED_GLASS_PANE
                    : average < 0.75 ? Material.ORANGE_STAINED_GLASS_PANE
                    : Material.RED_STAINED_GLASS_PANE;
        }
        lore.add(wrapColors("&7Метка: " + labelText(card.cheatLabel())));
        if (card.attacks() > 0) lore.add(wrapColors("&7Атак: &f" + card.attacks()));
        lore.add(wrapColors(!manual && card.hasReplay()
                ? "&eНажмите для просмотра повтора" : "&eНажмите для подробностей"));
        return new ReportPanel(panel, title, lore);
    }

    private void createReportList(Inventory inventory) {
        for (int slot = 0; slot < page.cards().size(); slot++) {
            var panel = reportPanel(page.cards().get(slot), mode.manual());
            putComponents(inventory, slot, panel.material(), panel.title(), panel.lore());
        }
        put(inventory, 49, Material.PLAYER_HEAD, "&a" + page.summary().playerName(),
                List.of("&7Archived reports and windows &8» &f" + page.total()));
        if (page.index() > 0) put(inventory, 45, Material.ARROW, "&eNewer Reports", List.of());
        if (page.index() + page.cards().size() < page.total()) {
            put(inventory, 53, Material.ARROW, "&eOlder Reports", List.of());
        }
        if (mode == Mode.PROFILE) {
            put(inventory, 47, Material.CHEST, "&eLocal Profile", List.of("&7Open the profile stored on this server"));
        }
        if (!mode.manual()) {
            put(inventory, 51, Material.WRITABLE_BOOK, "&6Shared Dataset", List.of(
                    "&7Review windows in &f/" + FloriumAC.command + " manual player " + page.summary().playerName()));
        }
    }

    @Override
    public void click(InventoryClickEvent event) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player viewer) || !canView(viewer, mode)) return;
        String name = page.summary().playerName();
        int slot = event.getRawSlot();
        var entry = page.entry();
        if (processing) return;
        if (entry == null) {
            if (slot >= 0 && slot < page.cards().size()) openReport(viewer, name, slot);
            if (slot == 45 && page.index() > 0) open(viewer, name, mode, Math.max(0, page.index() - PassiveProfile.REPORTS_PER_PAGE));
            if (slot == 53 && page.index() + page.cards().size() < page.total()) {
                open(viewer, name, mode, page.index() + PassiveProfile.REPORTS_PER_PAGE);
            }
            if (slot == 47 && mode == Mode.PROFILE) openLocalProfile(viewer, name);
            return;
        }
        if (slot == 22 && mode == Mode.PROFILE) openLocalProfile(viewer, name);
        if (slot == 18) open(viewer, name, mode, page.index() / PassiveProfile.REPORTS_PER_PAGE * PassiveProfile.REPORTS_PER_PAGE);
        if (slot == 14 && entry.report() != null && entry.report().replay() != null) {
            watch(viewer, entry, this);
            return;
        }
        if (!mode.labelable() || entry.window().frames() == 0) return;
        if (slot == 15) {
            try {
                var window = entry.window();
                processing = true;
                inferArchivedWindow(window).whenComplete(onViewer(viewer, (result, failure) -> {
                    processing = false;
                    if (!canView(viewer, mode)) return;
                    if (failure != null) error(viewer, failure);
                    else showResult(viewer, window.detector(), result);
                }));
            } catch (IllegalArgumentException invalid) {
                processing = false;
                error(viewer, invalid);
            }
        } else if (slot == SUBMIT_LEGIT || slot == SUBMIT_CHEAT) {
            boolean cheat = slot == SUBMIT_CHEAT;
            if (Boolean.valueOf(cheat).equals(currentLabel)) return;
            String label = cheat ? "&cCHEAT" : "&aLEGIT";
            processing = true;
            viewer.sendMessage(wrapColors("&7Submitting this window to the shared SaaS dataset as " + label + "&7..."));
            SaasClient.labelPassiveWindow(entry, cheat, SaasClient.DatasetActor.of(viewer))
                    .thenCompose(result -> result.has("pendingReview") && result.get("pendingReview").getAsBoolean()
                            ? CompletableFuture.completedFuture(true)
                            : PassiveProfileArchive.rememberLabel(entry, cheat).thenApply(ignored -> false))
                    .whenComplete(onViewer(viewer, (pending, failure) -> {
                        processing = false;
                        if (!canView(viewer, mode)) return;
                        if (failure != null) error(viewer, failure);
                        else if (pending) viewer.sendMessage(wrapColors("&e" + label + " &esent for review"));
                        else {
                            currentLabel = cheat;
                            showLabelControls(inventory);
                            viewer.sendMessage(wrapColors("&aМетка сохранена: " + label));
                        }
                    }));
        }
    }

    private static CompletableFuture<SaasClient.InferenceResponse> inferArchivedWindow(PassiveProfile.Window window) {
        var detector = NeuralCheckRegistry.require(window.detector());
        String model = Checks.getInstances().get(detector.check()) instanceof NeuralCheck check
                ? check.model() : "default";
        if (window.named()) {
            return SaasClient.inferNeural(new NeuralWindow(window.detector(), window.fields()), model, null, false);
        }
        var schema = switch (detector.id()) {
            case "aim" -> AimCapture.readSchema(window.featureSchema());
            case "xray" -> XrayCapture.ROUTE;
            case "crystal" -> CrystalCapture.OMNI.version().equals(window.featureSchema())
                    ? CrystalCapture.OMNI : CrystalCapture.TICK;
            default -> detector.schema();
        };
        if (schema == null || !schema.version().equals(window.featureSchema())) {
            throw new IllegalArgumentException("This window uses an unsupported feature schema.");
        }
        return SaasClient.inferNeural(NeuralWindow.archived(schema, window.channels()), model, null, false);
    }

    private void openReport(Player viewer, String name, int slot) {
        var selected = page.cards().get(slot);
        processing = true;
        lookup(name, mode, page.index() + slot, false).whenComplete(onViewer(viewer, (detail, failure) -> {
            processing = false;
            if (!canView(viewer, mode) || FloriumAC.inventoryTop(viewer).getHolder() != this) return;
            if (failure != null) {
                error(viewer, failure);
                return;
            }
            var entry = detail.entry();
            if (entry == null || !selected.id().equals(entry.window().id())
                    || !java.util.Objects.equals(selected.sourceServer(), entry.sourceServer())) {
                viewer.sendMessage(wrapColors("&eThe archive changed. Reloading the report list."));
                open(viewer, name, mode, page.index());
                return;
            }
            var details = new PassiveProfileGui(detail, mode);
            if (mode.manual() || entry.report() == null || entry.report().replay() == null) {
                viewer.openInventory(details.getInventory());
            } else {
                watch(viewer, entry, details);
            }
        }));
    }

    private void watch(Player viewer, PassiveProfile.Entry entry, PassiveProfileGui details) {
        processing = true;
        CompletableFuture.supplyAsync(() -> PassiveProfileArchive.decodeReplay(entry))
                .whenComplete(onViewer(viewer, (replay, failure) -> {
                    processing = false;
                    if (!canView(viewer, mode) || FloriumAC.inventoryTop(viewer).getHolder() != this) return;
                    Runnable showDetails = () -> {
                        if (viewer.isOnline() && canView(viewer, mode)) viewer.openInventory(details.getInventory());
                    };
                    if (failure != null) {
                        error(viewer, failure);
                        showDetails.run();
                        return;
                    }
                    viewer.closeInventory();
                    ManualReplayService.start(viewer, replay, showDetails, () -> {
                        if (viewer.isOnline()) viewer.sendMessage(wrapColors("&cCould not start this replay."));
                        showDetails.run();
                    });
                }));
    }

    private static void showResult(Player viewer, String detector, SaasClient.InferenceResponse result) {
        if (!result.ready()) {
            viewer.sendMessage(wrapColors("&b" + detector + " &8» &eModel is not ready."));
            return;
        }
        viewer.sendMessage(wrapColors("&b" + detector + " &8» &7Probability " + score(result.probability())
                + " &8· &7Threshold &f" + percent(result.threshold())));
    }

    private static String percent(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value * 100);
    }

    private static String labelText(Boolean cheat) {
        return cheat == null ? "&7Не размечено" : cheat ? "&cCHEAT" : "&aLEGIT";
    }

    private static String decimalScore(double value) {
        return "&" + probabilityColor(value).asHexString() + String.format(Locale.ROOT, "%.4f", value);
    }

    private static String score(double value) {
        return "&" + probabilityColor(value).asHexString() + percent(value);
    }

    private static Component scoreRow(String score, String modelId) {
        return wrapColors(score + " &8| ").append(Component.text(
                modelId == null ? "неизвестно" : modelId, NamedTextColor.GRAY));
    }

    private static void error(Player viewer, Throwable failure) {
        viewer.sendMessage(wrapColors("&cProfile Archive &8» &7")
                .append(Component.text(SaasClient.readableMessage(failure))));
    }

    private static boolean canView(Player viewer, Mode mode) {
        return viewer.hasPermission(mode.manual() ? MANUAL_PERMISSION : FloriumAC.permissionStaff);
    }

    private static <T> BiConsumer<T, Throwable> onViewer(Player viewer, BiConsumer<T, Throwable> action) {
        return (result, failure) -> {
            var plugin = FloriumAC.getInstance();
            if (plugin != null && plugin.isEnabled()) {
                PlatformScheduler.runEntity(plugin, viewer, () -> {
                    if (viewer.isOnline()) action.accept(result, failure);
                });
            }
        };
    }

    private static void put(Inventory inventory, int slot, Material material, String title, List<String> lore) {
        putComponents(inventory, slot, material, title, lore.stream().map(line -> wrapColors(line)).toList());
    }

    private static void putComponents(Inventory inventory, int slot, Material material, String title, List<Component> lore) {
        var item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.displayName(wrapColors(title).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        item.setItemMeta(meta);
        inventory.setItem(slot, item);
    }
}
