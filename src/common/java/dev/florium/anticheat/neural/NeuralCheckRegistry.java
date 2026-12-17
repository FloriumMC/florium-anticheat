package dev.florium.anticheat.neural;

import dev.florium.anticheat.api.neural.NeuralSchema;
import dev.florium.anticheat.api.neural.NeuralSchemas;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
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
    public record Definition(
            String id, String modelName, Class<? extends NeuralCheck> check, NeuralSchema schema, boolean custom,
            Function<PlayerProfile, ? extends NeuralCheck> factory) { }

    private static final Map<String, Definition> CHECKS = new LinkedHashMap<>();

    static {
        register(new Definition("aim", "aim-model", AimMLCheck.class, NeuralSchemas.AIM, false, AimMLCheck::new));
        register(new Definition("crystal", "crystal-model", CrystalMLCheck.class, NeuralSchemas.CRYSTAL, false, CrystalMLCheck::new));
        register(new Definition("xray", "xray-model", XrayMLCheck.class, NeuralSchemas.XRAY, false, XrayMLCheck::new));
    }

    private NeuralCheckRegistry() { }

    public static void boundary(UUID player) {
        if (player == null) {
            return;
        }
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
    public static void register(String id, Class<? extends NeuralCheck> check,
                                Function<PlayerProfile, ? extends NeuralCheck> factory) {
        register(new Definition(id, id + "-model", check, null, false, factory));
    }

    /** Register a collector with the standard SaaS model and scoring defaults. */
    public static void register(String id, Class<? extends NeuralCheck> check,
                                Function<PlayerProfile, ? extends NeuralCheck> factory,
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
    }

    public static synchronized List<Definition> all() {
        return List.copyOf(CHECKS.values());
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
