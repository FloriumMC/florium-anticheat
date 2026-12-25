package dev.florium.anticheat.manual;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.gui.impl.ManualDecisionGui;
import dev.florium.anticheat.gui.impl.ManualQueueGui;
import dev.florium.anticheat.gui.impl.RemoteManualBrowserGui;
import dev.florium.anticheat.gui.impl.RemoteManualDecisionGui;
import dev.florium.anticheat.gui.impl.RemoteManualQueueGui;
import dev.florium.anticheat.gui.impl.RemoteManualRootGui;
import dev.florium.anticheat.gui.impl.RemotePendingServersGui;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * Coordinates local and SaaS review queues. Decisions are reserved before the
 * menu returns, then committed or rolled back when the write completes.
 */
public final class ManualReviewService {

    private static volatile ManualReviewService instance;

    private final JavaPlugin plugin;
    private final ManualReplayRepository repository;
    private final ScheduledExecutorService ioExecutor;
    private final ManualCaptureService capture;
    private final long localRetentionMillis;
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final ReviewQueue<UUID, ManualReplaySummary> localQueue = new ReviewQueue<>(ManualReplaySummary::replayId);
    private final ReviewQueue<String, SaasClient.ReviewItem> remoteQueue = new ReviewQueue<>(item -> item.id);
    private final Map<UUID, RemoteRoute> remoteRoutes = new ConcurrentHashMap<>();
    private record RemoteLoad(long revision, CompletableFuture<List<SaasClient.ReviewItem>> request) {}
    private final Map<UUID, RemoteLoad> remoteLoads = new ConcurrentHashMap<>();
    private volatile boolean repositoryReady;
    private volatile boolean shuttingDown;

