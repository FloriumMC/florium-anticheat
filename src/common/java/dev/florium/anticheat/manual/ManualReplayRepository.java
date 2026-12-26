package dev.florium.anticheat.manual;

import com.google.gson.Gson;
import dev.florium.anticheat.checks.neural.anchor.AnchorInputFrame;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Filesystem repository for replays that have not yet been manually labelled.
 *
 * <p>The supplied path is the plugin data folder. Files are stored below its
 * {@code manual} child directory. Every replay is written to a temporary file
 * and moved into the pending directory only after the gzip stream closes.</p>
 */
public final class ManualReplayRepository {

    public static final int MAX_FRAMES = 2_400;
    public static final int MAX_ACTIONS = 4_096;
    public static final int MAX_SAMPLES = 64;
    public static final int REQUIRED_SAMPLE_CHANNELS = 16;
    public static final int MAX_SEQUENCE_LENGTH = 2_048;
    public static final int MAX_STRING_LENGTH = 128;
    public static final long MAX_DURATION_MILLIS = 10L * 60L * 1_000L;
    public static final long MAX_COMPRESSED_BYTES = 16L * 1_024L * 1_024L;
    public static final int MAX_JSON_BYTES = 32 * 1_024 * 1_024;

    private static final String FILE_SUFFIX = ".json.gz";

    private final Gson gson;
    private final Map<UUID, CachedSummary> summaryCache = new HashMap<>();
    private record CachedSummary(long size, FileTime modified, ManualReplaySummary summary) {}
    private final Path rootDirectory;
    private final Path pendingDirectory;
    private final Path archiveDirectory;
    private final Path quarantineDirectory;

