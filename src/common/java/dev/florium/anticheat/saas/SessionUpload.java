package dev.florium.anticheat.saas;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.saas.SaasClient.DatasetActor;
import dev.florium.anticheat.saas.SaasClient.DatasetSubmission;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

record SessionUpload(boolean cheat, UUID playerId, String playerName, String sessionId,
                     String context, DatasetActor actor) {
    private static final int PART_SIZE = 16;
    private static final Gson JSON = new Gson();

    SessionUpload {
        if (sessionId == null || sessionId.isBlank()) sessionId = UUID.randomUUID().toString();
        if (playerName == null || playerName.isBlank()) playerName = "unknown";
    }

    /** Send in order so a failed part stops the upload. Retries reuse the same part IDs. */
    <T> CompletableFuture<DatasetSubmission> send(List<T> samples, Function<List<T>, JsonObject> encode,
                                               ManualReplay replay, Function<JsonObject, CompletableFuture<DatasetSubmission>> post) {
        if (samples == null || samples.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("samples must not be empty"));
        }
        CompletableFuture<DatasetSubmission> chain = CompletableFuture.completedFuture(null);
        for (int start = 0; start < samples.size(); start += PART_SIZE) {
            var part = List.copyOf(samples.subList(start, Math.min(start + PART_SIZE, samples.size())));
            int index = start / PART_SIZE;
            String id = samples.size() <= PART_SIZE ? sessionId : sessionId + "-part-" + (index + 1);
            chain = chain.thenCompose(previous -> {
                JsonObject body = encode.apply(part);
                addMetadata(body, id);
                if (index == 0 && replay != null) body.add("replay", JSON.toJsonTree(replay));
                return post.apply(body).thenApply(current -> merge(previous, current));
            });
        }
        return chain;
    }

    private void addMetadata(JsonObject body, String id) {
        body.addProperty("cheat", cheat);
        body.addProperty("playerId", playerId == null ? "unknown" : playerId.toString());
        body.addProperty("playerName", playerName);
        body.addProperty("sessionId", id);
        body.addProperty("context", context);
        if (actor != null) actor.addTo(body);
    }

    private static DatasetSubmission merge(DatasetSubmission previous, DatasetSubmission current) {
        if (previous == null) return current;
        var result = new DatasetSubmission();
        result.saved = previous.saved && current.saved;
        result.pendingReview = previous.pendingReview || current.pendingReview;
        result.discarded = previous.discarded && current.discarded;
        result.samples = previous.samples + current.samples;
        result.rejectedSamples = previous.rejectedSamples + current.rejectedSamples;
        var reasons = new LinkedHashMap<String, Integer>();
        if (previous.rejectionReasons != null) reasons.putAll(previous.rejectionReasons);
        if (current.rejectionReasons != null) {
            current.rejectionReasons.forEach((reason, count) -> reasons.merge(reason, count, Integer::sum));
        }
        result.rejectionReasons = Map.copyOf(reasons);
        result.reviewId = current.reviewId != null ? current.reviewId : previous.reviewId;
        result.serverName = current.serverName != null ? current.serverName : previous.serverName;
        return result;
    }
}
