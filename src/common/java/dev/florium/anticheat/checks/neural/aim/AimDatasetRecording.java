package dev.florium.anticheat.checks.neural.aim;

import com.google.gson.stream.JsonWriter;
import dev.florium.anticheat.neural.DatasetRecordingMessages;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.saas.SaasClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Stream Aim windows to disk and upload sealed files in order. */
public final class AimDatasetRecording {
    private static final Map<UUID, Session> ACTIVE = new ConcurrentHashMap<>();
    private static final Set<Session> PENDING = ConcurrentHashMap.newKeySet();
    private static final Set<CompletableFuture<?>> RESTORE_UPLOADS = ConcurrentHashMap.newKeySet();
    private static final FlushResult EMPTY = new FlushResult(0, 0, 0, false);

    private AimDatasetRecording() {
    }

    public static void set(UUID player, Boolean cheat, String context, String name, SaasClient.DatasetActor actor) {
        if (cheat == null) {
            stop(player);
            return;
        }
        String label = sanitizeContext(context, cheat);
        Session next = new Session(player, name, cheat, label, actor, SaasClient::uploadAimRecording);
        Session previous = ACTIVE.put(player, next);
        if (previous != null) {
            previous.close();
        }
    }

    static Session session(UUID player) {
        return ACTIVE.get(player);
    }

    // Reserve the label at attack time. A stop or label change must not
    // detach the post-attack ticks from the session that owns this hit.
    static Session reserve(UUID player) {
        return ACTIVE.computeIfPresent(player, (id, session) -> {
            session.reserve();
            return session;
        });
    }

    public static boolean recordingCheat(UUID player) {
        Session session = session(player);
        return session != null && session.cheat;
    }

    public static int activeCount() {
        return ACTIVE.size();
    }

    static void stop(UUID player) {
        Session previous = ACTIVE.remove(player);
        if (previous != null) {
            previous.close();
        }
    }

    static void stopAll() {
        List.copyOf(ACTIVE.keySet()).forEach(AimDatasetRecording::stop);
        flush().handle((result, failure) -> null).join();
        for (Session session : PENDING) {
            for (Part part : session.queue) {
                System.getLogger(AimDatasetRecording.class.getName()).log(System.Logger.Level.WARNING,
                        "Unconfirmed Aim recording retained at " + part.file);
            }
        }
    }

    public static CompletableFuture<FlushResult> flush() {
        List<CompletableFuture<FlushResult>> uploads = PENDING.stream().map(Session::flushWhenReady).toList();
        CompletableFuture<?>[] restores = RESTORE_UPLOADS.toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(uploads.toArray(CompletableFuture[]::new))
                .thenCombine(CompletableFuture.allOf(restores), (ignored, restored) ->
                        uploads.stream().map(CompletableFuture::join).reduce(EMPTY, FlushResult::plus));
    }

    static <T> CompletableFuture<T> track(CompletableFuture<T> upload) {
        RESTORE_UPLOADS.add(upload);
        upload.whenComplete((result, failure) -> RESTORE_UPLOADS.remove(upload));
        return upload;
    }

    public record FlushResult(int submitted, int accepted, int rejected, boolean pendingReview) {
        private FlushResult plus(FlushResult other) {
            return new FlushResult(submitted + other.submitted, accepted + other.accepted,
                    rejected + other.rejected, pendingReview || other.pendingReview);
        }
    }

    private record Part(Path file, int size) { }

    static final class Session {
        private static final int WINDOWS_PER_UPLOAD = 128;
        private final ArrayDeque<Part> queue = new ArrayDeque<>();
        private int partSize;
        private boolean sending;
        private FlushResult result = EMPTY;
        private final UUID player;
        private final String name;
        private final boolean cheat;
        private final String context;
        private final SaasClient.DatasetActor actor;
        private final Function<Path, CompletableFuture<SaasClient.DatasetSubmission>> send;
        private Path file;
        private JsonWriter writer;
        private IOException writeFailure;
        private int captured;
        private int pendingHits;
        private boolean closed;
        private CompletableFuture<FlushResult> inFlight;

        Session(UUID player, String name, boolean cheat, String context, SaasClient.DatasetActor actor,
                Function<Path, CompletableFuture<SaasClient.DatasetSubmission>> send) {
            this.player = player;
            this.name = name == null || name.isBlank() ? "unknown" : name;
            this.cheat = cheat;
            this.context = context;
            this.actor = actor;
            this.send = send;
        }

        synchronized void reserve() {
            if (closed) throw new IllegalStateException("Recording closed");
            pendingHits++;
        }

