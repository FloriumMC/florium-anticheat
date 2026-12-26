package dev.florium.anticheat.api.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Aggregate metrics only. Private commands, webhook URLs and player identifiers stay on the server. */
public record ServerReport(int online, int capacity, double tps, long uptimeSeconds, long heapMiB,
                           long maxHeapMiB, long appliedVersion, Map<String, Check> checks, List<String> allowedCommands) {
    public ServerReport {
        if (online < 0 || capacity < 0 || !Double.isFinite(tps) || tps < 0 || tps > 20
                || uptimeSeconds < 0 || heapMiB < 0 || maxHeapMiB < 0 || checks == null || checks.size() > 256) {
            throw new IllegalArgumentException("Invalid server metrics");
        }
        allowedCommands = allowedCommands == null ? CheckAction.DEFAULT_COMMANDS : List.copyOf(allowedCommands);
        checks = Map.copyOf(checks);
        for (String id : checks.keySet()) {
            if (!id.matches("[A-Za-z0-9._-]{1,128}")) throw new IllegalArgumentException("Invalid check ID");
        }
    }

    public record Check(long detections, Rule rule, String localModel, Definition definition) {
        public Check(long detections, Rule rule, String localModel) {
            this(detections, rule, localModel, null);
        }

        public Check(long detections, Rule rule) {
            this(detections, rule, null);
        }

        public Check {
            if (detections < 0 || rule == null) throw new IllegalArgumentException("Invalid check");
            if (localModel != null && (rule.model() == null || !validModel(localModel)))
                throw new IllegalArgumentException("Invalid local model");
            if (definition != null) definition.validate(rule);
        }
    }

    public record Definition(String name, String category, String description, Map<String, Parameter> parameters) {
        public Definition {
            parameters = Map.copyOf(parameters);
            if (name == null || category == null || description == null || parameters.size() > 64)
                throw new IllegalArgumentException("Invalid check definition");
        }

        public void validate(Rule rule) {
            rule.options().forEach((key, value) -> {
                var parameter = parameters.get(key);
                if (parameter == null || !parameter.accepts(value))
                    throw new IllegalArgumentException("Invalid check parameter: " + key);
            });
        }
    }

    public record Parameter(String label, Kind kind, Double min, Double max) {
        public enum Kind { BOOLEAN, INTEGER, NUMBER, TEXT, STRINGS }

        public boolean accepts(Object value) {
            return switch (kind) {
                case BOOLEAN -> value instanceof Boolean;
                case INTEGER, NUMBER -> value instanceof Number number && Double.isFinite(number.doubleValue())
                        && (kind != Kind.INTEGER || number.doubleValue() == number.intValue())
                        && (min == null || number.doubleValue() >= min) && (max == null || number.doubleValue() <= max);
                case TEXT -> validText(value);
                case STRINGS -> value instanceof List<?> list && list.size() <= 256
                        && list.stream().allMatch(Parameter::validText);
            };
        }

        private static boolean validText(Object value) {
            return value instanceof String text && text.length() <= 512 && text.chars().noneMatch(Character::isISOControl);
        }
    }

    private static boolean validModel(String model) {
        return !model.isBlank() && model.length() <= 251 && model.equals(model.strip())
                && model.chars().noneMatch(Character::isISOControl);
    }

    /** Reports carry the effective model. A null model in web settings inherits checks.yml. */
    public record Rule(boolean enabled, int vlLimit, int decreaseDamage, List<String> actions, Double bufferLimit,
                       String model, Map<String, Object> parameters) {
        public Rule(boolean enabled, int vlLimit, int decreaseDamage, List<String> actions, Double bufferLimit, String model) {
            this(enabled, vlLimit, decreaseDamage, actions, bufferLimit, model, null);
        }

        public Rule(boolean enabled, int vlLimit, int decreaseDamage, List<String> actions, Double bufferLimit) {
            this(enabled, vlLimit, decreaseDamage, actions, bufferLimit, null);
        }

        public Rule withModel(String id) {
            return new Rule(enabled, vlLimit, decreaseDamage, actions, bufferLimit, id, parameters);
        }

        public Map<String, Object> options() {
            return parameters == null ? Map.of() : parameters;
        }

        public Rule withParameters(Map<String, Object> values) {
            return new Rule(enabled, vlLimit, decreaseDamage, actions, bufferLimit, model, values);
        }

        public Rule {
            // Omit absent parameters on the wire so old reports still round-trip exactly.
            if (parameters != null) {
                if (parameters.size() > 64) throw new IllegalArgumentException("Too many check parameters");
                var copy = new HashMap<String, Object>();
                parameters.forEach((key, value) -> {
                    if (!key.matches("[a-zA-Z][a-zA-Z0-9_.-]{0,63}"))
                        throw new IllegalArgumentException("Invalid parameter key");
                    if (value instanceof List<?> list) value = List.copyOf(list);
                    // Gson reads numbers in Object maps as doubles.
                    if (value instanceof Number n && n.doubleValue() == n.intValue()) value = n.intValue();
                    copy.put(key, value);
                });
                parameters = copy.isEmpty() ? null : Map.copyOf(copy);
            }
            if (model != null && (bufferLimit == null || !validModel(model))) {
                throw new IllegalArgumentException("Invalid neural model");
            }
            actions = List.copyOf(actions);
            if (actions.size() > 64 || java.util.Collections.frequency(actions, "[local]") > 1)
                throw new IllegalArgumentException("Invalid action count");
            actions.forEach(CheckAction::parse);
            if (vlLimit < -1 || decreaseDamage < 0 || decreaseDamage > 100
                    || bufferLimit != null && (!Double.isFinite(bufferLimit) || bufferLimit <= 0)) {
                throw new IllegalArgumentException("Invalid check settings");
            }
        }
    }

    public record Settings(long version, Map<String, Rule> rules, PluginConfig config) {
        public Settings(long version, Map<String, Rule> rules) {
            this(version, rules, PluginConfig.LOCAL);
        }

        public Settings {
            if (config == null) config = PluginConfig.LOCAL;
            rules = Map.copyOf(rules);
        }
    }
}
