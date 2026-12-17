package dev.florium.anticheat.neural;

import com.google.gson.Gson;
import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.NeuralSchemas;
import dev.florium.anticheat.api.neural.PassiveProfile.Entry;
import dev.florium.anticheat.api.neural.PassiveProfile.Page;
import dev.florium.anticheat.api.neural.PassiveProfile.Summary;
import dev.florium.anticheat.api.neural.PassiveProfile.Window;
import dev.florium.anticheat.api.neural.PassiveProfile;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.saas.SaasClient;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class PassiveProfileArchive {
    private static final Gson JSON = new Gson();
    private static final long SENT_RETENTION = TimeUnit.DAYS.toMillis(1);
    private static final int MAX_REPLAY_JSON = 4 * 1024 * 1024;
    private static final long MAX_REPLAY_DURATION = TimeUnit.MINUTES.toMillis(3);
    private static volatile PassiveProfileArchive instance;

    private final JavaPlugin plugin;
    private final Path root;
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("Sentryl-Passive-Archive").factory());
    private volatile boolean stopping;
    private boolean uploading;

    private PassiveProfileArchive(JavaPlugin plugin) {
        this.plugin = plugin;
        root = plugin.getDataFolder().toPath().resolve("passive-profiles");
        io.scheduleWithFixedDelay(this::uploadDue, 0, 1, TimeUnit.MINUTES);
    }

    public static void start(JavaPlugin plugin) {
        instance = new PassiveProfileArchive(plugin);
    }

    public static void stop() {
        PassiveProfileArchive archive = instance;
        instance = null;
        if (archive == null) return;
        archive.stopping = true;
        archive.io.shutdown();
        try {
            if (!archive.io.awaitTermination(10, TimeUnit.SECONDS)) archive.io.shutdownNow();
        } catch (InterruptedException interrupted) {
            archive.io.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public static void capture(PlayerProfile profile, NeuralSchema schema, List<List<Double>> channels, long now) {
        PassiveProfileArchive archive = instance;
        if (archive == null) return;
        var neural = profile.getNeural().snapshot();
        Summary summary = snapshot(profile, neural);
        String historyKey = schema.detector() + "-model";
        Window window = new Window(UUID.randomUUID(), now, schema.detector(), schema.version(),
                channels.stream().map(List::copyOf).toList(),
                neural.scoreModelIds().getOrDefault(historyKey, List.of()));
        Entry entry = new Entry(summary, window, null);
        archive.submit(() -> {
            schema.validate(window.channels());
            Path directory = archive.directory(summary.playerName());
            write(directory.resolve(entry.fileKey() + ".pending"), entry);
            archive.saveSummary(summary);
            return null;
        });
    }

    public static void captureReport(ManualReplay replay, int attacks, List<Double> scores, List<String> scoreModelIds,
                                     List<List<Double>> channels) {
        PassiveProfileArchive archive = instance;
        if (archive == null) return;
        var profile = Players.find(replay.playerId());
        Summary summary = profile == null
                ? new Summary(replay.playerId(), replay.playerName(), replay.endedAt(),
                        "aim-model", Map.of("aim-model", scores))
                : snapshot(profile);
        NeuralSchema schema = channels.isEmpty() ? NeuralSchemas.AIM : replay.aimSampleSchema(channels.size());
        Window window = new Window(replay.replayId(), replay.endedAt(), "aim", schema.version(), channels);
        archive.submit(() -> {
            String playback = encodeReplay(replay);
            var report = new PassiveProfile.CombatReport(attacks, scores, playback, scoreModelIds);
            Entry entry = new Entry(summary, window, null, report);
            write(archive.directory(summary.playerName()).resolve(entry.fileKey() + ".pending"), entry);
            archive.saveSummary(summary);
            return null;
        });
    }

    static String encodeReplay(ManualReplay replay) throws IOException {
        byte[] json = JSON.toJson(movementReplay(replay)).getBytes(StandardCharsets.UTF_8);
        if (json.length > MAX_REPLAY_JSON) return null;
        var compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(json);
        }
        String playback = Base64.getEncoder().encodeToString(compressed.toByteArray());
        return playback.length() <= PassiveProfile.MAX_REPLAY_LENGTH ? playback : null;
    }

    public static ManualReplay decodeReplay(Entry entry) {
        String playback = entry.report().replay();
        if (playback.length() > PassiveProfile.MAX_REPLAY_LENGTH) throw new IllegalArgumentException("Replay is too large.");
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(playback)))) {
            byte[] data = gzip.readNBytes(MAX_REPLAY_JSON + 1);
            if (data.length > MAX_REPLAY_JSON) throw new IllegalArgumentException("Replay is too large.");
            ManualReplay replay = JSON.fromJson(new String(data, StandardCharsets.UTF_8), ManualReplay.class);
            if (replay == null || !entry.window().id().equals(replay.replayId())
                    || !entry.summary().playerId().equals(replay.playerId()) || replay.frames().size() > 2400
                    || replay.frames().size() < 2 || replay.actions().size() > 4096
                    || replay.capturedAt() < 0 || replay.endedAt() < replay.capturedAt()
                    || replay.endedAt() - replay.capturedAt() > MAX_REPLAY_DURATION
                    || replay.frames().stream().anyMatch(frame -> frame.offsetMillis() > MAX_REPLAY_DURATION)
                    || replay.actions().stream().anyMatch(action -> action.offsetMillis() > MAX_REPLAY_DURATION)
                    || !replay.detector().equals(entry.window().detector())) {
                throw new IllegalArgumentException("Replay does not match the report.");
            }
            return movementReplay(replay);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Replay data could not be read.", invalid);
        }
    }

    private static ManualReplay movementReplay(ManualReplay replay) {
        // Playback from another server uses movement and actions, without
        // deserializing equipment data supplied by a collector.
        var frames = replay.frames().stream().map(frame -> new ManualReplay.Frame(frame.offsetMillis(),
                movementSnapshot(frame.actor()), frame.target() == null ? null : movementSnapshot(frame.target()))).toList();
        return new ManualReplay(replay.schemaVersion(), replay.replayId(), replay.playerId(), replay.playerName(),
                replay.targetId(), replay.targetName(), replay.capturedAt(), replay.endedAt(), replay.worldName(),
                frames, replay.actions(), List.of(), replay.prediction(), ManualReplay.InventorySnapshot.empty(), replay.detector());
    }

    private static ManualReplay.Snapshot movementSnapshot(ManualReplay.Snapshot snapshot) {
        return new ManualReplay.Snapshot(snapshot.x(), snapshot.y(), snapshot.z(), snapshot.yaw(), snapshot.pitch(),
                snapshot.onGround(), snapshot.sprinting(), snapshot.sneaking(), snapshot.gliding(), snapshot.flying(),
                snapshot.swimming(), snapshot.heldSlot(), null);
    }

    public static void remember(PlayerProfile profile) {
        PassiveProfileArchive archive = instance;
        if (archive == null) return;
        Summary summary = snapshot(profile);
        archive.submit(() -> {
            archive.saveSummary(summary);
            return null;
        });
    }

    public static CompletableFuture<Page> lookup(String name, int index, boolean reports) {
        PassiveProfileArchive archive = instance;
        if (archive == null) return CompletableFuture.failedFuture(new IllegalStateException("Archive unavailable"));
        return archive.submit(() -> archive.readPage(name, index, reports));
    }

    public static CompletableFuture<Void> rememberLabel(Entry entry, boolean cheat) {
        PassiveProfileArchive archive = instance;
        if (archive == null || entry.sourceServer() != null) return CompletableFuture.completedFuture(null);
        return archive.submit(() -> {
            for (String suffix : List.of(".pending", ".sent")) {
                Path path = archive.directory(entry.summary().playerName()).resolve(entry.fileKey() + suffix);
                if (Files.isRegularFile(path)) {
                    Entry stored = read(path, Entry.class);
                    write(path, new Entry(stored.summary(), stored.window(), stored.sourceServer(), stored.report(), cheat));
                }
            }
            return null;
        });
    }

    private static Summary snapshot(PlayerProfile profile) {
        return snapshot(profile, profile.getNeural().snapshot());
    }

    private static Summary snapshot(PlayerProfile profile, NeuralPlayerState.Snapshot neural) {
        var player = profile.getPlayer();
        return new Summary(player.getUniqueId(), player.getName(), System.currentTimeMillis(),
                neural.activeModel(), neural.models());
    }

    private void saveSummary(Summary summary) throws IOException {
        Path file = directory(summary.playerName()).resolve(summary.playerId() + ".summary");
        if (Files.isRegularFile(file)) {
            Summary previous = read(file, Summary.class);
            if (previous.updatedAt() > summary.updatedAt()
                    || (!previous.activeModel().isEmpty() && summary.activeModel().isEmpty())) return;
        }
        write(file, summary);
    }

    private Page readPage(String name, int index, boolean reports) throws IOException {
        cleanupExpired();
        Path directory = directory(name);
        if (!Files.isDirectory(directory)) return new Page(null, null, 0, 0);
        try (var files = Files.list(directory)) {
            var paths = files.toList();
            List<Path> windows = paths.stream()
                    .filter(path -> hasSuffix(path, ".pending") || hasSuffix(path, ".sent"))
                    .sorted(Comparator.reverseOrder()).toList();
            int selected = Math.min(Math.max(0, index), Math.max(0, windows.size() - 1));
            Entry entry = windows.isEmpty() ? null : read(windows.get(selected), Entry.class);
            List<PassiveProfile.Card> cards = new ArrayList<>();
            if (reports) {
                for (int i = selected; i < Math.min(windows.size(), selected + PassiveProfile.REPORTS_PER_PAGE); i++) {
                    cards.add(PassiveProfile.Card.from(i == selected ? entry : read(windows.get(i), Entry.class)));
                }
            }
            Summary summary = null;
            for (Path path : paths) {
                if (!hasSuffix(path, ".summary")) continue;
                Summary candidate = read(path, Summary.class);
                if (summary == null || candidate.updatedAt() > summary.updatedAt()) summary = candidate;
            }
            return new Page(summary == null && entry != null ? entry.summary() : summary,
                    reports ? null : entry, selected, windows.size(), cards);
        }
    }

    private void cleanupExpired() throws IOException {
        if (!Files.isDirectory(root)) return;
        long cutoff = System.currentTimeMillis() - PassiveProfile.RETENTION_MILLIS;
        try (var files = Files.find(root, 2, (path, attrs) -> attrs.isRegularFile())) {
            for (Path path : files.toList()) {
                if (hasSuffix(path, ".summary")) {
                    if (read(path, Summary.class).updatedAt() <= cutoff) Files.deleteIfExists(path);
                } else if (hasSuffix(path, ".pending") || hasSuffix(path, ".sent")) {
                    String name = path.getFileName().toString();
                    int separator = name.indexOf('-');
                    if (separator < 1) continue;
                    try {
                        if (Long.parseLong(name.substring(0, separator)) <= cutoff) Files.deleteIfExists(path);
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
    }

    private void uploadDue() {
        if (stopping) return;
        try { cleanupExpired(); }
        catch (IOException | RuntimeException failure) { log(failure); }
        if (uploading || !Files.isDirectory(root)) return;
        long now = System.currentTimeMillis();
        List<Path> due = new ArrayList<>();
        Map<Path, FileTime> modified = new java.util.HashMap<>();
        try (var files = Files.find(root, 2, (path, attrs) -> attrs.isRegularFile())) {
            for (var iterator = files.iterator(); iterator.hasNext(); ) {
                Path path = iterator.next();
                if (hasSuffix(path, ".sent") && now - Files.getLastModifiedTime(path).toMillis() >= SENT_RETENTION) {
                    Files.deleteIfExists(path);
                }
                if (!SaasClient.isEnabled() || !hasSuffix(path, ".pending")) continue;
                String key = path.getFileName().toString();
                int separator = key.indexOf('-');
                if (separator < 1 || !key.substring(0, separator).matches("[0-9]{1,17}")) continue;
                if (now - Long.parseLong(key.substring(0, separator)) < PassiveProfile.UPLOAD_AGE_MILLIS) continue;
                modified.put(path, Files.getLastModifiedTime(path));
                due.add(path);
            }
        } catch (IOException | RuntimeException failure) {
            log(failure);
        }
        due.sort(Comparator.comparing(modified::get));
        uploadNext(new ArrayDeque<>(due.subList(0, Math.min(100, due.size()))));
    }

    private void uploadNext(Deque<Path> due) {
        while (!stopping && !due.isEmpty()) {
            try {
                upload(due.removeFirst(), due);
                return;
            } catch (IOException | RuntimeException failure) {
                log(failure);
            }
        }
    }

    private void upload(Path path, Deque<Path> due) throws IOException {
        Entry entry = read(path, Entry.class);
        if (entry.window().capturedAt() <= System.currentTimeMillis() - PassiveProfile.RETENTION_MILLIS) {
            Files.deleteIfExists(path);
            uploadNext(due);
            return;
        }
        Summary summary = entry.summary();
        var live = Players.find(summary.playerId());
        if (live != null && live.getPlayer().getName().equalsIgnoreCase(summary.playerName())) saveSummary(snapshot(live));
        Path summaryFile = path.resolveSibling(summary.playerId() + ".summary");
        if (Files.isRegularFile(summaryFile)) summary = read(summaryFile, Summary.class);
        Entry outgoing = new Entry(summary, entry.window(), null, entry.report());
        var request = SaasClient.uploadPassiveProfile(outgoing);
        uploading = true;
        request.whenComplete((ignored, failure) -> {
            if (stopping) return;
            submit(() -> {
                uploading = false;
                if (failure != null) {
                    Throwable cause = failure instanceof java.util.concurrent.CompletionException
                            ? failure.getCause() : failure;
                    if (cause instanceof SaasClient.HttpFailure http && (http.status == 400 || http.status == 413)) {
                        // Keep the payload for a retry after SaaS is upgraded or repaired.
                        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
                        uploadNext(due);
                    }
                    return null;
                }
                Path sent = path.resolveSibling(entry.fileKey() + ".sent");
                Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
                Files.move(path, sent, StandardCopyOption.REPLACE_EXISTING);
                uploadNext(due);
                return null;
            });
        });
    }

    private Path directory(String name) {
        return root.resolve(PassiveProfile.nameKey(name));
    }

    private static boolean hasSuffix(Path path, String suffix) {
        return path.getFileName().toString().endsWith(suffix);
    }

    private static <T> T read(Path path, Class<T> type) throws IOException {
        return JSON.fromJson(Files.readString(path), type);
    }

    private static void write(Path path, Object value) throws IOException {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "archive-", ".tmp");
        try {
            Files.writeString(temporary, JSON.toJson(value));
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @FunctionalInterface
    private interface IoAction<T> {
        T run() throws IOException;
    }

    private <T> CompletableFuture<T> submit(IoAction<T> action) {
        Supplier<T> task = () -> {
            try {
                return action.run();
            } catch (IOException | RuntimeException failure) {
                log(failure);
                throw new java.util.concurrent.CompletionException(failure);
            }
        };
        try {
            return CompletableFuture.supplyAsync(task, io);
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            return CompletableFuture.failedFuture(stopped);
        }
    }

    private void log(Throwable failure) {
        plugin.getLogger().log(Level.WARNING, "Passive profile archive: " + SaasClient.readableMessage(failure));
    }
}
