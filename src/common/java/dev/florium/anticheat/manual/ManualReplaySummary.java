package dev.florium.anticheat.manual;

import java.util.Objects;
import java.util.UUID;

/**
 * Lightweight projection used to render the pending-review inventory.
 */
public record ManualReplaySummary(
        UUID replayId,
        UUID playerId,
        String playerName,
        UUID targetId,
        String targetName,
        long capturedAt,
        long endedAt,
        int frameCount,
        int actionCount,
        int sampleCount,
        int attackCount,
        int hitCount,
        int missCount,
        ManualReplay.Prediction prediction,
        String detector
) {

    public ManualReplaySummary(UUID replayId,UUID playerId,String playerName,UUID targetId,String targetName,
            long capturedAt,long endedAt,int frameCount,int actionCount,int sampleCount,int attackCount,int hitCount,
            int missCount,ManualReplay.Prediction prediction) {
        this(replayId,playerId,playerName,targetId,targetName,capturedAt,endedAt,frameCount,actionCount,sampleCount,
                attackCount,hitCount,missCount,prediction,dev.florium.anticheat.neural.ReplayLayouts.UNTAGGED);
    }

    public ManualReplaySummary {
        detector = detector == null ? dev.florium.anticheat.neural.ReplayLayouts.UNTAGGED : detector;
        Objects.requireNonNull(replayId, "replayId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(playerName, "playerName");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(targetName, "targetName");
        Objects.requireNonNull(prediction, "prediction");
        if (endedAt < capturedAt) {
            throw new IllegalArgumentException(
                    "endedAt must not be before capturedAt");
        }
        if (frameCount < 0
                || actionCount < 0
                || sampleCount < 0
                || attackCount < 0
                || hitCount < 0
                || missCount < 0) {
            throw new IllegalArgumentException(
                    "Summary counts must not be negative");
        }
    }

    public static ManualReplaySummary from(ManualReplay replay) {
        Objects.requireNonNull(replay, "replay");
        int attacks = 0;
        int hits = 0;
        int misses = 0;
        for (ManualReplay.Action action : replay.actions()) {
            if (action.type() == ManualReplay.ActionType.ATTACK) {
                attacks++;
                if (action.outcome()
                        == ManualReplay.ActionOutcome.HIT) {
                    hits++;
                } else if (action.outcome()
                        == ManualReplay.ActionOutcome.MISS) {
                    misses++;
                }
            }
        }
        return new ManualReplaySummary(
                replay.replayId(),
                replay.playerId(),
                replay.playerName(),
                replay.targetId(),
                replay.targetName(),
                replay.capturedAt(),
                replay.endedAt(),
                replay.frames().size(),
                replay.actions().size(),
                replay.samples().size(),
                attacks,
                hits,
                misses,
                replay.prediction(), replay.detector()
        );
    }

    public long durationMillis() {
        return endedAt - capturedAt;
    }

    public ManualLabel suggestion() {
        return prediction.suggestion();
    }

    public double probability() {
        return prediction.probability();
    }
}
