package dev.florium.anticheat.checks;

import dev.florium.anticheat.api.config.CheckAction;
import dev.florium.anticheat.api.config.ServerReport;
import dev.florium.anticheat.api.config.ServerReport.Parameter;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

final class CheckConfig {
    private CheckConfig() {}

    // Discover only constructor defaults, never arbitrary keys or private actions from YAML.
    static ServerReport.Definition definition(Check check) {
        var fields = new TreeMap<String, Parameter>();
        check.getConfig().forEach((key, value) -> {
            if (key.equals("buffer_limit") || key.equals("model")) return;
            var kind = switch (value) {
                case Boolean ignored -> Parameter.Kind.BOOLEAN;
                case Integer ignored -> Parameter.Kind.INTEGER;
                case Number ignored -> Parameter.Kind.NUMBER;
                case String ignored -> Parameter.Kind.TEXT;
                case List<?> ignored -> Parameter.Kind.STRINGS;
                default -> null;
            };
            if (kind == null) return;
            var field = check.settingDetails.getOrDefault(key, new Parameter(key, kind, null, null));
            if (field.accepts(value)) fields.put(key, field);
        });
        return new ServerReport.Definition(check.name, check.category.name(), check.desc, fields);
    }

    static void load(Check check, YamlConfiguration cfg, List<String> allowedCommands, Logger logger) {
        check.definition = definition(check);
        ConfigurationSection section = cfg.getConfigurationSection(check.label);
        if (section == null) {
            section = cfg.createSection(check.label);
        }

        var defaults = new TreeMap<>(check.getConfig());
        defaults.put("enabled", true);
        defaults.put("decrease-damage", 0);
        defaults.put("vl-limit", -1);
        if (check instanceof NeuralCheck) {
            defaults.putIfAbsent("model", "default");
        }

        List<String> actions = loadActions(section, logger);
        check.setLocalActions(actions, allowedCommands);
        Map<String, Object> settings = new HashMap<>();
        for (var entry : defaults.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> values) {
                ConfigurationSection child = section.getConfigurationSection(key);
                if (child == null) {
                    child = section.createSection(key, values);
                }
                settings.put(key, child.getValues(false));
            } else {
                if (!section.contains(key)) {
                    section.set(key, entry.getValue());
                }
                Object value = section.get(key);
                var field = check.definition.parameters().get(key);
                if (field != null && !field.accepts(value)) {
                    logger.warning("Invalid checks.yml parameter " + check.label + "." + key + ", using default");
                    value = entry.getValue();
                }
                settings.put(key, value);
            }
        }
        settings.put("actions", actions);
        check.enabled = section.getBoolean("enabled", true);
        check.decreaseDamage = section.getInt("decrease-damage", 0);
        check.vlLimit = section.getInt("vl-limit", -1);
        check.applyConfig(settings);
    }

    static void describe(YamlConfiguration cfg, String sectionName) {
        cfg.setComments(sectionName + ".decrease-damage", List.of("decrease damage per alert in percentages (0..100) (0 - disabled)", "it will be automatically decreased (1 per hit)"));
        cfg.setComments(sectionName + ".vl-limit", List.of("VL threshold for [punish] only, -1 disables it"));
        cfg.setComments(sectionName + ".actions", List.of("First flag:interval [action], interval 0 = once",
                "1:1 [alert], 5:5 [webhook], 1:1 [log], 3:1 [proxy], 10:0 [console] kick %player%"));
    }

    static List<String> loadActions(ConfigurationSection section, Logger logger) {
        boolean legacy = !section.contains("actions");
        String source = legacy ? "commands" : "actions";
        List<String> lines = section.isString(source)
                ? List.of(section.getString(source)) : section.getStringList(source);
        if (legacy) lines = CheckAction.migrate(section.getBoolean("alert-webhook"), lines);
        var valid = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i++) {
            try {
                String line = lines.get(i).strip();
                if (CheckAction.parse(line).type().equals("local")) throw new IllegalArgumentException();
                valid.add(line);
            } catch (IllegalArgumentException invalid) {
                logger.warning("Invalid action in checks.yml: " + section.getName() + " #" + (i + 1));
            }
        }
        if (valid.size() == lines.size()) {
            if (legacy) section.set("actions", valid);
            section.set("commands", null);
            section.set("alert-webhook", null);
        }
        return valid;
    }
}
