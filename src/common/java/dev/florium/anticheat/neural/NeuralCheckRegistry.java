package dev.florium.anticheat.neural;

import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.checks.neural.anchor.AnchorMLCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
import dev.florium.anticheat.checks.neural.xray.XrayMLCheck;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.Material;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Единая регистрация сборщиков: идентификатор, имя модели, класс проверки и схема признаков. */
public final class NeuralCheckRegistry {
    /** Optional state shared between profiles, outside the per-player check instances. */
    public interface Lifecycle {
        default void position(PlayerProfile profile, long receivedAt) { }
        default void frameGap(PlayerProfile profile) { }
        default void boundary(UUID player) { }
        default void retire(UUID player) { }
        default void clear() { }
    }

    public record Definition(
            String id, String modelName, Class<? extends NeuralCheck> check, NeuralSchema schema, boolean custom,
            Function<PlayerProfile, ? extends NeuralCheck> factory,
            Lifecycle lifecycle) {
        public Definition(String id, String modelName, Class<? extends NeuralCheck> check,
                          NeuralSchema schema, boolean custom, Function<PlayerProfile, ? extends NeuralCheck> factory) {
            this(id, modelName, check, schema, custom, factory, null);
        }
    }

    private static final Map<String, Definition> CHECKS = new LinkedHashMap<>();
    private static volatile List<Definition> definitions = List.of();
    private static volatile Lifecycle[] lifecycles = new Lifecycle[0];

    static {
        register(new Definition("aim", "aim-model", AimMLCheck.class, null, false, AimMLCheck::new,
                new AimMLCheck.History()));
        register(new Definition("crystal", "crystal-model", CrystalMLCheck.class, null, false, CrystalMLCheck::new,
                new CrystalMLCheck.History()));
        register("xray", XrayMLCheck.class, XrayMLCheck::new);
        register("anchor", AnchorMLCheck.class, AnchorMLCheck::new);
    }

    private NeuralCheckRegistry() { }

    /** The hot packet path reads an immutable snapshot without locking the registry. */
    public static void position(PlayerProfile profile, long receivedAt) {
        for (var lifecycle : lifecycles) lifecycle.position(profile, receivedAt);
    }

    public static void frameGap(PlayerProfile profile) {
        for (var lifecycle : lifecycles) lifecycle.frameGap(profile);
    }

    public static void boundary(UUID player) {
        if (player == null) {
            return;
        }
        for (var lifecycle : lifecycles) lifecycle.boundary(player);
        PlayerProfile profile = Players.find(player);
        if (profile == null) {
            return;
        }
        for (var check : profile.getChecks()) {
            if (check instanceof NeuralCheck neural) {
                neural.onBoundary();
            }
        }
    }

    public static void retire(UUID player) {
        NeuralRecording.stop(player);
        TrainingPreview.removePlayer(player);
        for (var lifecycle : lifecycles) lifecycle.retire(player);
    }

    public static void shutdown() {
        for (var session : NeuralRecording.progress()) boundary(session.player());
        for (var lifecycle : lifecycles) lifecycle.clear();
        NeuralRecording.stopAll();
        TrainingPreview.clear();
    }

    static void changeRecording(UUID player, String detector, Runnable change) {
        PlayerProfile profile = Players.find(player);
        if (profile != null) {
            for (var check : profile.getChecks()) {
                if (check instanceof NeuralCheck neural && neural.detector().equals(detector)) {
                    synchronized (neural) {
                        try {
                            neural.onRecordingBoundary();
                        } finally {
                            change.run();
                        }
                    }
                    return;
                }
            }
        }
        change.run();
    }

    /** Collector for a detector already defined on the server. No positional replay layout required. */
    public static <T extends NeuralCheck> void register(String id, Class<T> check,
                                Function<PlayerProfile, T> factory) {
        register(new Definition(id, id + "-model", check, null, false, factory));
    }

    /** Register a collector with the standard SaaS model and scoring defaults. */
    public static <T extends NeuralCheck> void register(String id, Class<T> check,
                                Function<PlayerProfile, T> factory,
                                int maximumFrames, String... features) {
        NeuralSchema schema = NeuralSchema.custom(id, maximumFrames, List.of(features));
        register(new Definition(id, id + "-model", check, schema, true, factory));
    }

    public static synchronized Definition find(String id) { return CHECKS.get(id); }

    public static synchronized void register(Definition definition) {
        Objects.requireNonNull(definition);
        Objects.requireNonNull(definition.factory());
        if (!definition.id().matches("[a-z][a-z0-9-]*") || definition.modelName().isBlank()
                || (definition.custom() && definition.schema() == null)
                || (definition.schema() != null && !definition.id().equals(definition.schema().detector()))) {
            throw new IllegalArgumentException("Invalid neural check definition");
        }
        boolean duplicate = CHECKS.containsKey(definition.id()) || CHECKS.values().stream().anyMatch(existing ->
                existing.check().equals(definition.check()) || existing.modelName().equals(definition.modelName()));
        if (duplicate) {
            throw new IllegalArgumentException("Duplicate neural check");
        }
        CHECKS.put(definition.id(), definition);
        lifecycles = CHECKS.values().stream().map(Definition::lifecycle).filter(Objects::nonNull).toArray(Lifecycle[]::new);
        definitions = List.copyOf(CHECKS.values());
    }

    public static List<Definition> all() {
        return definitions;
    }

    public static synchronized Material guiMaterial(String id) {
        Definition definition = CHECKS.get(id);
        if (definition == null) {
            return Material.PAPER;
        }
        var check = Checks.getInstances().get(definition.check());
        return check instanceof NeuralCheck neural ? neural.getGuiMaterial() : Material.PAPER;
    }

    public static synchronized Definition require(String id) {
        Definition definition = CHECKS.get(id);
        if (definition == null) {
            throw new IllegalArgumentException("Unknown neural check: " + id);
        }
        return definition;
    }

    public static CompletableFuture<NeuralCheck.RestoreResult> restore(
            PlayerProfile profile, String id, boolean cheat) {
        require(id);
        if (profile != null) {
            for (var check : profile.getChecks()) {
                if (check instanceof NeuralCheck neural && neural.detector().equals(id)) {
                    return neural.restore(cheat);
                }
            }
        }
        return CompletableFuture.failedFuture(
                new IllegalStateException("Neural history is unavailable for component " + id));
    }
}
