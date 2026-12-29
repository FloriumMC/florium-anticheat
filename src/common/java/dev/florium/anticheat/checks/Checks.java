package dev.florium.anticheat.checks;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.config.CheckAction;
import dev.florium.anticheat.api.config.PluginConfig;
import dev.florium.anticheat.api.config.ServerReport.Rule;
import dev.florium.anticheat.api.config.ServerReport;
import dev.florium.anticheat.checks.combat.aim.AimGcdCheck;
import dev.florium.anticheat.checks.combat.attack.CriticalStepCheck;
import dev.florium.anticheat.checks.combat.attack.HitboxesCheck;
import dev.florium.anticheat.checks.combat.attack.WallAttackCheck;
import dev.florium.anticheat.checks.movement.BaritoneCheck;
import dev.florium.anticheat.checks.movement.GhostBlockCheck;
import dev.florium.anticheat.checks.movement.NoDelayCheck;
import dev.florium.anticheat.checks.network.*;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.MessageUtils;
import lombok.Getter;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;

@UtilityClass
public class Checks {
    @Getter
    private final List<Function<PlayerProfile, Check>> factories = createFactories();
    @Getter
    private final Map<Class<? extends Check>, Check> instances = new ConcurrentHashMap<>();

    private List<Function<PlayerProfile, Check>> createFactories() {
        List<Function<PlayerProfile, Check>> result = new ArrayList<>();
        result.addAll(List.of(
                BaritoneCheck::new,
                SprintTimingCheck::new,
                WallAttackCheck::new,
                TimerCheck::new,
//                InventoryMovementCheck::new,
                TickSwapCheck::new,
                AntibotCheck::new,
//                InteractCheck::new,
                AimGcdCheck::new,
                GhostBlockCheck::new,
                CriticalStepCheck::new,
                HitboxesCheck::new,
                NoDelayCheck::new
//                PredictionCheck::new
        ));
        for (var definition : NeuralCheckRegistry.all()) {
            result.add(definition.factory()::apply);
        }
        return List.copyOf(result);
    }

    private final Map<String, Rule> localRules = new HashMap<>();
    private Map<String, Rule> webRules = Map.of();
    private final Map<String, LongAdder> detections = new ConcurrentHashMap<>();
    private long appliedVersion;
    private List<String> allowedCommands = CheckAction.DEFAULT_COMMANDS;
    @Getter
    private volatile PluginConfig pluginConfig = PluginConfig.LOCAL;

    @SneakyThrows
    public synchronized void init() {
        instances.clear();
        localRules.clear();
        webRules = Map.of();
        pluginConfig = PluginConfig.LOCAL;
        appliedVersion = 0;
        JavaPlugin plugin = FloriumAC.getInstance();
        allowedCommands = webCommands(plugin);
        File file = new File(plugin.getDataFolder(), "checks.yml");
        YamlConfiguration cfg = new YamlConfiguration();
        if (file.exists()) {
            cfg.load(file);
            var backup = file.toPath().resolveSibling("checks.before-actions.yml");
            if (!Files.exists(backup) && cfg.getKeys(false).stream().anyMatch(key ->
                    cfg.contains(key + ".commands") || cfg.contains(key + ".alert-webhook")))
                Files.copy(file.toPath(), backup);
        }

        for (var factory : factories) {
            Check check = factory.apply(null);
            MessageUtils.log("initializing -> " + check.name, NamedTextColor.AQUA);
            CheckConfig.load(check, cfg, allowedCommands, plugin.getLogger());
            if (ServerCompatibility.get().supportsSimulation()) {
                CheckConfig.describe(cfg, check.label);
            }
            registerLocalRule(check);
            instances.put(check.getClass(), check);
        }
        cfg.save(file);

        for (PlayerProfile profile
                : Players.all()) {
            profile.reloadChecks();
        }
    }

    public static final class ManagedModelException extends IllegalStateException {
        private ManagedModelException() {
            super("This model is managed in the Florium panel. Select checks.yml there to change it in game.");
        }
    }

    public synchronized void selectModel(Class<? extends NeuralCheck> type, String model)
            throws IOException, InvalidConfigurationException {
        if (!(instances.get(type) instanceof NeuralCheck check)) {
            throw new IllegalStateException("Neural check is unavailable");
        }
        Rule managed = webRules.get(check.label);
        if (managed != null && managed.model() != null) throw new ManagedModelException();
        var file = new File(FloriumAC.getInstance().getDataFolder(), "checks.yml").toPath();
        var config = new YamlConfiguration();
        config.load(file.toFile());
        config.set(check.label + ".model", model);
        var temporary = Files.createTempFile(file.getParent(), "checks-", ".tmp");
        try {
            config.save(temporary.toFile());
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }

        var parameters = new HashMap<>(check.getConfig());
        parameters.put("model", model);
        check.applyConfig(parameters);
        localRules.computeIfPresent(check.label, (id, rule) -> rule.withModel(check.model()));
        for (PlayerProfile profile : Players.all()) {
            profile.reloadChecks(type);
        }
    }

