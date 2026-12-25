package dev.florium.anticheat.neural;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.saas.SaasClient;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Independent recordings for non-Aim collectors, with retryable uploads. */
public final class NeuralRecording {
    private static final Gson JSON = new Gson();
    private static final Map<RecordingKey, Session> ACTIVE = new ConcurrentHashMap<>();
    private static final Set<Session> PENDING = ConcurrentHashMap.newKeySet();

    private NeuralRecording() { }

    public static void set(UUID player, String detector, Boolean cheat, String context, String name, SaasClient.DatasetActor actor) {
        var key = new RecordingKey(player, detector);
        NeuralCheckRegistry.changeRecording(player, detector, () -> {
            Session old;
            if (cheat == null) {
                old = ACTIVE.remove(key);
            } else {
                Session session = new Session(key, name, cheat, context, actor);
                old = ACTIVE.put(key, session);
                PENDING.add(session);
            }
            if (old != null) old.close();
        });
    }

    public static boolean recording(UUID player, String detector) {
        return ACTIVE.containsKey(new RecordingKey(player, detector));
    }

    public static long activeCount(String detector) {
        return ACTIVE.keySet().stream().filter(key -> key.detector().equals(detector)).count();
    }

    public static int queuedWindows() {
        return PENDING.stream().mapToInt(Session::queued).sum();
    }

    public record Progress(UUID player, String detector, String name, int captured, int uploaded, int queued) { }

    public static List<Progress> progress() {
        return ACTIVE.values().stream().map(Session::progress).toList();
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
    }

    /** Bind a delayed window to the recording active at the triggering event. */
    public static java.util.function.Consumer<NeuralWindow> delayedCapture(UUID player, String detector) {
        Session session = ACTIVE.get(new RecordingKey(player, detector));
        if (session == null) return null;
        return window -> {
            if (!detector.equals(window.detector())) throw new IllegalArgumentException("Wrong detector");
            session.enqueue(window, null);
        };
    }

    public static void capture(UUID player, NeuralWindow window, ManualReplay replay) {
        Session session = ACTIVE.get(new RecordingKey(player, window.detector()));
        if (session != null) session.add(window, replay);
    }

    public static CompletableFuture<Boolean> flush(String detector) {
        List<CompletableFuture<Boolean>> futures = PENDING.stream()
                .filter(session -> session.key.detector().equals(detector)).map(Session::flush).toList();
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> futures.stream().anyMatch(CompletableFuture::join));
    }

    /** Compatibility with previously saved positional manual replays. */
    public static CompletableFuture<SaasClient.DatasetSubmission> upload(
            NeuralSchema schema, UUID player, String name, boolean cheat, String context, String session,
            List<List<List<Double>>> windows, ManualReplay replay, SaasClient.DatasetActor actor) {
        try {
            for (List<List<Double>> window : windows) {
                schema.validate(window);
            }
        } catch (IllegalArgumentException incompatible) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "Training requires " + schema.version() + " captures (" + schema.channels().size()
                            + " channels); record this activity again", incompatible));
        }

        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        body.addProperty("featureSchema", schema.version());
        body.addProperty("playerId", player.toString());
        body.addProperty("playerName", name);
        body.addProperty("cheat", cheat);
        body.addProperty("context", context);
        body.addProperty("sessionId", session);
        body.add("samples", JSON.toJsonTree(windows));
        if (replay != null) {
            body.add("replay", JSON.toJsonTree(replay));
        }
        return SaasClient.neuralRequest(schema.detector(), "dataset/sessions", body)
                .thenApply(value -> JSON.fromJson(value, SaasClient.DatasetSubmission.class));
    }

    private record RecordingKey(UUID player, String detector) { }

    private static final class Session {
        private final SaasClient.DatasetActor actor;
        private final RecordingKey key;
        private final String name;
        private final String context;
        private final String run = UUID.randomUUID().toString();
        private final boolean cheat;
        private final Deque<Window> windows = new ArrayDeque<>();
        private int segment;
        private int captured;
        private int uploaded;
        private boolean closed;
        private CompletableFuture<Boolean> inFlight;

        private Session(RecordingKey key, String name, boolean cheat, String context, SaasClient.DatasetActor actor) {
            this.actor = actor;
            this.key = key;
            this.name = name;
            this.cheat = cheat;
            this.context = context;
        }

        synchronized void add(NeuralWindow data, ManualReplay replay) {
            if (!closed) enqueue(data, replay);
        }

        synchronized void enqueue(NeuralWindow data, ManualReplay replay) {
            if (windows.size() >= 128) {
                throw new IllegalStateException("Neural capture upload queue is full; retry uploads before continuing");
            }
            if (closed) PENDING.add(this);
            windows.addLast(new Window(data, replay, run + "-segment-" + segment++));
            captured++;
            DatasetRecordingMessages.captured(key.detector(), name, cheat, captured);
            flush();
        }

        synchronized int queued() {
            return windows.size();
        }

        synchronized Progress progress() {
            return new Progress(key.player(), key.detector(), name, captured, uploaded, windows.size());
        }

        synchronized void close() {
            closed = true;
            flush();
        }

        synchronized CompletableFuture<Boolean> flush() {
            if (inFlight != null && !inFlight.isDone()) {
                return inFlight;
            }
            Window window = windows.peekFirst();
            if (window == null) {
                if (closed) {
                    PENDING.remove(this);
                }
                return CompletableFuture.completedFuture(false);
            }
            inFlight = SaasClient.saveWindows(List.of(window.data()), cheat, key.player(), name,
                    window.id(), context, window.replay(), actor)
                    .thenApply(result -> {
                        if (result == null || !result.saved) {
                            throw new IllegalStateException("Neural dataset was not acknowledged");
                        }
                        return result;
                    }).whenComplete((result, failure) -> {
                        if (failure != null) DatasetRecordingMessages.failed(key.detector(), name, failure);
                    }).thenCompose(result -> {
                        int forDetector;
                        synchronized (this) {
                            windows.removeFirst();
                            forDetector = ++uploaded;
                            inFlight = null;
                        }
                        if (DatasetRecordingMessages.milestone(forDetector)
                                || result.discarded || result.rejectedSamples > 0) {
                            DatasetRecordingMessages.uploaded(key.detector(), name, 1, result);
                        }
                        return flush().thenApply(pending -> pending || result.pendingReview);
                    });
            return inFlight;
        }
    }

    private record Window(NeuralWindow data, ManualReplay replay, String id) { }
}