    private ManualReviewService(JavaPlugin plugin) {
        this.plugin = plugin;
        Gson gson = new GsonBuilder()
                .disableHtmlEscaping()
                .create();
        repository = new ManualReplayRepository(
                plugin.getDataFolder().toPath(),
                gson
        );
        long localRetentionDays = Math.max(
                1L,
                plugin.getConfig().getLong(
                        "manual.local-retention-days",
                        2L
                )
        );
        localRetentionMillis = TimeUnit.DAYS.toMillis(
                localRetentionDays);
        ioExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "Florium-Manual-Replay-IO"
            );
            thread.setDaemon(true);
            return thread;
        });

        capture = new ManualCaptureService(
                plugin,
                this::savePending,
                pendingCount::get
        );
        // Reading/decompressing the existing queue must not freeze plugin startup.
        ioExecutor.execute(() -> {
            try {
                repository.initialize();
                pendingCount.set(repository.pendingCount());
                if (shuttingDown) return;
                repositoryReady = true;
                PlatformScheduler.runGlobal(plugin, () -> { if (!shuttingDown) capture.start(); });
                ioExecutor.scheduleWithFixedDelay(this::deleteExpiredReplays, 0L, 10L, TimeUnit.MINUTES);
            } catch (IOException | RuntimeException exception) {
                if (!shuttingDown) plugin.getLogger().log(Level.SEVERE,
                        "Manual replay storage could not be initialized", exception);
            }
        });
    }

    public static synchronized void initialize(JavaPlugin plugin) {
        if (instance != null) {
            instance.shutdownInternal();
        }
        instance = new ManualReviewService(plugin);
    }

    public static ManualReviewService get() {
        ManualReviewService service = instance;
        if (service == null) {
            throw new IllegalStateException(
                    "Manual review service is not initialized");
        }
        return service;
    }

    public static void captureDetectorReplay(ManualReplay replay) {
        ManualReviewService service = instance;
        if (service != null && !service.shuttingDown && service.repositoryReady && service.pendingCount.get()<200)
            service.savePending(replay);
    }

    public static long captureAttack(
            PlayerProfile attacker,
            Entity target
    ) {
        ManualReviewService service = instance;
        return service == null ? 0 : service.capture.recordAttack(attacker, target);
    }

    public static boolean isCapturingCombat() {
        ManualReviewService service = instance;
        return service != null && service.capture.isAccepting();
    }

    public static void captureSwing(Player player) {
        ManualReviewService service = instance;
        if (service != null) {
            service.capture.recordSwing(player);
        }
    }

    public static void captureHit(Player attacker, Entity target, boolean critical) {
        ManualReviewService service = instance;
        if (service != null) {
            service.capture.recordHit(attacker, target, critical);
        }
    }

    public static void captureModelSample(
            UUID playerId,
            List<List<Double>> sample, long replayAttackId
    ) {
        ManualReviewService service = instance;
        if (service != null) {
            service.capture.addModelSample(playerId, sample, replayAttackId);
        }
    }

    public static void capturePrediction(
            UUID playerId,
            String modelId,
            double probability,
            double threshold, long replayAttackId
    ) {
        ManualReviewService service = instance;
        if (service != null) {
            service.capture.recordPrediction(
                    playerId, modelId,
                    probability,
                    threshold, replayAttackId
            );
        }
    }

    public static void captureFlag(
            Player player, double probability, double threshold
    ) {
        ManualReviewService service = instance;
        if (service != null) {
            service.capture.recordFlag(player, probability, threshold);
        }
    }

    public static void handleBoundary(Player player) {
        if (player == null) {
            return;
        }
        AimMLCheck.handleBoundary(player.getUniqueId());
        ManualReviewService service = instance;
        if (service != null) {
            UUID playerId = player.getUniqueId();
            service.capture.boundary(playerId);
            ManualReplayService.stop(playerId, false);
        }
    }

    public static void forgetViewer(UUID id) {
        var service = instance;
        if (service == null) return;
        service.localQueue.forget(id);
        service.remoteQueue.forget(id);
        service.remoteRoutes.remove(id);
        service.remoteLoads.remove(id);
    }

    public static synchronized void shutdown() {
        ManualReviewService service = instance;
        instance = null;
        if (service != null) {
            service.shutdownInternal();
        }
    }

    public void openQueue(Player player, int page) {
        if (!canUse(player)) {
            return;
        }
        if (!repositoryReady) {
            player.sendMessage(MessageUtils.wrapColors(
                    "&cЛокальное хранилище manual replay недоступно."));
            return;
        }
        player.sendMessage(MessageUtils.wrapColors(
                "&7Загрузка локальной очереди записей..."));
        long revision = localQueue.revision();
        CompletableFuture
                .supplyAsync(this::loadSummaries, ioExecutor)
                .whenComplete((summaries, throwable) ->
                        runMain(player, () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (throwable != null) {
                                sendFailure(
                                        player,
                                        "Не удалось прочитать очередь",
                                        throwable
                                );
                                return;
                            }
                            if (!canUse(player)) return;
                            var rows = localQueue.load(player.getUniqueId(), revision, summaries);
                            ManualQueueGui gui = new ManualQueueGui(player, rows, page);
                            player.openInventory(gui.getInventory());
                        }));
    }

    public void startReplay(
            Player player,
            UUID replayId,
            int returnPage
    ) {
        if (!canUse(player) || replayId == null) {
            return;
        }
        CompletableFuture
                .supplyAsync(() -> loadReplay(replayId), ioExecutor)
                .whenComplete((loaded, throwable) ->
                        runMain(player, () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (throwable != null) {
                                sendFailure(
                                        player,
                                        "Не удалось загрузить replay",
                                        throwable
                                );
                                openQueue(player, returnPage);
                                return;
                            }
                            if (loaded.isEmpty()) {
                                player.sendMessage(MessageUtils.wrapColors(
                                        "&eЭта запись уже обработана "
                                                + "или повреждена."));
                                openQueue(player, returnPage);
                                return;
                            }
                            ManualReplayService.start(
                                    player,
                                    loaded.get(),
                                    () -> {
                                        if (!player.isOnline()
                                                || shuttingDown) {
                                            return;
                                        }
                                        ManualDecisionGui gui =
                                                new ManualDecisionGui(
                                                        player,
                                                        replayId,
                                                        returnPage, loaded.get().detector()
                                                );
                                        player.openInventory(
                                                gui.getInventory());
                                    },
                                    () -> {
                                        if (!player.isOnline() || shuttingDown) {
                                            return;
                                        }
                                        player.sendMessage(MessageUtils.wrapColors(
                                                "&cНе удалось запустить повтор."));
                                        ManualDecisionGui gui =
                                                new ManualDecisionGui(
                                                        player,
                                                        replayId,
                                                        returnPage, loaded.get().detector()
                                                );
                                        player.openInventory(
                                                gui.getInventory());
                                    }
                            );
                        }));
    }

    public void openRemoteRoot(Player player) {
        if (!canUse(player)) return;
        remoteRoutes.remove(player.getUniqueId());
        openRemoteMenu(player, new RemoteManualRootGui(player));
    }

    public void openPendingServers(Player player, int page) {
        if (!canUse(player)) return;
        openRemoteMenu(player, new RemotePendingServersGui(player, page));
    }

    public void openRemoteQueue(
            Player player, String state, String serverName, int page
    ) {
        if (!canUse(player)) return;
        remoteRoutes.put(player.getUniqueId(),
                new RemoteRoute(state, serverName));
        openRemoteMenu(player, new RemoteManualQueueGui(player, state, serverName, page));
    }

    public void openRemoteQueue(Player player, int page) {
        RemoteRoute route = remoteRoutes.get(player.getUniqueId());
        if (route == null) {
            openRemoteRoot(player);
        } else {
            openRemoteQueue(player, route.state, route.serverName, page);
        }
    }

    public void openRemoteParent(Player player) {
        RemoteRoute route = remoteRoutes.get(player.getUniqueId());
        if (route != null && "PENDING".equalsIgnoreCase(route.state)) {
            openPendingServers(player, 0);
        } else {
            openRemoteRoot(player);
        }
    }

    private void openRemoteMenu(Player player, RemoteManualBrowserGui gui) {
        gui.showLoading();
        player.openInventory(gui.getInventory());
        loadRemoteItems(player, gui);
    }

    private void loadRemoteItems(Player player, RemoteManualBrowserGui gui) {
        if (!canUse(player) || !gui.getInventory().getViewers().contains(player)) return;
        UUID playerId = player.getUniqueId();
        var load = remoteLoads.compute(playerId, (id, current) -> {
            if (current != null && !current.request.isDone()) return current;
            long revision = remoteQueue.revision();
            try {
                return new RemoteLoad(revision, SaasClient.getReviewItems());
            } catch (RuntimeException failure) {
                return new RemoteLoad(revision, CompletableFuture.failedFuture(failure));
            }
        });
        load.request.whenComplete((items, throwable) -> {
            remoteLoads.remove(playerId, load);
            runMain(player, () -> {
                if (!player.isOnline() || !player.hasPermission("florium.manual")
                        || !gui.getInventory().getViewers().contains(player)) return;
                if (throwable == null) {
                    gui.showItems(remoteQueue.load(playerId, load.revision, items));
                } else {
                    gui.showLoadError(() -> {
                        gui.showLoading();
                        loadRemoteItems(player, gui);
                    });
                    sendFailure(player, "Could not load SaaS review queue", throwable);
                }
            });
        });
    }

    public void removeServerDatasets(
            Player player, String serverName, boolean confirm
    ) {
        if (!canUse(player) || serverName == null || serverName.isBlank()) return;
        SaasClient.removeDatasetServer(serverName, confirm, SaasClient.DatasetActor.of(player))
                .whenComplete((result, throwable) -> runMain(player, () -> {
                    if (!player.isOnline()) return;
                    if (throwable != null) {
                        sendFailure(player, "Could not remove server datasets", throwable);
                        return;
                    }
                    player.sendMessage(MessageUtils.wrapColors(
                            (confirm ? "&aQuarantined: &f" : "&eFound: &f")
                                    + result.affected + " &7datasets for server &f"
                                    + serverName));
                    if (!confirm) {
                        player.sendMessage(MessageUtils.wrapColors(
                                "&7Confirm with: &f/" + FloriumAC.command
                                        + " manual delete-server " + serverName + " confirm"));
                    }
                }));
    }

    public void startRemoteReplay(
            Player player, String reviewId, int returnPage
    ) {
        if (!canUse(player) || reviewId == null) {
            return;
        }
        SaasClient.getReviewReplay(reviewId)
                .whenComplete((replay, throwable) -> runMain(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    if (throwable != null) {
                        sendFailure(player,
                                "Could not load SaaS replay", throwable);
                        openRemoteQueue(player, returnPage);
                        return;
                    }
                    ManualReplayService.start(player, replay, () -> {
                        if (player.isOnline() && !shuttingDown) {
                            player.openInventory(
                                    new RemoteManualDecisionGui(
                                            player,
                                            reviewId,
                                            returnPage,
                                            true
                                    ).getInventory());
                        }
                    }, () -> {
                        if (player.isOnline() && !shuttingDown) {
                            player.sendMessage(MessageUtils.wrapColors(
                                    "&cCould not start replay. Returning to queue."));
                            openRemoteQueue(player, returnPage);
                        }
                    });
                }));
    }

    public void resumeRemoteQueue(Player player, int page) {
        if (!canUse(player)) return;
        var id = player.getUniqueId();
        var route = remoteRoutes.get(id);
        var rows = remoteQueue.visible(id);
        if (rows == null || route == null) {
            openRemoteQueue(player, page);
            return;
        }
        var gui = new RemoteManualQueueGui(player, route.state, route.serverName, page);
        gui.showItems(rows);
        player.openInventory(gui.getInventory());
    }

    public void resumeQueue(Player player, int page) {
        if (!canUse(player)) return;
        var rows = localQueue.visible(player.getUniqueId());
        if (rows == null) openQueue(player, page);
        else player.openInventory(new ManualQueueGui(player, rows, page).getInventory());
    }

    public void submitRemoteDecision(Player player, String reviewId, String action, int returnPage) {
        if (!canUse(player) || reviewId == null || action == null) return;
        boolean reserved = remoteQueue.begin(player.getUniqueId(), reviewId);
        resumeRemoteQueue(player, returnPage);
        if (!reserved) return;

        CompletableFuture<SaasClient.ReviewDecision> request;
        try {
            request = SaasClient.decideReview(reviewId, action, SaasClient.DatasetActor.of(player));
        } catch (RuntimeException failure) {
            request = CompletableFuture.failedFuture(failure);
        }
        request.whenComplete((result, failure) -> {
            boolean accepted = failure == null && result != null && result.changed;
            remoteQueue.finish(reviewId, accepted);
            if (!accepted) restoreFailedDecision(player, true, failure);
        });
    }

    public void submitDecision(Player player, UUID replayId, ManualLabel label, int returnPage) {
        if (!canUse(player) || replayId == null || label == null) return;
        boolean reserved = label != ManualLabel.SKIP && localQueue.begin(player.getUniqueId(), replayId);
        resumeQueue(player, returnPage);
        if (!reserved) return;

        CompletableFuture<SaasClient.DatasetSubmission> upload;
        try {
            upload = uploadAndFinalizeAsync(replayId, label, SaasClient.DatasetActor.of(player));
        } catch (RuntimeException failure) {
            upload = CompletableFuture.failedFuture(failure);
        }
        upload.whenComplete((result, failure) -> {
            // A null result means the file was already removed. Never resurrect it.
            localQueue.finish(replayId, failure == null);
            if (failure != null) restoreFailedDecision(player, false, failure);
            else if (result != null) pendingCount.updateAndGet(value -> Math.max(0, value - 1));
        });
    }

    private void restoreFailedDecision(Player player, boolean remote, Throwable failure) {
        runMain(player, () -> {
            if (!canUse(player)) return;
            var holder = FloriumAC.inventoryTop(player).getHolder();
            if (remote && holder instanceof RemoteManualQueueGui gui && gui.isLoaded()) {
                var rows = remoteQueue.visible(player.getUniqueId());
                if (rows != null) gui.showItems(rows);
            } else if (!remote && holder instanceof ManualQueueGui gui) {
                var rows = localQueue.visible(player.getUniqueId());
                if (rows != null) gui.showItems(rows);
            }
            String message = "&cНе удалось сохранить разметку. Запись возвращена в очередь.";
            if (failure == null) player.sendMessage(MessageUtils.wrapColors(message));
            else sendFailure(player, message, failure);
        });
    }

    private void savePending(ManualReplay replay) {
        if (!repositoryReady || shuttingDown) {
            return;
        }
        pendingCount.incrementAndGet();
        try {
            ioExecutor.execute(() -> {
                try {
                    repository.savePending(replay);
                } catch (IOException | RuntimeException exception) {
                    pendingCount.updateAndGet(value ->
                            Math.max(0, value - 1));
                    plugin.getLogger().log(
                            Level.WARNING,
                            "Could not save manual replay "
                                    + replay.replayId(),
                            exception
                    );
                }
            });
        } catch (RuntimeException exception) {
            pendingCount.updateAndGet(value -> Math.max(0, value - 1));
            plugin.getLogger().log(
                    Level.WARNING,
                    "Could not queue manual replay "
                            + replay.replayId() + " for saving",
                    exception
            );
        }
    }

    private List<ManualReplaySummary> loadSummaries() {
        try {
            return repository.listPending();
        } catch (IOException exception) {
            throw new CompletionException(exception);
        }
    }

    private Optional<ManualReplay> loadReplay(UUID replayId) {
        try {
            return repository.load(replayId);
        } catch (IOException exception) {
            throw new CompletionException(exception);
        }
    }

    private CompletableFuture<SaasClient.DatasetSubmission> uploadAndFinalizeAsync(
            UUID replayId,
            ManualLabel label, SaasClient.DatasetActor actor
    ) {
        return CompletableFuture
                .supplyAsync(() -> loadReplay(replayId).orElse(null), ioExecutor)
                .thenCompose(replay -> {
                    if (replay == null) {
                        return CompletableFuture.completedFuture(null);
                    }
                    if (replay.samples().isEmpty()) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        "Replay contains no model samples"));
                    }
                    CompletableFuture<SaasClient.DatasetSubmission> upload = replay.detector().equals("xray")
                            ? dev.florium.anticheat.neural.NeuralRecording.upload(replay.xraySampleSchema(),
                            replay.playerId(), replay.playerName(), label.isCheat(), "manual_review",
                            replay.replayId().toString(), replay.samples(), replay, actor)
                            : replay.detector().equals("crystal")
                            ? dev.florium.anticheat.neural.NeuralRecording.upload(dev.florium.anticheat.api.neural.CrystalCapture.TICK, replay.playerId(),replay.playerName(),label.isCheat(),
                            "manual_review",replay.replayId().toString(),replay.samples(),replay, actor)
                            : SaasClient.saveManualSession(
                                    replay.samples(),
                                    label.isCheat(),
                                    replay.playerId(),
                                    replay.playerName(),
                                    replay.replayId().toString(),
                                    "manual_review",
                                    replay, actor);
                    return upload.thenCompose(submission ->
                                    CompletableFuture.supplyAsync(
                                            () -> archiveUploaded(
                                                    replayId,
                                                    label,
                                                    submission),
                                            ioExecutor));
                });
    }

    private SaasClient.DatasetSubmission archiveUploaded(
            UUID replayId,
            ManualLabel label,
            SaasClient.DatasetSubmission submission
    ) {
        if (submission == null || !submission.saved) {
            throw new IllegalStateException(
                    "SaaS did not acknowledge the dataset session");
        }
        try {
            if (!repository.archive(replayId, label)) {
                throw new IllegalStateException(
                        "Replay disappeared before local archive");
            }
        } catch (IOException exception) {
            throw new CompletionException(exception);
        }
        return submission;
    }

    private void deleteExpiredReplays() {
        if (shuttingDown) {
            return;
        }
        try {
            long cutoff = Math.max(
                    0L,
                    System.currentTimeMillis()
                            - localRetentionMillis
            );
            ManualReplayRepository.CleanupResult result =
                    repository.deleteExpired(cutoff);
            if (result.pendingDeleted() > 0) {
                pendingCount.updateAndGet(value -> Math.max(
                        0,
                        value - result.pendingDeleted()
                ));
            }
            if (result.totalDeleted() > 0) {
                plugin.getLogger().info(
                        "Deleted " + result.totalDeleted()
                                + " expired manual replay(s): "
                                + result.pendingDeleted()
                                + " pending, "
                                + result.archivedDeleted()
                                + " archived");
            }
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Could not delete expired manual replays",
                    exception
            );
        }
    }

    private boolean canUse(Player player) {
        if (player == null || !player.isOnline() || shuttingDown) {
            return false;
        }
        if (!player.hasPermission("florium.manual")) {
            player.sendMessage(MessageUtils.wrapColors(
                    "&cНедостаточно прав"));
            return false;
        }
        return true;
    }

    private void runMain(Player player, Runnable action) {
        if (shuttingDown || !plugin.isEnabled()) {
            return;
        }
        if (PlatformScheduler.isOwned(player)) {
            action.run();
            return;
        }
        try {
            PlatformScheduler.runEntity(plugin, player, action);
        } catch (RuntimeException exception) {
            if (!shuttingDown) {
                plugin.getLogger().log(
                        Level.WARNING,
                        "Could not schedule manual review UI",
                        exception
                );
            }
        }
    }

    private void sendFailure(
            Player player,
            String prefix,
            Throwable throwable
    ) {
        String detail = SaasClient.readableMessage(throwable);
        player.sendMessage(MessageUtils.wrapColors(
                "&c" + prefix + ": &7" + detail));
    }

    private void shutdownInternal() {
        if (shuttingDown) {
            return;
        }
        capture.shutdown();
        ManualReplayService.stopAll();
        shuttingDown = true;
        ioExecutor.shutdown();
        try {
            if (!ioExecutor.awaitTermination(10L, TimeUnit.SECONDS)) {
                ioExecutor.shutdownNow();
                plugin.getLogger().warning(
                        "Manual replay IO did not finish within 10 seconds");
            }
        } catch (InterruptedException exception) {
            ioExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        localQueue.clear();
        remoteQueue.clear();
        remoteRoutes.clear();
        remoteLoads.clear();
    }

    private record RemoteRoute(String state, String serverName) {
    }
}