    private List<String> webCommands(JavaPlugin plugin) {
        var config = plugin.getConfig();
        var names = config.contains("web-commands") ? config.getStringList("web-commands") : CheckAction.DEFAULT_COMMANDS;
        var templates = config.contains("web-command-templates", true)
                ? config.getStringList("web-command-templates")
                : names.equals(CheckAction.DEFAULT_COMMANDS) ? List.of(CheckAction.SHAME_BAN) : List.<String>of();
        var result = new LinkedHashSet<String>();
        for (String name : names) {
            if (CheckAction.DEFAULT_COMMANDS.contains(name)) result.add(name);
            else plugin.getLogger().warning("Use an exact web-command-templates entry for " + name);
        }
        for (String template : templates) {
            try {
                var action = CheckAction.parse("[punish] " + template);
                if (!action.safeForWeb() || CheckAction.DEFAULT_COMMANDS.contains(action.command())
                        || action.command().length() > 480) throw new IllegalArgumentException();
                result.add(action.command());
            } catch (IllegalArgumentException invalid) {
                plugin.getLogger().warning("Ignored unsafe or invalid web-command-templates entry");
            }
        }
        return List.copyOf(result);
    }

    void registerLocalRule(Check check) {
        if (check.definition == null) check.definition = CheckConfig.definition(check);
        localRules.put(check.label, rule(check));
    }

    private Rule rule(Check check) {
        var parameters = new TreeMap<String, Object>();
        for (String key : check.definition.parameters().keySet()) {
            parameters.put(key, check.getConfig().get(key));
        }
        return new Rule(check.enabled, Math.max(-1, check.vlLimit), Math.clamp(check.decreaseDamage, 0, 100),
                check.actions, check instanceof NeuralCheck neural ? neural.flagBufferLimit() : null,
                check instanceof NeuralCheck neural ? neural.model() : null, parameters);
    }

    public void detected(String id) {
        detections.computeIfAbsent(id, ignored -> new LongAdder()).increment();
    }

    public synchronized ServerReport report(int online, int capacity, double tps) {
        Map<String, ServerReport.Check> snapshot = new TreeMap<>();
        for (var check : instances.values()) {
            Rule local = localRules.get(check.label);
            if (local == null) continue;
            var count = detections.get(check.label);
            snapshot.put(check.label, new ServerReport.Check(count == null ? 0 : count.sum(), rule(check), local.model(), check.definition));
        }
        var runtime = Runtime.getRuntime();
        return new ServerReport(online, capacity, tps, java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 1000,
                (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20, appliedVersion, snapshot, allowedCommands);
    }

    /** Apply on the global scheduler, preserving local commands and detector-specific parameters. */
    public synchronized void applySettings(ServerReport.Settings settings) {
        if (settings.version() == appliedVersion) return;
        for (var check : instances.values()) {
            Rule local = localRules.get(check.label);
            if (local == null) continue;
            Rule remote = settings.rules().get(check.label);
            Rule next = remote == null ? local : remote;
            if (remote != null) {
                // Old panel settings may omit new options or refer to a different plugin version.
                var merged = new HashMap<>(local.options());
                check.definition.parameters().forEach((key, parameter) -> {
                    Object value = remote.options().get(key);
                    if (parameter.accepts(value)) merged.put(key, value);
                });
                next = remote.withParameters(merged);
            }
            if (next.model() == null && local.model() != null) next = next.withModel(local.model());
            if (next.equals(rule(check)) && !next.actions().contains("[local]")) continue;
            var params = new HashMap<>(check.getConfig());
            params.putAll(next.options());
            check.setActions(next.actions(), allowedCommands, remote == null);
            check.enabled = next.enabled();
            check.vlLimit = next.vlLimit();
            check.decreaseDamage = next.decreaseDamage();
            params.put("enabled", check.enabled);
            params.put("vl-limit", check.vlLimit);
            params.put("decrease-damage", check.decreaseDamage);
            params.put("actions", check.actions);
            if (next.bufferLimit() != null) params.put("buffer_limit", next.bufferLimit());
            if (check instanceof NeuralCheck) params.put("model", next.model());
            check.applyConfig(params);
            for (var profile : Players.all()) profile.reloadChecks(check.getClass());
        }
        PluginConfig next = settings.config();
        if (pluginConfig.suppression().equals(next.suppression())) {
            // Keep active timers when only the messages or check settings change.
            next = new PluginConfig(next.language(), next.messages(), pluginConfig.suppression());
        } else {
            for (var profile : Players.all()) profile.damageCutter = 0;
        }
        pluginConfig = next;
        webRules = settings.rules();
        appliedVersion = settings.version();
    }

    public void shutdown() {
        webRules = Map.of();
        pluginConfig = PluginConfig.LOCAL;
        appliedVersion = 0;
        detections.clear();
        localRules.clear();
        instances.clear();
    }
}
