package dev.florium.anticheat.neural.AimML;

import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.api.neural.AimCapture;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Compatibility for positional packet archives. */
@Deprecated
public final class AimNeuralClient {
    private AimNeuralClient() { }

    public static CompletableFuture<SaasClient.DatasetSubmission> saveSession(
            List<List<List<Double>>> samples, boolean cheat, UUID playerId,
            String playerName, String sessionId, String context) {
        return saveSession(samples, cheat, playerId, playerName, sessionId, context, null);
    }
    public static CompletableFuture<SaasClient.DatasetSubmission> saveSession(
            List<List<List<Double>>> samples, boolean cheat, UUID playerId,
            String playerName, String sessionId, String context, SaasClient.DatasetActor actor) {
        return SaasClient.saveArchivedSession(AimCapture.PACKETS, samples, cheat, playerId, playerName,
                sessionId, context, null, actor);
    }

}
