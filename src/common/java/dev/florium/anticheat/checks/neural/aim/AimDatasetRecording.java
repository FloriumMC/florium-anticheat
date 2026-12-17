package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.neural.DatasetRecordingMessages;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.saas.SaasClient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Batches labelled Aim windows for SaaS and retains unacknowledged batches for retry. */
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
        Session next = new Session(cheat, name, batch ->
                SaasClient.saveWindows(batch.samples, cheat, player, name, batch.id, label, null, actor));
        Session previous = ACTIVE.put(player, next);
        if (previous != null) {
            previous.close();
        }
    }

    static Session session(UUID player) {
        return ACTIVE.get(player);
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
    }

    public static CompletableFuture<FlushResult> flush() {
        List<CompletableFuture<FlushResult>> uploads = PENDING.stream().map(Session::flush).toList();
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

    record Batch(String id, List<NeuralWindow> samples) {
    }

    static final class Session {
        private static final int MAX_BUFFERED_WINDOWS = 128;
        private final boolean cheat;
        private final String name;
        private final Function<Batch, CompletableFuture<SaasClient.DatasetSubmission>> send;
        private final String id = UUID.randomUUID().toString();
        private final List<NeuralWindow> samples = new ArrayList<>();
        private final ArrayDeque<Batch> queue = new ArrayDeque<>();
        private int segment;
        // Includes both the current segment and batches awaiting acknowledgement.
        private int bufferedWindows;
        private boolean closed;
        private CompletableFuture<FlushResult> inFlight;

        Session(boolean cheat, String name, Function<Batch, CompletableFuture<SaasClient.DatasetSubmission>> send) {
            this.cheat = cheat;
            this.name = name;
            this.send = send;
        }

        synchronized void capture(NeuralWindow window, int checkpoint) {
            if (closed) {
                return;
            }
            if (bufferedWindows >= MAX_BUFFERED_WINDOWS) {
                throw new IllegalStateException(
                        "Aim capture upload queue is full; retry uploads before continuing");
            }
            samples.add(window);
            bufferedWindows++;
            PENDING.add(this);
            int buffered = samples.size();
            DatasetRecordingMessages.captured("aim", name, cheat, buffered);
            if (buffered >= checkpoint) {
                flush();
            }
        }

        synchronized void close() {
            closed = true;
            flush();
        }

        synchronized CompletableFuture<FlushResult> flush() {
            if (!samples.isEmpty()) sealBatch();
            if (inFlight != null) {
                return inFlight;
            }
            if (queue.isEmpty()) {
                return CompletableFuture.completedFuture(EMPTY);
            }
            CompletableFuture<FlushResult> completion = new CompletableFuture<>();
            inFlight = completion;
            uploadNext(EMPTY, completion);
            return completion;
        }

        private void sealBatch() {
            queue.addLast(new Batch(id + "-segment-" + segment++, List.copyOf(samples)));
            samples.clear();
        }

        private void uploadNext(FlushResult total, CompletableFuture<FlushResult> completion) {
            Batch batch;
            synchronized (this) {
                batch = queue.peekFirst();
                if (batch == null) {
                    inFlight = null;
                    if (samples.isEmpty()) {
                        PENDING.remove(this);
                    }
                }
            }
            if (batch == null) {
                completion.complete(total);
                return;
            }

            CompletableFuture<SaasClient.DatasetSubmission> upload;
            try {
                upload = send.apply(batch);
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
                        inFlight = null;
                    }
                    try {
                        DatasetRecordingMessages.failed("aim", name, failure);
                    } finally {
                        completion.completeExceptionally(failure);
                    }
                    return;
                }
                synchronized (this) {
                    queue.removeFirst();
                    bufferedWindows -= batch.samples.size();
                }
                int submitted = batch.samples.size();
                try {
                    DatasetRecordingMessages.uploaded("aim", name, submitted, submission);
                } finally {
                    uploadNext(total.plus(new FlushResult(submitted, submission.samples,
                            submission.rejectedSamples, submission.pendingReview)), completion);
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
