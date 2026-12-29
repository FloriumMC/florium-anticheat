package dev.florium.anticheat.neural;

import com.google.gson.Gson;
import com.google.gson.stream.JsonWriter;
import dev.florium.anticheat.manual.ManualReplay;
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
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/** One recording per player and detector. Reserved windows retain their original label across stops. */
public final class NeuralRecording {
    private static final Gson JSON = new Gson();
    private static final Map<RecordingKey, Session> ACTIVE = new ConcurrentHashMap<>();
    private static final Set<Session> PENDING = ConcurrentHashMap.newKeySet();
    private static final Map<CompletableFuture<?>, String> RESTORES = new ConcurrentHashMap<>();
    private static final FlushResult EMPTY = new FlushResult(0, 0, 0, false);

    private NeuralRecording() { }

    private record RecordingKey(UUID player, String detector) { }

    public record Progress(UUID player, String detector, String name, int captured, int uploaded, int queued) { }

    public static void set(UUID player, String detector, Boolean cheat, String context, String name,
                           SaasClient.DatasetActor actor) {
        NeuralCheckRegistry.require(detector);
        var key = new RecordingKey(player, detector);
        NeuralCheckRegistry.changeRecording(player, detector, () -> {
            Session old;
            if (cheat == null) {
                old = ACTIVE.remove(key);
            } else {
                Session next = new Session(player, detector, name, cheat, sanitizeContext(context, cheat), actor,
                        file -> SaasClient.uploadRecording(detector, file), Thread::startVirtualThread);
                old = ACTIVE.put(key, next);
            }
            if (old != null) old.close();
        });
    }

    public static Session session(UUID player, String detector) {
        return ACTIVE.get(new RecordingKey(player, detector));
    }

    public static boolean recording(UUID player, String detector) {
        return session(player, detector) != null;
    }

    public static boolean recordingCheat(UUID player) {
        return !ACTIVE.isEmpty() && ACTIVE.values().stream().anyMatch(s -> s.player.equals(player) && s.cheat);
    }

    public static long activeCount(String detector) {
        return ACTIVE.keySet().stream().filter(key -> key.detector().equals(detector)).count();
    }

    public static List<Progress> progress() {
        return java.util.stream.Stream.concat(ACTIVE.values().stream(), PENDING.stream())
                .distinct().map(Session::progress).toList();
    }

    public static int queuedWindows() {
        return progress().stream().mapToInt(Progress::queued).sum();
    }

    public static Session reserve(UUID player, String detector) {
        return ACTIVE.computeIfPresent(new RecordingKey(player, detector), (key, session) -> {
            session.reserve();
            return session;
        });
    }

    public static void capture(UUID player, NeuralWindow input, ManualReplay replay) {
        var session = reserve(player, input.detector());
        if (session != null) session.finish(input, replay);
    }

    public static Consumer<NeuralWindow> delayedCapture(UUID player, String detector) {
        var session = reserve(player, detector);
        return session == null ? null : new DelayedCapture(session);
    }

    public static void discard(Consumer<NeuralWindow> capture) {
        if (capture instanceof DelayedCapture delayed) delayed.accept(null);
    }

    private static final class DelayedCapture implements Consumer<NeuralWindow> {
        private Session session;
        DelayedCapture(Session session) { this.session = session; }
        @Override public synchronized void accept(NeuralWindow input) {
            Session current = session;
            session = null;
            if (current != null) current.finish(input);
        }
    }

    public static void stop(UUID player) {
        for (var key : List.copyOf(ACTIVE.keySet())) {
            if (key.player().equals(player)) set(player, key.detector(), null, "", "", null);
        }
    }