    public ManualReplayRepository(Path dataFolder, Gson gson) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        this.gson = Objects.requireNonNull(gson, "gson");
        Path normalizedDataFolder =
                dataFolder.toAbsolutePath().normalize();
        rootDirectory = normalizedDataFolder.resolve("manual")
                .normalize();
        if (!rootDirectory.startsWith(normalizedDataFolder)) {
            throw new IllegalArgumentException(
                    "Manual replay root escapes the data folder");
        }
        pendingDirectory = rootDirectory.resolve("pending");
        archiveDirectory = rootDirectory.resolve("archive");
        quarantineDirectory = rootDirectory.resolve("quarantine");
    }

    public synchronized void initialize() throws IOException {
        Files.createDirectories(pendingDirectory);
        Files.createDirectories(
                archiveDirectory.resolve(
                        ManualLabel.LEGIT.directoryName()));
        Files.createDirectories(
                archiveDirectory.resolve(
                        ManualLabel.CHEAT.directoryName()));
        Files.createDirectories(quarantineDirectory);
    }

    public synchronized void savePending(ManualReplay replay)
            throws IOException {
        Objects.requireNonNull(replay, "replay");
        initialize();
        validateReplay(replay);

        Path destination = pendingPath(replay.replayId());
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(
                    destination.toString());
        }

        byte[] json = gson.toJson(replay)
                .getBytes(StandardCharsets.UTF_8);
        if (json.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException(
                    "Replay JSON exceeds " + MAX_JSON_BYTES + " bytes");
        }

        Path temporary = Files.createTempFile(
                pendingDirectory,
                "." + replay.replayId() + "-",
                ".tmp");
        boolean moved = false;
        try {
            try (GZIPOutputStream output = new GZIPOutputStream(
                    Files.newOutputStream(temporary))) {
                output.write(json);
            }
            long compressedSize = Files.size(temporary);
            if (compressedSize <= 0L
                    || compressedSize > MAX_COMPRESSED_BYTES) {
                throw new IllegalArgumentException(
                        "Compressed replay exceeds "
                                + MAX_COMPRESSED_BYTES + " bytes");
            }
            moveAtomically(temporary, destination);
            moved = true;
            BasicFileAttributes attributes = Files.readAttributes(destination, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            summaryCache.put(replay.replayId(), new CachedSummary(attributes.size(), attributes.lastModifiedTime(),
                    ManualReplaySummary.from(replay)));
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    public synchronized List<ManualReplaySummary> listPending()
            throws IOException {
        initialize();
        List<ManualReplaySummary> summaries = new ArrayList<>();
        List<Path> candidates = new ArrayList<>();
        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(pendingDirectory)) {
            for (Path path : stream) {
                if (!Files.isRegularFile(
                        path, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String name = path.getFileName().toString();
                if (name.endsWith(".tmp")) {
                    continue;
                }
                if (name.endsWith(FILE_SUFFIX)) {
                    candidates.add(path);
                }
            }
        }
        candidates.sort(Comparator.comparing(
                path -> path.getFileName().toString()));
        var seen = new HashSet<UUID>();
        for (Path candidate : candidates) {
            UUID expectedId = replayIdFromFile(candidate);
            if (expectedId == null) {
                quarantineMalformed(candidate);
                continue;
            }
            BasicFileAttributes attributes = Files.readAttributes(candidate, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            CachedSummary cached = summaryCache.get(expectedId);
            if (cached != null && cached.size == attributes.size()
                    && cached.modified.equals(attributes.lastModifiedTime())) {
                summaries.add(cached.summary);
                seen.add(expectedId);
                continue;
            }
            Optional<ManualReplay> replay = readOrQuarantine(candidate, expectedId);
            if (replay.isPresent()) {
                ManualReplaySummary summary = ManualReplaySummary.from(replay.get());
                summaries.add(summary);
                summaryCache.put(expectedId, new CachedSummary(attributes.size(), attributes.lastModifiedTime(), summary));
                seen.add(expectedId);
            }
        }
        summaryCache.keySet().retainAll(seen);
        summaries.sort(
                Comparator.comparingLong(
                                ManualReplaySummary::capturedAt)
                        .reversed()
                        .thenComparing(summary ->
                                summary.replayId().toString()));
        return List.copyOf(summaries);
    }

    public synchronized Optional<ManualReplay> load(UUID replayId)
            throws IOException {
        Objects.requireNonNull(replayId, "replayId");
        initialize();
        Path source = pendingPath(replayId);
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(
                source, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        return readOrQuarantine(source, replayId);
    }

    public synchronized boolean archive(
            UUID replayId, ManualLabel label) throws IOException {
        Objects.requireNonNull(replayId, "replayId");
        Objects.requireNonNull(label, "label");
        if (!label.isDatasetLabel()) {
            throw new IllegalArgumentException(
                    "Only LEGIT and CHEAT can be archived");
        }
        initialize();
        Optional<ManualReplay> replay = load(replayId);
        if (replay.isEmpty()) {
            return false;
        }

        Path source = pendingPath(replayId);
        Path destination = archiveDirectory
                .resolve(label.directoryName())
                .resolve(fileName(replayId))
                .normalize();
        Path expectedParent = archiveDirectory
                .resolve(label.directoryName())
                .normalize();
        if (!expectedParent.equals(destination.getParent())) {
            throw new IllegalArgumentException(
                    "Invalid archive destination");
        }
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(
                    destination.toString());
        }
        moveAtomically(source, destination);
        summaryCache.remove(replayId);
        return true;
    }

    public synchronized CleanupResult deleteExpired(
            long cutoffEpochMillis) throws IOException {
        if (cutoffEpochMillis < 0L) {
            throw new IllegalArgumentException(
                    "cutoffEpochMillis must not be negative");
        }
        initialize();
        int pendingDeleted = deleteExpiredFiles(
                pendingDirectory, cutoffEpochMillis);
        if (pendingDeleted > 0) summaryCache.clear();
        int archivedDeleted = 0;
        for (ManualLabel label
                : List.of(ManualLabel.LEGIT, ManualLabel.CHEAT)) {
            Path directory = archiveDirectory
                    .resolve(label.directoryName())
                    .normalize();
            if (!directory.startsWith(archiveDirectory)) {
                throw new IOException("Invalid archive directory");
            }
            archivedDeleted += deleteExpiredFiles(
                    directory, cutoffEpochMillis);
        }
        return new CleanupResult(
                pendingDeleted,
                archivedDeleted
        );
    }

    public synchronized int pendingCount() throws IOException {
        return listPending().size();
    }

    private static int deleteExpiredFiles(
            Path directory,
            long cutoffEpochMillis
    ) throws IOException {
        int deleted = 0;
        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(directory)) {
            for (Path candidate : stream) {
                if (!Files.isRegularFile(
                        candidate, LinkOption.NOFOLLOW_LINKS)
                        || !candidate.getFileName().toString()
                        .endsWith(FILE_SUFFIX)
                        || Files.getLastModifiedTime(
                        candidate, LinkOption.NOFOLLOW_LINKS)
                        .toMillis() > cutoffEpochMillis) {
                    continue;
                }
                if (Files.deleteIfExists(candidate)) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    public record CleanupResult(
            int pendingDeleted,
            int archivedDeleted
    ) {
        public int totalDeleted() {
            return pendingDeleted + archivedDeleted;
        }
    }

    private Optional<ManualReplay> readOrQuarantine(
            Path source, UUID expectedId) throws IOException {
        try {
            ManualReplay replay = read(source);
            validateReplay(replay);
            if (!expectedId.equals(replay.replayId())) {
                throw new IllegalArgumentException(
                        "Replay id does not match its file name");
            }
            return Optional.of(replay);
        } catch (RuntimeException exception) {
            quarantineMalformed(source);
            return Optional.empty();
        } catch (IOException exception) {
            try {
                quarantineMalformed(source);
            } catch (IOException quarantineFailure) {
                exception.addSuppressed(quarantineFailure);
                throw exception;
            }
            return Optional.empty();
        }
    }

    private ManualReplay read(Path source) throws IOException {
        long compressedSize = Files.size(source);
        if (compressedSize <= 0L
                || compressedSize > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException(
                    "Invalid compressed replay size");
        }
        byte[] json;
        try (GZIPInputStream input = new GZIPInputStream(
                Files.newInputStream(source))) {
            json = input.readNBytes(MAX_JSON_BYTES + 1);
        }
        if (json.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException(
                    "Decompressed replay is too large");
        }
        ManualReplay replay = gson.fromJson(
                new String(json, StandardCharsets.UTF_8),
                ManualReplay.class);
        if (replay == null) {
            throw new JsonParseException(
                    "Replay JSON must not be null");
        }
        return replay;
    }

    private void validateReplay(ManualReplay replay) {
        if (replay.schemaVersion() > ManualReplay.CURRENT_SCHEMA_VERSION
                || replay.schemaVersion() < ManualReplay.LEGACY_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported replay schema version");
        }
        requireString(replay.playerName(), "playerName");
        requireString(replay.targetName(), "targetName");
        requireString(replay.worldName(), "worldName");
        if (replay.capturedAt() < 0L
                || replay.endedAt() < replay.capturedAt()
                || replay.endedAt() - replay.capturedAt()
                > MAX_DURATION_MILLIS) {
            throw new IllegalArgumentException(
                    "Invalid replay capture interval");
        }
        if (replay.frames().size() > MAX_FRAMES) {
            throw new IllegalArgumentException(
                    "Replay contains too many frames");
        }
        if (replay.actions().size() > MAX_ACTIONS) {
            throw new IllegalArgumentException(
                    "Replay contains too many actions");
        }
        if (replay.samples().size() > MAX_SAMPLES) {
            throw new IllegalArgumentException(
                    "Replay contains too many samples");
        }

        long previousOffset = -1L;
        for (ManualReplay.Frame frame : replay.frames()) {
            if (frame == null
                    || frame.offsetMillis() < previousOffset
                    || frame.offsetMillis()
                    > MAX_DURATION_MILLIS) {
                throw new IllegalArgumentException(
                        "Invalid replay frame order");
            }
            validateSnapshot(frame.actor());
            if (frame.target() != null) {
                validateSnapshot(frame.target());
            }
            previousOffset = frame.offsetMillis();
        }

        previousOffset = -1L;
        for (ManualReplay.Action action : replay.actions()) {
            if (action == null
                    || action.offsetMillis() < previousOffset
                    || action.offsetMillis()
                    > MAX_DURATION_MILLIS
                    || action.type() == null
                    || action.outcome() == null) {
                throw new IllegalArgumentException(
                        "Invalid replay action");
            }
            previousOffset = action.offsetMillis();
        }

        for (List<List<Double>> sample : replay.samples()) {
            // Keep archived crystal-v2 and crystal-v3 replays viewable.
            int crystalChannels = sample != null && (sample.size() == 8 || sample.size() == 20)
                    ? sample.size() : dev.florium.anticheat.api.neural.CrystalCapture.TICK.channels().size();
            int expectedChannels = switch (replay.detector()) {
                case "anchor" -> {
                    if (!AnchorInputFrame.REPLAY.version().equals(replay.featureSchema()))
                        throw new IllegalArgumentException("Unsupported Anchor replay schema");
                    AnchorInputFrame.REPLAY.validate(sample);
                    yield AnchorInputFrame.REPLAY.channels().size();
                }
                case "crystal" -> crystalChannels;
                case "xray" -> replay.xraySampleSchema().channels().size();
                default -> replay.aimSampleSchema(sample == null ? 0 : sample.size()).channels().size();
            };
            validateSample(sample, expectedChannels);
        }
        ManualReplay.Prediction prediction = replay.prediction();
        if (prediction == null
                || prediction.count() > MAX_ACTIONS) {
            throw new IllegalArgumentException(
                    "Invalid replay prediction count");
        }
        requireProbability(prediction.average());
        requireProbability(prediction.maximum());
        requireProbability(prediction.threshold());
    }

    private static void validateSample(List<List<Double>> sample, int expectedChannels) {
        if (sample == null
                || sample.size() != expectedChannels) {
            throw new IllegalArgumentException(
                    "Each sample must contain exactly "
                            + expectedChannels + " channels");
        }
        int sequenceLength = -1;
        for (List<Double> channel : sample) {
            if (channel == null
                    || channel.isEmpty()
                    || channel.size() > MAX_SEQUENCE_LENGTH) {
                throw new IllegalArgumentException(
                        "Invalid sample channel length");
            }
            if (sequenceLength < 0) {
                sequenceLength = channel.size();
            } else if (sequenceLength != channel.size()) {
                throw new IllegalArgumentException(
                        "Sample channels must have equal length");
            }
            for (Double value : channel) {
                if (value == null || !Double.isFinite(value)) {
                    throw new IllegalArgumentException(
                            "Sample values must be finite");
                }
            }
        }
    }

    private static void validateSnapshot(
            ManualReplay.Snapshot snapshot) {
        if (snapshot == null
                || !Double.isFinite(snapshot.x())
                || !Double.isFinite(snapshot.y())
                || !Double.isFinite(snapshot.z())
                || !Float.isFinite(snapshot.yaw())
                || !Float.isFinite(snapshot.pitch())) {
            throw new IllegalArgumentException(
                    "Snapshot values must be finite");
        }
    }

    private static void requireString(String value, String name) {
        if (value == null
                || value.isBlank()
                || value.length() > MAX_STRING_LENGTH) {
            throw new IllegalArgumentException(
                    name + " must contain 1-"
                            + MAX_STRING_LENGTH + " characters");
        }
    }

    private static void requireProbability(double value) {
        if (!Double.isFinite(value)
                || value < 0.0D
                || value > 1.0D) {
            throw new IllegalArgumentException(
                    "Prediction values must be between 0 and 1");
        }
    }

    private UUID replayIdFromFile(Path path) {
        String name = path.getFileName().toString();
        if (!name.endsWith(FILE_SUFFIX)) {
            return null;
        }
        String rawId = name.substring(
                0, name.length() - FILE_SUFFIX.length());
        try {
            UUID replayId = UUID.fromString(rawId);
            return fileName(replayId).equals(name)
                    ? replayId
                    : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private Path pendingPath(UUID replayId) {
        Path result = pendingDirectory.resolve(
                fileName(replayId)).normalize();
        if (!pendingDirectory.equals(result.getParent())) {
            throw new IllegalArgumentException(
                    "Invalid replay id");
        }
        return result;
    }

    private static String fileName(UUID replayId) {
        return replayId.toString() + FILE_SUFFIX;
    }

    private void quarantineMalformed(Path source) throws IOException {
        Path normalizedSource = source.toAbsolutePath().normalize();
        if (!pendingDirectory.equals(normalizedSource.getParent())
                || !Files.exists(
                normalizedSource, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        String originalName =
                normalizedSource.getFileName().toString();
        Path destination = quarantineDirectory.resolve(
                System.currentTimeMillis()
                        + "-" + UUID.randomUUID()
                        + "-" + originalName).normalize();
        if (!quarantineDirectory.equals(destination.getParent())) {
            throw new IOException(
                    "Invalid quarantine destination");
        }
        moveAtomically(normalizedSource, destination);
    }

    private static void moveAtomically(
            Path source, Path destination) throws IOException {
        try {
            Files.move(
                    source,
                    destination,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, destination);
        }
    }
}