        synchronized void finish(NeuralWindow window) {
            if (pendingHits <= 0) throw new IllegalStateException("Unreserved attack");
            try {
                if (window != null && writeFailure == null) {
                    append(window);
                    captured++;
                    if (++partSize == WINDOWS_PER_UPLOAD) {
                        seal();
                        if (!closed) uploadNext();
                    }
                    DatasetRecordingMessages.captured("aim", name, cheat, captured);
                }
            } catch (IOException failure) {
                failWrite(failure);
                DatasetRecordingMessages.failed("aim", name, failure);
            } finally {
                if (--pendingHits == 0 && closed) flushWhenReady();
            }
        }

        private void append(NeuralWindow window) throws IOException {
            if (writer == null) {
                file = Files.createTempFile("florium-aim-", ".json");
                writer = new JsonWriter(Files.newBufferedWriter(file));
                writer.beginObject().name("protocol").value(1)
                        .name("cheat").value(cheat).name("playerId").value(player.toString())
                        .name("playerName").value(name).name("sessionId").value(UUID.randomUUID().toString())
                        .name("context").value(context);
                if (actor != null) {
                    writer.name("adminId").value(actor.id()).name("adminName").value(actor.name());
                }
                writer.name("samples").beginArray();
            }
            writer.beginObject();
            for (var field : window.fields().entrySet()) {
                writer.name(field.getKey()).beginArray();
                for (double value : field.getValue()) writer.value(value);
                writer.endArray();
            }
            writer.endObject();
        }

        private void failWrite(IOException failure) {
            writeFailure = failure;
            if (writer != null) {
                try { writer.close(); } catch (IOException ignored) { }
                writer = null;
            }
            deleteFile(file);
            file = null;
        }

        private static void deleteFile(Path file) {
            if (file == null) return;
            try {
                Files.deleteIfExists(file);
            } catch (IOException failure) {
                System.getLogger(Session.class.getName()).log(System.Logger.Level.WARNING,
                        "Cannot delete Aim recording " + file, failure);
            }
        }

        private void seal() throws IOException {
            writer.endArray().endObject();
            writer.close();
            queue.addLast(new Part(file, partSize));
            writer = null;
            file = null;
            partSize = 0;
        }

        synchronized void close() {
            if (closed) return;
            closed = true;
            PENDING.add(this);
            flushWhenReady();
        }

        synchronized CompletableFuture<FlushResult> flushWhenReady() {
            if (!closed) return CompletableFuture.completedFuture(EMPTY);
            if (inFlight == null) inFlight = new CompletableFuture<>();
            var completion = inFlight;
            if (pendingHits != 0 || completion.isDone()) return completion;
            if (writer != null) {
                try {
                    seal();
                } catch (IOException failure) {
                    failWrite(failure);
                    DatasetRecordingMessages.failed("aim", name, failure);
                }
            }
            uploadNext();
            return completion;
        }

        // Hold the session lock when advancing the queue. A failed file stays first for retry.
        private void uploadNext() {
            if (sending) return;
            Part part = queue.peekFirst();
            if (part == null) {
                if (closed && pendingHits == 0) {
                    PENDING.remove(this);
                    if (writeFailure != null) inFlight.completeExceptionally(writeFailure);
                    else inFlight.complete(result);
                }
                return;
            }
            sending = true;
            CompletableFuture<SaasClient.DatasetSubmission> upload;
            try {
                upload = send.apply(part.file);
            } catch (RuntimeException failure) {
                upload = CompletableFuture.failedFuture(failure);
            }
            upload.thenApply(submission -> {
                if (submission == null || !submission.saved) {
                    throw new IllegalStateException("SaaS did not acknowledge the dataset session");
                }
                return submission;
            }).whenComplete((submission, failure) -> {
                if (failure != null) {
                    synchronized (this) {
                        sending = false;
                        if (closed && pendingHits == 0) {
                            var completion = inFlight;
                            inFlight = null;
                            completion.completeExceptionally(failure);
                        }
                    }
                    DatasetRecordingMessages.failed("aim", name, failure);
                    return;
                }
                deleteFile(part.file);
                try {
                    DatasetRecordingMessages.uploaded("aim", name, part.size, submission);
                } finally {
                    synchronized (this) {
                        queue.removeFirst();
                        result = result.plus(new FlushResult(part.size, submission.samples,
                                submission.rejectedSamples, submission.pendingReview));
                        sending = false;
                        uploadNext();
                    }
                }
            });
        }
    }

    private static String sanitizeContext(String context, boolean cheat) {
        if (context == null || context.trim().isEmpty()) {
            return cheat ? "cheat" : "legit";
        }
        String sanitized = context.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return sanitized.substring(0, Math.min(48, sanitized.length()));
    }
}
