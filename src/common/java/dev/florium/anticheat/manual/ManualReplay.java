package dev.florium.anticheat.manual;

import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.api.neural.NeuralSchema;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable, plugin-local representation of a combat replay waiting for
 * moderator review. It intentionally contains only plain Java values so the
 * plugin does not depend on any SaaS or Millennium classes.
 */
public record ManualReplay(
        int schemaVersion,
        UUID replayId,
        UUID playerId,
        String playerName,
        UUID targetId,
        String targetName,
        long capturedAt,
        long endedAt,
        String worldName,
        List<Frame> frames,
        List<Action> actions,
        List<List<List<Double>>> samples,
        Prediction prediction,
        InventorySnapshot actorInventory,
        String detector,
        String featureSchema
) {

    /** v4 carries Aim v9. v5 carries the same columns with a positive hit marker. */
    public static final int CURRENT_SCHEMA_VERSION = 5;
    static final int LEGACY_SCHEMA_VERSION = 3;

    public NeuralSchema aimSampleSchema(int channels) {
        if (schemaVersion >= 4 && channels == AimCapture.TICK.channels().size()) {
            return schemaVersion >= 5 ? AimCapture.PACKETS : AimCapture.TICK;
        }
        return AimCapture.archivedSchema(channels);
    }

    public NeuralSchema xraySampleSchema() {
        if (!XrayCapture.ROUTE.version().equals(featureSchema)) {
            throw new IllegalArgumentException("Unsupported Xray replay schema");
        }
        return XrayCapture.ROUTE;
    }

    public ManualReplay(int schemaVersion, UUID replayId, UUID playerId, String playerName,
                        UUID targetId, String targetName, long capturedAt, long endedAt, String worldName,
                        List<Frame> frames, List<Action> actions, List<List<List<Double>>> samples,
                        Prediction prediction, InventorySnapshot inventory, String detector) {
        this(schemaVersion, replayId, playerId, playerName, targetId, targetName, capturedAt, endedAt, worldName,
                frames, actions, samples, prediction, inventory, detector, null);
    }

    public ManualReplay {
        detector = detector == null ? "aim" : detector;
        if (!detector.matches("[a-z][a-z0-9-]*")) throw new IllegalArgumentException("Invalid replay detector");
        Objects.requireNonNull(replayId, "replayId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(playerName, "playerName");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(targetName, "targetName");
        Objects.requireNonNull(worldName, "worldName");
        Objects.requireNonNull(frames, "frames");
        Objects.requireNonNull(actions, "actions");
        Objects.requireNonNull(samples, "samples");
        Objects.requireNonNull(prediction, "prediction");
        actorInventory = actorInventory == null
                ? InventorySnapshot.empty() : actorInventory;
        frames = List.copyOf(frames);
        actions = List.copyOf(actions);
        samples = immutableSamples(samples);
    }

    public ManualReplay(int schemaVersion, UUID replayId, UUID playerId, String playerName,
                        UUID targetId, String targetName, long capturedAt, long endedAt, String worldName,
                        List<Frame> frames, List<Action> actions, List<List<List<Double>>> samples,
                        Prediction prediction, InventorySnapshot inventory) {
        this(schemaVersion,replayId,playerId,playerName,targetId,targetName,capturedAt,endedAt,worldName,
                frames,actions,samples,prediction,inventory,"aim");
    }

    /** Compatibility constructor for schema 1/2 replays and callers. */
    public ManualReplay(
            int schemaVersion, UUID replayId, UUID playerId,
            String playerName, UUID targetId, String targetName,
            long capturedAt, long endedAt, String worldName,
            List<Frame> frames, List<Action> actions,
            List<List<List<Double>>> samples, Prediction prediction
    ) {
        this(schemaVersion, replayId, playerId, playerName, targetId,
                targetName, capturedAt, endedAt, worldName, frames, actions,
                samples, prediction, InventorySnapshot.empty());
    }

    private static List<List<List<Double>>> immutableSamples(
            List<List<List<Double>>> source
    ) {
        List<List<List<Double>>> result =
                new ArrayList<>(source.size());
        for (List<List<Double>> sample : source) {
            Objects.requireNonNull(sample, "sample");
            List<List<Double>> channels =
                    new ArrayList<>(sample.size());
            for (List<Double> channel : sample) {
                Objects.requireNonNull(channel, "channel");
                channels.add(List.copyOf(channel));
            }
            result.add(List.copyOf(channels));
        }
        return List.copyOf(result);
    }

    public record Snapshot(
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            boolean onGround,
            boolean sprinting,
            boolean sneaking,
            boolean gliding,
            boolean flying,
            boolean swimming,
            int heldSlot,
            EquipmentSnapshot equipment
    ) {
        public Snapshot {
            if (!Double.isFinite(x)
                    || !Double.isFinite(y)
                    || !Double.isFinite(z)
                    || !Float.isFinite(yaw)
                    || !Float.isFinite(pitch)) {
                throw new IllegalArgumentException(
                        "Snapshot values must be finite");
            }
            heldSlot = Math.max(0, Math.min(8, heldSlot));
            equipment = equipment == null
                    ? EquipmentSnapshot.empty() : equipment;
        }

        /** Compatibility constructor for schema 1/2 snapshots. */
        public Snapshot(
                double x, double y, double z, float yaw, float pitch,
                boolean onGround, boolean sprinting, boolean sneaking
        ) {
            this(x, y, z, yaw, pitch, onGround, sprinting, sneaking,
                    false, false, false, 0, EquipmentSnapshot.empty());
        }
    }

    public record EquipmentSnapshot(
            String mainHand,
            String offHand,
            String helmet,
            String chestplate,
            String leggings,
            String boots
    ) {
        public EquipmentSnapshot {
            mainHand = safeItem(mainHand);
            offHand = safeItem(offHand);
            helmet = safeItem(helmet);
            chestplate = safeItem(chestplate);
            leggings = safeItem(leggings);
            boots = safeItem(boots);
        }

        public static EquipmentSnapshot empty() {
            return new EquipmentSnapshot("", "", "", "", "", "");
        }

        private static String safeItem(String value) {
            return value == null ? "" : value;
        }
    }

    public record InventorySnapshot(List<InventoryItem> items, int heldSlot) {
        public InventorySnapshot {
            items = items == null ? List.of() : List.copyOf(items);
            heldSlot = Math.max(0, Math.min(8, heldSlot));
        }

        public static InventorySnapshot empty() {
            return new InventorySnapshot(List.of(), 0);
        }
    }

    public record InventoryItem(int slot, String item) {
        public InventoryItem {
            if (slot < 0) {
                throw new IllegalArgumentException("Inventory slot is negative");
            }
            item = item == null ? "" : item;
        }
    }

    public record Frame(
            long offsetMillis,
            Snapshot actor,
            Snapshot target
    ) {
        public Frame {
            if (offsetMillis < 0L) {
                throw new IllegalArgumentException(
                        "Frame offset must not be negative");
            }
            Objects.requireNonNull(actor, "actor");
        }
    }

    public record Action(
            long offsetMillis,
            ActionType type,
            ActionOutcome outcome,
            UUID targetId,
            boolean critical
    ) {
        public Action(long offsetMillis, ActionType type, ActionOutcome outcome, UUID targetId) {
            this(offsetMillis, type, outcome, targetId, false);
        }

        public Action {
            if (offsetMillis < 0L) {
                throw new IllegalArgumentException(
                        "Action offset must not be negative");
            }
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    public enum ActionType {
        SWING,
        ATTACK,
        HIT
    }

    public enum ActionOutcome {
        NONE,
        HIT,
        MISS,
        UNCONFIRMED
    }

    public ManualReplay withInventory(InventorySnapshot inventory) {
        return new ManualReplay(schemaVersion, replayId, playerId, playerName, targetId, targetName,
                capturedAt, endedAt, worldName, frames, actions, samples, prediction, inventory, detector, featureSchema);
    }

    public ManualReplay withPrediction(Prediction result) {
        return new ManualReplay(schemaVersion, replayId, playerId, playerName, targetId, targetName,
                capturedAt, endedAt, worldName, frames, actions, samples, result, actorInventory,
                detector, featureSchema);
    }

    /**
     * Aggregate of the inference results observed while the replay was
     * captured. A zero count deliberately yields SKIP rather than silently
     * treating an unavailable model as LEGIT.
     */
    public record Prediction(
            int count,
            double average,
            double maximum,
            double threshold
    ) {
        public Prediction {
            if (count < 0) {
                throw new IllegalArgumentException(
                        "Prediction count must not be negative");
            }
            requireProbability(average, "average");
            requireProbability(maximum, "maximum");
            requireProbability(threshold, "threshold");
            if (count > 0 && maximum < average) {
                throw new IllegalArgumentException(
                        "Prediction maximum must not be below average");
            }
        }

        public static Prediction empty() {
            return new Prediction(0, 0.0D, 0.0D, 1.0D);
        }

        public ManualLabel suggestion() {
            if (count == 0) {
                return ManualLabel.SKIP;
            }
            return average >= threshold
                    ? ManualLabel.CHEAT
                    : ManualLabel.LEGIT;
        }

        public double probability() {
            return count == 0 ? 0.0D : average;
        }

        private static void requireProbability(
                double value, String name) {
            if (!Double.isFinite(value)
                    || value < 0.0D
                    || value > 1.0D) {
                throw new IllegalArgumentException(
                        "Prediction " + name
                                + " must be between 0 and 1");
            }
        }
    }
}