    public static void stopAll() {
        for (var key : List.copyOf(ACTIVE.keySet())) {
            set(key.player(), key.detector(), null, "", "", null);
        }
        try {
            flush(null).get(4, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException incomplete) {
            System.getLogger(NeuralRecording.class.getName()).log(System.Logger.Level.WARNING,
                    "Unconfirmed recording uploads at shutdown: " + PENDING.size());
        }
    }

    public static CompletableFuture<FlushResult> flush(String detector) {
        var uploads = PENDING.stream().filter(s -> detector == null || detector.equals(s.detector))
                .map(Session::flushWhenReady).toList();
        var restores = RESTORES.entrySet().stream().filter(e -> detector == null || detector.equals(e.getValue()))
                .map(Map.Entry::getKey).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(uploads.toArray(CompletableFuture[]::new))
                .thenCombine(CompletableFuture.allOf(restores), (ignored, restored) ->
                        uploads.stream().map(CompletableFuture::join).reduce(EMPTY, FlushResult::plus));
    }

    public static <T> CompletableFuture<T> track(String detector, CompletableFuture<T> upload) {
        RESTORES.put(upload, detector);
        upload.whenComplete((result, failure) -> RESTORES.remove(upload));
        return upload;
    }

    public record FlushResult(int submitted, int accepted, int rejected, boolean pendingReview) {
        private FlushResult plus(FlushResult other) {
            return new FlushResult(submitted + other.submitted, accepted + other.accepted,
                    rejected + other.rejected, pendingReview || other.pendingReview);
        }
    }

    private record Part(Path file, int size) { }

    public static final class Session {
        private static final int WINDOWS_PER_UPLOAD = 128;
        private final ArrayDeque<Part> queue = new ArrayDeque<>();
        private int partSize;
        private boolean sending;
        private FlushResult result = EMPTY;
        private final UUID player;
        private final String detector;
        private final Executor io;
        private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);
        private final String name;
        private final boolean cheat;
        private final String context;
        private final SaasClient.DatasetActor actor;
        private final Function<Path, CompletableFuture<SaasClient.DatasetSubmission>> send;
        private Path file;
        private JsonWriter writer;
        private IOException writeFailure;
        private int captured;
        private int pendingWindows;
        private boolean closed;
        private CompletableFuture<FlushResult> inFlight;

        Session(UUID player, String detector, String name, boolean cheat, String context, SaasClient.DatasetActor actor,
                Function<Path, CompletableFuture<SaasClient.DatasetSubmission>> send, Executor io) {
            this.player = player;
            this.io = io;
            this.detector = detector;
            this.name = name == null || name.isBlank() ? "unknown" : name;
            this.cheat = cheat;
            this.context = context;
            this.actor = actor;
            this.send = send;
        }

        synchronized void reserve() {
            if (closed) throw new IllegalStateException("Recording closed");
            pendingWindows++;
        }

        public void finish(NeuralWindow window) {
            finish(window, null);
        }

        private synchronized void finish(NeuralWindow window, ManualReplay replay) {
            if (pendingWindows <= 0) throw new IllegalStateException("Unreserved window");
            // Serial writes keep event order and avoid doing file I/O on the game thread.
            if (window != null && !detector.equals(window.detector())) {
                completeWindow(null, null);
                throw new IllegalArgumentException("Wrong detector");
            }
            writes = writes.handleAsync((ignored, failure) -> {
                completeWindow(window, replay);
                return null;
            }, io);
        }

        private synchronized Progress progress() {
            return new Progress(player, detector, name, captured, result.submitted(), captured - result.submitted());
        }

        private synchronized void completeWindow(NeuralWindow window, ManualReplay replay) {
            try {
                if (window != null && writeFailure == null) {
                    if (queue.size() >= 128) throw new IOException("Recording backlog limit reached");
                    // Replays each own one upload. Other windows can share a part.
                    if (replay != null && writer != null) seal();
                    append(window, replay);
                    captured++;
                    if (++partSize == WINDOWS_PER_UPLOAD || replay != null) {
                        seal();
                        if (!closed) uploadNext();
                    }
                    DatasetRecordingMessages.captured(detector, name, cheat, captured);
                }
            } catch (IOException | RuntimeException error) {
                failWrite(error instanceof IOException ex ? ex : new IOException(error));
                DatasetRecordingMessages.failed(detector, name, error);
            } finally {
                if (--pendingWindows == 0 && closed) flushWhenReady();
            }
        }

        private void append(NeuralWindow window, ManualReplay replay) throws IOException {
            if (writer == null) {
                file = Files.createTempFile("florium-" + detector + "-", ".json");
                writer = new JsonWriter(Files.newBufferedWriter(file));
                writer.beginObject().name("protocol").value(1)
                        .name("cheat").value(cheat).name("playerId").value(player.toString())
                        .name("playerName").value(name).name("sessionId").value(UUID.randomUUID().toString())
                        .name("context").value(context);
                if (actor != null) {
                    writer.name("adminId").value(actor.id()).name("adminName").value(actor.name());
                }
                if (replay != null) {
                    writer.name("replay");
                    JSON.toJson(replay, ManualReplay.class, writer);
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
                        "Cannot delete neural recording " + file, failure);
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
            if (pendingWindows != 0 || completion.isDone() || sending) return completion;
            if (writer != null) {
                try {
                    seal();
                } catch (IOException failure) {
                    failWrite(failure);
                    DatasetRecordingMessages.failed(detector, name, failure);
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
                if (closed && pendingWindows == 0) {
                    if (writer != null) {
                        flushWhenReady();
                        return;
                    }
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
                        if (closed && pendingWindows == 0) {
                            var completion = inFlight;
                            inFlight = null;
                            completion.completeExceptionally(failure);
                        }
                    }
                    DatasetRecordingMessages.failed(detector, name, failure);
                    return;
                }
                deleteFile(part.file);
                try {
                    DatasetRecordingMessages.uploaded(detector, name, part.size, submission);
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
