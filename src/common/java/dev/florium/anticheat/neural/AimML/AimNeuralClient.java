package dev.florium.anticheat.neural.AimML;

import dev.florium.anticheat.saas.SaasClient;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Aim dataset uploads. */
public final class AimNeuralClient {
    private AimNeuralClient() { }

    public static CompletableFuture<SaasClient.DatasetSubmission> saveSession(
            List<List<List<Double>>> samples, boolean cheat, UUID playerId,
            String playerName, String sessionId, String context) {
        return SaasClient.saveSession(samples, cheat, playerId, playerName, sessionId, context);
    }
    public static CompletableFuture<SaasClient.DatasetSubmission> saveSession(
            List<List<List<Double>>> samples, boolean cheat, UUID playerId,
            String playerName, String sessionId, String context, SaasClient.DatasetActor actor) {
        return SaasClient.saveSession(samples, cheat, playerId, playerName, sessionId, context, actor);
    }

}
