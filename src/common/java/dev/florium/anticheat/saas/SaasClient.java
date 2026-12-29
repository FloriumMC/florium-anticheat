package dev.florium.anticheat.saas;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.PassiveProfile;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.saas.socket.ServerPresenceClient;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SaasClient {

    private static final Gson GSON = new Gson();
    private static final AtomicBoolean WARNED_UNAVAILABLE = new AtomicBoolean();
    private static final Semaphore INFERENCE_SLOTS = new Semaphore(64, true);
    private static volatile HttpClient httpClient;
    private static volatile ServerControlClient control;
    private static volatile ServerPresenceClient serverPresenceClient;
    private static volatile URI baseUri;
    private static volatile String apiKey = "";
    private static volatile Duration requestTimeout = Duration.ofSeconds(5);
    private static volatile Duration uploadTimeout = Duration.ofMinutes(5);
    private static volatile boolean enabled;
    private static volatile boolean available;
    private static volatile List<ModelInfo> cachedModels = List.of();
    private static volatile CompletableFuture<List<ModelInfo>> modelsRefreshInFlight;
    private static final java.util.Map<String, Registration> registrations = new java.util.HashMap<>();

    private record Registration(CompletableFuture<Void> result, long startedAt) { }

    private SaasClient() {
    }

    public static void start(JavaPlugin plugin) {
        stop();
        FileConfiguration config = YamlConfiguration.loadConfiguration(
                new java.io.File(plugin.getDataFolder(), "saas.yml"));
        enabled = config.getBoolean("saas.enabled", true);
        available = false;
        cachedModels = List.of();
        WARNED_UNAVAILABLE.set(false);
        if (!enabled) {
            plugin.getLogger().warning(
                    "SaaS integration is disabled. Florium checks are paused until a server session is confirmed.");
            return;
        }

        apiKey = config.getString("saas.api-key", "").trim();
        if (apiKey.isBlank() || "change-me".equalsIgnoreCase(apiKey)) {
            enabled = false;
            plugin.getLogger().warning("Set saas.url and saas.api-key in saas.yml to enable Florium checks.");
            return;
        }
        URI endpoint;
        try {
            baseUri = dev.florium.anticheat.api.config.SaasEndpoint.parse(
                    stripTrailingSlash(config.getString("saas.url", "").strip()));
            endpoint = ServerControlClient.endpoint(baseUri);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            enabled = false;
            plugin.getLogger().warning("Invalid saas.url. Check the HTTPS address in saas.yml.");
            return;
        }
        int connectTimeout = Math.max(
                250, config.getInt("saas.connect-timeout-ms", 2000));
        int configuredRequestTimeout = Math.max(
                500, config.getInt("saas.request-timeout-ms", 5000));
        requestTimeout = Duration.ofMillis(configuredRequestTimeout);
        int configuredUploadTimeout = Math.max(
                configuredRequestTimeout,
                config.getInt("saas.upload-timeout-ms", 300000));
        uploadTimeout = Duration.ofMillis(configuredUploadTimeout);
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeout))
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        startServerPresence(plugin, config);
        control = new ServerControlClient(plugin, httpClient, endpoint, apiKey);
        control.start();
        refreshModels().whenComplete((models, failure) -> {
            if (failure == null) {
                available = true;
                plugin.getLogger().info(
                        "SaaS connected: " + baseUri + ", models=" + models.size());
            } else {
                plugin.getLogger().warning(
                        "SaaS is unavailable at startup: " + readableMessage(failure));
            }
        });
    }

    static void controlReady(ServerControlClient source, JavaPlugin plugin) {
        if (source != control || !enabled) return;
        for (var definition : NeuralCheckRegistry.all()) {
            if (definition.custom()) ensureNeuralDetector(definition.id()).exceptionally(failure -> {
                plugin.getLogger().warning("SaaS neural detector " + definition.id() + ": " + readableMessage(failure));
                return null;
            });
        }
    }

    public static void rosterChanged() {
        var monitor = control;
        if (monitor != null) monitor.rosterChanged();
    }

    public static boolean inferencePaused(UUID player) {
        var monitor = control;
        return !enabled || monitor != null && monitor.paused(player);
    }

    private static void startServerPresence(
            JavaPlugin plugin,
            FileConfiguration config
    ) {
        // A separate external panel is optional and must be explicitly configured.
        if (!config.getBoolean("saas.server-presence.enabled", false)) return;
        String configuredEndpoint = config.getString("saas.server-presence.websocket-url", "").trim();
        if (configuredEndpoint.isBlank() || configuredEndpoint.equals("ws://url")) return;
        String presenceKey = config.getString("saas.server-presence.api-key", "").trim();
        if (presenceKey.isBlank() || "change-me".equalsIgnoreCase(presenceKey)) {
            plugin.getLogger().warning("Set a dedicated server-presence.api-key for the external panel.");
            return;
        }

        try {
            ServerPresenceClient client = new ServerPresenceClient(
                    plugin, URI.create(configuredEndpoint.trim()), presenceKey);
            serverPresenceClient = client;
            client.start();
        } catch (IllegalArgumentException failure) {
            plugin.getLogger().warning("Server presence is disabled. Check the WSS address and dedicated API key.");
        }
    }

    private static void stopServerPresence() {
        ServerPresenceClient client = serverPresenceClient;
        serverPresenceClient = null;
        if (client != null) {
            client.close();
        }
    }

    public static void stop() {
        if (control != null) {
            control.close();
            control = null;
        }
        enabled = false;
        available = false;
        cachedModels = List.of();
        modelsRefreshInFlight = null;
        synchronized (registrations) { registrations.clear(); }
        HttpClient client = httpClient;
        httpClient = null;
        try {
            stopServerPresence();
        } finally {
            if (client != null) {
                // Give final recording uploads a short grace period without blocking reload for minutes.
                client.shutdown();
                try {
                    if (!client.awaitTermination(Duration.ofSeconds(2))) client.shutdownNow();
                } catch (InterruptedException interrupted) {
                    client.shutdownNow();
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static boolean isAvailable() {
        return available;
    }

    public static List<ModelInfo> getCachedModels() {
        return cachedModels;
    }

    public static CompletableFuture<List<ModelInfo>> refreshModels() {
        CompletableFuture<List<ModelInfo>> inFlight = modelsRefreshInFlight;
        if (inFlight != null && !inFlight.isDone()) return inFlight;
        synchronized (SaasClient.class) {
            inFlight = modelsRefreshInFlight;
            if (inFlight != null && !inFlight.isDone()) return inFlight;
            modelsRefreshInFlight = inFlight = request("GET", "/v1/neural/models", null)
                    .thenApply(json -> {
                        JsonArray array = json.getAsJsonArray("models");
                        List<ModelInfo> models = new ArrayList<>();
                        if (array != null) for (JsonElement element : array) models.add(GSON.fromJson(element, ModelInfo.class));
                        cachedModels = Collections.unmodifiableList(models);
                        available = true; WARNED_UNAVAILABLE.set(false);
                        return cachedModels;
                    });
            return inFlight;
        }
    }

    public static CompletableFuture<InferenceResponse> inferNeural(NeuralWindow window, String model, UUID playerId, boolean preview) {
        if (inferencePaused(playerId)) return CompletableFuture.failedFuture(
                new IllegalStateException("Cloud inference waiting for roster or quota"));
        String detector = window.detector();
        return ensureNeuralDetector(detector).thenCompose(ignored -> awaitInferenceSlot(INFERENCE_SLOTS, () -> {
            if (inferencePaused(playerId))
                return CompletableFuture.failedFuture(new IllegalStateException("Cloud inference paused"));
            // Materialise the immutable frame after admission, off the entity thread.
            var body = NeuralWindow.samples(List.of(window));
            body.addProperty("model", model);
            if (playerId != null) body.addProperty("playerId", playerId.toString());
            if (preview) body.addProperty("preview", true);
            return postInference(detector, body);
        }));
    }

    static <T> CompletableFuture<T> awaitInferenceSlot(Semaphore slots,
            java.util.function.Supplier<CompletableFuture<T>> send) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!slots.tryAcquire(Math.min(1_000L, requestTimeout.toMillis()), TimeUnit.MILLISECONDS))
                    throw new IllegalStateException("SaaS inference queue timed out");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CompletionException(stopped);
            }
            try {
                return send.get().join();
            } finally {
                slots.release();
            }
        }, Thread::startVirtualThread);
    }

    private static CompletableFuture<InferenceResponse> postInference(String detector, JsonObject body) {
        return request("POST", "/v1/neural/" + detector + "/inference", body,
                requestTimeout, InferenceResponse::parse).whenComplete((response, failure) -> {
            if (failure == null) {
                available = true;
                WARNED_UNAVAILABLE.set(false);
            } else if (isTransportFailure(failure)) {
                available = false;
                warnUnavailable(failure);
            }
        });
    }

    private static boolean isTransportFailure(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null)
            error = error.getCause();
        return error instanceof java.io.IOException;
    }

    public record ModelMenuItem(String detector, String id, String name, List<String> lore, String material,
                                boolean allowed, String activeFormat, String activeFile,
                                @com.google.gson.annotations.SerializedName("default") boolean defaultModel) { }

    public static CompletableFuture<List<ModelMenuItem>> modelMenu(String detector) {
        return request("GET", "/v1/neural/" + detector + "/models/menu", null)
                .thenApply(json -> List.of(GSON.fromJson(json.get("models"), ModelMenuItem[].class)));
    }

    public record ManagedToken(long id, String server, boolean trusted, boolean active) { }

    public record ManagedModel(String detector, String model, boolean allowed, boolean ready, boolean defaultModel, String plan) { }

    public static CompletableFuture<List<ManagedToken>> managedTokens() {
        return request("GET", "/v1/manage/tokens", null)
                .thenApply(json -> List.of(GSON.fromJson(json.get("tokens"), ManagedToken[].class)));
    }

    public static CompletableFuture<List<ManagedModel>> managedModels(long tokenId) {
        return managedModels(tokenId, null);
    }

    public static CompletableFuture<List<ManagedModel>> setModelAccess(long tokenId, ManagedModel model, boolean allowed) {
        JsonObject body = new JsonObject();
        body.addProperty("detector", model.detector());
        body.addProperty("model", model.model());
        body.addProperty("allowed", allowed);
        return managedModels(tokenId, body);
    }

    private static CompletableFuture<List<ManagedModel>> managedModels(long tokenId, JsonObject body) {
        return request(body == null ? "GET" : "POST", "/v1/manage/tokens/" + tokenId + "/models", body)
                .thenApply(json -> List.of(GSON.fromJson(json.get("models"), ManagedModel[].class)));
    }

    public record DatasetActor(String id, String name) {
        public static DatasetActor of(org.bukkit.command.CommandSender sender) {
            return new DatasetActor(sender instanceof org.bukkit.entity.Player player
                    ? player.getUniqueId().toString() : "console", sender.getName());
        }
        public void addTo(JsonObject body) {
            body.addProperty("adminId", id); body.addProperty("adminName", name);
        }
    }

    static CompletableFuture<JsonObject> reportSociety(JsonObject graph) {
        return request("POST", "/v1/server/society", graph);
    }

    static CompletableFuture<JsonObject> reportServer(JsonObject report) {
        return request("POST", "/v1/server/report", report);
    }

    public static CompletableFuture<JsonObject> recordingAction(String detector, UUID player, String name, Boolean cheat,
            String context, DatasetActor actor) {
        JsonObject body = new JsonObject();
        actor.addTo(body);
        body.addProperty("action", cheat == null ? "stop" : "start");
        body.addProperty("playerId", player.toString()); body.addProperty("playerName", name);
        body.addProperty("context", context);
        if (cheat != null) body.addProperty("cheat", cheat);
        return neuralRequest(detector, "dataset/actions", body);
    }

    public static CompletableFuture<DatasetSubmission> uploadRecording(String detector, java.nio.file.Path file) {
        NeuralCheckRegistry.require(detector);
        return ensureNeuralDetector(detector).thenCompose(ignored -> {
            try {
                var body = HttpRequest.BodyPublishers.ofFile(file);
                return sendRequest("POST", "/v1/neural/" + detector + "/dataset/sessions", body, uploadTimeout,
                        (json, headers) -> GSON.fromJson(json, DatasetSubmission.class));
            } catch (java.io.IOException failure) {
                return CompletableFuture.failedFuture(failure);
            }
        });
    }

    public static CompletableFuture<DatasetSubmission> saveWindows(
            List<NeuralWindow> windows, boolean cheat, UUID playerId, String name,
            String session, String context, ManualReplay replay, DatasetActor actor) {
        if (windows == null || windows.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("windows must not be empty"));
        }
        String detector = windows.getFirst().detector();
        return ensureNeuralDetector(detector).thenCompose(ignored ->
                uploadSessionParts(detector, windows, cheat, playerId, name, session, context,
                        replay, actor, NeuralWindow::samples));
    }

    public static CompletableFuture<DatasetSubmission> saveArchivedSession(
            NeuralSchema schema, List<List<List<Double>>> samples, boolean cheat, UUID playerId, String name,
            String session, String context, ManualReplay replay, DatasetActor actor) {
        if (replay != null && !schema.detector().equals(replay.detector()))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Replay detector mismatch"));
        if (!dev.florium.anticheat.neural.ReplayLayouts.requiresLegacyUpload(schema)) {
            return saveWindows(samples.stream().map(sample -> NeuralWindow.archived(schema, sample)).toList(),
                    cheat, playerId, name, session, context, replay, actor);
        }
        return ensureNeuralDetector(schema.detector()).thenCompose(ignored ->
                uploadSessionParts(schema.detector(), samples, cheat, playerId, name, session, context,
                        replay, actor, part -> archivedSamples(schema, part)));
    }

    private static <T> CompletableFuture<DatasetSubmission> uploadSessionParts(
            String detector, List<T> samples, boolean cheat, UUID playerId, String playerName,
            String sessionId, String context, ManualReplay replay, DatasetActor actor,
            java.util.function.Function<List<T>, JsonObject> encode) {
        var session = new SessionUpload(cheat, playerId, playerName, sessionId, context, actor);
        String endpoint = "/v1/neural/" + detector + "/dataset/sessions";
        return session.send(samples, encode, replay, body -> request("POST", endpoint, body, uploadTimeout)
                .thenApply(json -> GSON.fromJson(json, DatasetSubmission.class)));
    }

    public static CompletableFuture<List<ReviewItem>> getReviewItems() {
        // The moderator browser groups windows by player. Fetch bounded pages and keep ids unique
        // if new entries arrive between requests.
        return reviewBatch(0, Integer.MAX_VALUE, new java.util.LinkedHashMap<>());
    }

    private static CompletableFuture<List<ReviewItem>> reviewBatch(
            int page, int remaining, java.util.Map<String, ReviewItem> items) {
        return request("GET", "/v1/neural/review?page=" + page + "&size=100", null).thenCompose(json -> {
            var batch = reviewItems(json);
            batch.forEach(item -> items.putIfAbsent(item.id, item));
            int pages = Math.min(remaining, json.has("pageCount") ? json.get("pageCount").getAsInt() : 1);
            if (batch.isEmpty() || page + 1 >= pages) return CompletableFuture.completedFuture(List.copyOf(items.values()));
            return reviewBatch(page + 1, pages, items);
        });
    }

    private static List<ReviewItem> reviewItems(JsonObject json) {
        List<ReviewItem> result = new ArrayList<>();
        JsonArray items = json.getAsJsonArray("items");
        if (items != null) {
            for (JsonElement item : items) {
                result.add(GSON.fromJson(item, ReviewItem.class));
            }
        }
        return List.copyOf(result);
    }

    public static CompletableFuture<ReviewPage> getReviewPage(
            int page
    ) {
        return getReviewPage(Math.max(0, page), 0);
    }

    private static CompletableFuture<ReviewPage> getReviewPage(
            int page, int attempt
    ) {
        return request(
                "GET",
                "/v1/neural/review?page=" + page + "&size=45",
                null)
                .thenCompose(json -> {
                    List<ReviewItem> result = new ArrayList<>();
                    JsonArray items = json.getAsJsonArray("items");
                    if (items != null) {
                        for (JsonElement item : items) {
                            result.add(GSON.fromJson(
                                    item, ReviewItem.class));
                        }
                    }
                    boolean refreshing = json.has("refreshing")
                            && json.get("refreshing").getAsBoolean();
                    int total = json.has("total")
                            ? json.get("total").getAsInt()
                            : result.size();
                    int actualPage = json.has("page")
                            ? json.get("page").getAsInt() : page;
                    int pageCount = json.has("pageCount")
                            ? json.get("pageCount").getAsInt() : 1;
                    if (result.isEmpty()
                            && total == 0
                            && refreshing
                            && attempt < 5) {
                        return CompletableFuture
                                .runAsync(
                                        () -> {
                                        },
                                        CompletableFuture.delayedExecutor(
                                                100L,
                                                TimeUnit.MILLISECONDS))
                                .thenCompose(ignored ->
                                        getReviewPage(
                                                page, attempt + 1));
                    }
                    return CompletableFuture.completedFuture(
                            new ReviewPage(
                                    List.copyOf(result),
                                    total,
                                    actualPage,
                                    Math.max(1, pageCount),
                                    refreshing));
                });
    }

    public static CompletableFuture<JsonObject> uploadPassiveProfile(PassiveProfile.Entry entry) {
        return request("POST", "/v1/passive-profiles/upload", GSON.toJsonTree(entry).getAsJsonObject())
                .thenApply(SaasClient::requirePassiveAcknowledgement);
    }

    public static CompletableFuture<PassiveProfile.Page> getPassiveProfile(String name, int index, boolean reports) {
        return requestPassiveProfile("lookup", name, index, reports);
    }

    public static CompletableFuture<PassiveProfile.Page> viewPassiveProfile(String name, int index, boolean reports) {
        return requestPassiveProfile("view", name, index, reports);
    }

    public static CompletableFuture<PassiveProfile.Page> getOwnPassiveProfile(String name, int index, boolean reports) {
        return requestPassiveProfile("lookup", name, index, reports);
    }

    private static CompletableFuture<PassiveProfile.Page> requestPassiveProfile(String action, String name, int index, boolean reports) {
        JsonObject body = new JsonObject();
        body.addProperty("playerName", name);
        body.addProperty("index", index);
        body.addProperty("reports", reports);
        return request("POST", "/v1/passive-profiles/" + action, body)
                .thenApply(json -> GSON.fromJson(json, PassiveProfile.Page.class));
    }

    public static CompletableFuture<JsonObject> labelPassiveWindow(PassiveProfile.Entry entry, boolean cheat, DatasetActor actor) {
        JsonObject body = new JsonObject();
        body.add("entry", GSON.toJsonTree(entry));
        body.addProperty("cheat", cheat);
        actor.addTo(body);
        return request("POST", "/v1/passive-profiles/label", body, uploadTimeout)
                .thenApply(SaasClient::requirePassiveAcknowledgement);
    }

    private static JsonObject requirePassiveAcknowledgement(JsonObject response) {
        if (!response.has("saved") || !response.get("saved").getAsBoolean()) {
            throw new IllegalStateException("SaaS did not acknowledge the archived window");
        }
        return response;
    }

    public static CompletableFuture<ManualReplay> getReviewReplay(
            String id
    ) {
        JsonObject body = new JsonObject();
        body.addProperty("id", id);
        return request("POST", "/v1/neural/review/replay", body)
                .thenApply(json -> GSON.fromJson(
                        json.getAsJsonObject("replay"),
                        ManualReplay.class));
    }

    public static CompletableFuture<ReviewDecision> decideReview(String id, String action) {
        return decideReview(id, action, null);
    }

    public static CompletableFuture<ReviewDecision> decideReview(String id, String action, DatasetActor actor) {
        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        body.addProperty("id", id);
        body.addProperty("action", action);
        return request("POST", "/v1/neural/review/decision", body)
                .thenApply(json -> GSON.fromJson(
                        json, ReviewDecision.class));
    }

    private static JsonObject archivedSamples(NeuralSchema schema, List<List<List<Double>>> samples) {
        JsonObject body = new JsonObject();
        body.addProperty("featureSchema", schema.version());
        body.add("samples", GSON.toJsonTree(samples));
        return body;
    }

    public static CompletableFuture<OperationResponse> removeDatasetPlayer(String detector, UUID playerId, String playerName, boolean confirm, DatasetActor actor) {
        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        if (playerId != null) {
            body.addProperty("playerId", playerId.toString());
        }
        body.addProperty("playerName", playerName);
        body.addProperty("confirm", confirm);
        return neuralRequest(detector, "dataset/remove-player", body)
                .thenApply(json -> GSON.fromJson(
                        json, OperationResponse.class));
    }

    public static CompletableFuture<OperationResponse> removeDatasetSession(String detector, String sessionId, boolean confirm, DatasetActor actor) {
        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        body.addProperty("sessionId", sessionId);
        body.addProperty("confirm", confirm);
        return neuralRequest(detector, "dataset/remove-session", body)
                .thenApply(json -> GSON.fromJson(
                        json, OperationResponse.class));
    }

    public static CompletableFuture<OperationResponse> removeDatasetServer(String serverName, boolean confirm) {
        return removeDatasetServer(serverName, confirm, null);
    }

    public static CompletableFuture<OperationResponse> removeDatasetServer(String serverName, boolean confirm, DatasetActor actor) {
        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        body.addProperty("serverName", serverName);
        body.addProperty("confirm", confirm);
        return request("POST", "/v1/neural/dataset/remove-server", body)
                .thenApply(json -> GSON.fromJson(json, OperationResponse.class));
    }

    public static CompletableFuture<java.util.Map<String, DatasetStats>> getDatasetStats() {
        return request("GET", "/v1/neural/dataset/stats", null).thenApply(json -> {
            var result = new java.util.LinkedHashMap<String, DatasetStats>();
            json.entrySet().forEach(entry -> result.put(entry.getKey(), GSON.fromJson(entry.getValue(), DatasetStats.class)));
            return result;
        });
    }

    public static CompletableFuture<OperationResponse> auditDataset(String detector, int modelIndex) {
        JsonObject body = new JsonObject();
        body.addProperty("modelIndex", modelIndex);
        return neuralRequest(detector, "dataset/audit", body)
                .thenApply(json -> GSON.fromJson(json, OperationResponse.class));
    }

    public static CompletableFuture<OperationResponse> cleanDataset(String detector, int modelIndex, boolean confirm, DatasetActor actor) {
        JsonObject body = new JsonObject();
        if (actor != null) actor.addTo(body);
        body.addProperty("modelIndex", modelIndex);
        body.addProperty("confirm", confirm);
        return neuralRequest(detector, "dataset/clean", body)
                .thenApply(json -> GSON.fromJson(json, OperationResponse.class));
    }

    public static CompletableFuture<JsonObject> neuralRequest(String detector, String action, JsonObject body) {
        if (!detector.matches("[a-z][a-z0-9-]*") || !action.matches("[a-z0-9/-]+") || action.contains(".."))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid neural endpoint"));
        return ensureNeuralDetector(detector).thenCompose(ignored ->
                request(body == null ? "GET" : "POST", "/v1/neural/" + detector + "/" + action, body));
    }

    private static CompletableFuture<Void> ensureNeuralDetector(String id) {
        var definition = NeuralCheckRegistry.find(id);
        if (definition == null || !definition.custom()) return CompletableFuture.completedFuture(null);
        synchronized (registrations) {
            long now = System.nanoTime();
            Registration existing = registrations.get(id);
            if (existing != null && (!existing.result().isCompletedExceptionally()
                    || now - existing.startedAt() < TimeUnit.SECONDS.toNanos(5))) {
                return existing.result();
            }
            var body = GSON.toJsonTree(definition.schema()).getAsJsonObject();
            CompletableFuture<Void> result = request("POST", "/v1/neural/register", body)
                    .thenAccept(response -> {
                        if (!definition.schema().equals(GSON.fromJson(response, NeuralSchema.class))) {
                            throw new IllegalStateException("SaaS registered a different neural schema");
                        }
                    });
            registrations.put(id, new Registration(result, now));
            return result;
        }
    }

    public static CompletableFuture<List<TrainingStatus>> allTraining(Integer epochs) {
        JsonObject body = epochs == null ? null : trainingBody(epochs);
        return request(epochs == null ? "GET" : "POST", "/v1/neural/train", body).thenApply(json -> {
            List<TrainingStatus> states = new ArrayList<>();
            for (JsonElement element : json.getAsJsonArray("training")) states.add(GSON.fromJson(element, TrainingStatus.class));
            return states;
        });
    }

    /** Null detector selects all modules; null epochs reads status without starting training. */
    public static CompletableFuture<List<TrainingStatus>> training(String detector, Integer epochs) {
        return training(detector, epochs, null, false);
    }

    public static CompletableFuture<List<TrainingStatus>> training(String detector, Integer epochs,
                                                                   String model, boolean retrain) {
        if (detector == null) return allTraining(epochs);
        if (epochs == null) return detectorTraining(detector, "training", null);
        JsonObject body = trainingBody(epochs);
        if (model == null) {
            return detectorTraining(detector, retrain ? "models/0/retrain" : "models/0/train", body);
        }
        body.addProperty("model", model);
        if (retrain) body.addProperty("retrain", true);
        return detectorTraining(detector, "training", body);
    }

    private static CompletableFuture<List<TrainingStatus>> detectorTraining(String detector, String action, JsonObject body) {
        return neuralRequest(detector, action, body)
                .thenApply(json -> {
                    TrainingStatus state = GSON.fromJson(json.getAsJsonObject("training"), TrainingStatus.class);
                    state.detector = detector;
                    return List.of(state);
                });
    }

    private static JsonObject trainingBody(int epochs) {
        JsonObject body = new JsonObject();
        if (epochs != 0) body.addProperty("maximumEpochs", epochs);
        return body;
    }

    private static CompletableFuture<JsonObject> request(
            String method, String path, JsonObject body) {
        return request(method, path, body, requestTimeout);
    }

    private static CompletableFuture<JsonObject> request(
            String method,
            String path,
            JsonObject body,
            Duration timeout
    ) {
        return request(method, path, body, timeout, (json, headers) -> json);
    }

    private static <T> CompletableFuture<T> request(
            String method, String path, JsonObject body, Duration timeout,
            java.util.function.BiFunction<JsonObject, HttpHeaders, T> decode) {
        return sendRequest(method, path, body == null ? null : HttpRequest.BodyPublishers.ofString(
                GSON.toJson(body)), timeout, decode);
    }

    private static <T> CompletableFuture<T> sendRequest(
            String method, String path, HttpRequest.BodyPublisher body, Duration timeout,
            java.util.function.BiFunction<JsonObject, HttpHeaders, T> decode) {
        if (!enabled || httpClient == null || baseUri == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("SaaS integration is disabled"));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        resolveEndpoint(baseUri, path))
                .timeout(timeout)
                .header("Accept", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        var monitor = control;
        String session = monitor == null ? null : monitor.session();
        if (session != null) builder.header("X-Florium-Session", session);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, body);
        }
        return httpClient.sendAsync(
                        builder.build(), HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        if (monitor != null && (response.statusCode() == 401 ||
                                path.equals("/v1/server/report") && (response.statusCode() == 403 || response.statusCode() == 409)))
                            monitor.authorizationLost(session);
                        if (monitor != null && response.statusCode() == 429 && path.endsWith("/inference")) {
                            response.headers().firstValueAsLong("X-Florium-Quota-Retry").ifPresent(monitor::backoff);
                        }
                        String message = "SaaS HTTP " + response.statusCode()
                                + " for " + method + " " + path;
                        try {
                            JsonObject error = JsonParser.parseString(
                                    response.body()).getAsJsonObject();
                            if (error.has("error")) {
                                message += ": " + error.get("error").getAsString();
                            }
                        } catch (RuntimeException ignored) {
                            // Proxies commonly return HTML error pages.
                        }
                        if (response.statusCode() == 413) {
                            message += "; check reverse proxy client_max_body_size";
                        } else if (response.statusCode() == 504
                                || response.statusCode() == 524) {
                            message += "; gateway timeout: check origin logs and proxy deadlines";
                        }
                        throw new CompletionException(new HttpFailure(response.statusCode(), message));
                    }
                    JsonObject json;
                    try {
                        json = JsonParser.parseString(response.body()).getAsJsonObject();
                    } catch (RuntimeException exception) {
                        throw new CompletionException(new IllegalStateException(
                                "SaaS returned invalid JSON (HTTP "
                                        + response.statusCode() + ")", exception));
                    }
                    return decode.apply(json, response.headers());
                });
    }

    private static void warnUnavailable(Throwable throwable) {
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin != null && WARNED_UNAVAILABLE.compareAndSet(false, true)) {
            plugin.getLogger().warning(
                    "SaaS inference unavailable: " + readableMessage(throwable));
        }
    }

    public static final class HttpFailure extends IllegalStateException {
        public final int status;

        private HttpFailure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static String readableMessage(Throwable throwable) {
        Throwable current = throwable;
        while ((current instanceof CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : message;
    }

    static URI resolveEndpoint(URI baseUri, String path) {
        // API paths are relative to saas.url, including a reverse proxy prefix.
        return baseUri.resolve(path.startsWith("/") ? path.substring(1) : path);
    }

    private static String stripTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("saas.url must not be empty");
        }
        return result + "/";
    }

    public record InferencePreview(double probability, double threshold, boolean pending, boolean heldOut) { }

    public record InferenceResponse(double probability, double threshold, boolean ready, InferencePreview preview,
                                    String modelId) {
        public InferenceResponse(double probability, double threshold, boolean ready) {
            this(probability, threshold, ready, null, null);
        }

        public InferenceResponse(double probability, double threshold, boolean ready, InferencePreview preview) {
            this(probability, threshold, ready, preview, null);
        }

        public String modelIdOr(String requested) {
            return modelId == null || modelId.isBlank() ? requested : modelId;
        }

        private static InferenceResponse parse(JsonObject json, HttpHeaders headers) {
            var score = json.get("probability");
            if (score == null || !score.isJsonPrimitive() || !score.getAsJsonPrimitive().isNumber()) {
                throw new IllegalStateException("SaaS inference probability is missing or invalid");
            }
            double probability = score.getAsDouble();
            if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
                throw new IllegalStateException("SaaS inference probability is out of range");
            }
            InferencePreview preview = null;
            if (json.has("preview")) {
                var value = GSON.fromJson(json.get("preview"), InferencePreview.class);
                if (value != null && Double.isFinite(value.probability()) && value.probability() >= 0 && value.probability() <= 1
                        && Double.isFinite(value.threshold()) && value.threshold() >= 0 && value.threshold() <= 1) preview = value;
            }
            var header = headers.firstValue("X-Decision-Threshold");
            var model = json.get("modelId");
            String modelId = model != null && model.isJsonPrimitive() && model.getAsJsonPrimitive().isString()
                    ? model.getAsString() : null;
            if (header.isEmpty()) return new InferenceResponse(probability, 1, false, preview, modelId);
            double threshold = Double.parseDouble(header.get());
            if (!Double.isFinite(threshold) || threshold < .5 || threshold > 1) {
                throw new IllegalStateException("SaaS inference threshold is out of range");
            }
            return new InferenceResponse(probability, threshold, true, preview, modelId);
        }
    }

    public static final class DatasetStats {
        public boolean indexReady = true;
        public boolean refreshing;
        public long updatedAt;
        public String indexError;
        public int legit;
        public int cheats;
        public int total;
        public int legitGroups;
        public int cheatGroups;
        public int legitPlayers;
        public int cheatPlayers;
        public int skippedFiles;
        public int legacyFiles;
    }

    public static final class ModelInfo {
        public String detector;
        public int index;
        public String name;
        public boolean ready;
        public int parameters;
        public double decisionThreshold;
        public long trainingSteps;
        public String format;
        public String activeFormat;
        public String activeFile;
    }

    public static final class TrainingStatus {
        public String detector;
        public boolean active;
        public int modelIndex;
        public String modelName;
        public String stage;
        public int completedEpochs;
        public int maximumEpochs;
        public int bestEpoch;
        public String message;
        public long startedAt;
    }

    public static final class OperationResponse {
        public boolean indexReady = true;
        public boolean refreshing;
        public long updatedAt;
        public String indexError;
        public String message;
        public List<String> details = List.of();
        public int affected;
    }

    public static final class DatasetSubmission {
        public boolean saved;
        public boolean pendingReview;
        public boolean discarded;
        public int samples;
        public int rejectedSamples;
        public java.util.Map<String, Integer> rejectionReasons =
                java.util.Map.of();
        public String reviewId;
        public String serverName;
    }

    public static final class ReviewItem {
        public String detector;
        public String id;
        public String state;
        public String label;
        public String serverName;
        public String playerId;
        public String playerName;
        public String sessionId;
        public String context;
        public long capturedAt;
        public int sampleCount;
        public boolean hasReplay;
        public double probability;
        public double contradictionScore;
    }

    public static final class ReviewDecision {
        public boolean changed;
        public String id;
        public String state;
    }

    public static final class ReviewPage {
        public final List<ReviewItem> items;
        public final int total;
        public final int page;
        public final int pageCount;
        public final boolean refreshing;

        public ReviewPage(
                List<ReviewItem> items,
                int total,
                int page,
                int pageCount,
                boolean refreshing
        ) {
            this.items = items;
            this.total = total;
            this.page = page;
            this.pageCount = pageCount;
            this.refreshing = refreshing;
        }
    }
}
