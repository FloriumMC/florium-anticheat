package dev.florium.anticheat.api.config;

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

    public record Check(long detections, Rule rule, String localModel) {
        public Check(long detections, Rule rule) {
            this(detections, rule, null);
        }

        public Check {
            if (detections < 0 || rule == null) throw new IllegalArgumentException("Invalid check");
            if (localModel != null && (rule.model() == null || !validModel(localModel)))
                throw new IllegalArgumentException("Invalid local model");
        }
    }

    private static boolean validModel(String model) {
        return !model.isBlank() && model.length() <= 251 && model.equals(model.strip())
                && model.chars().noneMatch(Character::isISOControl);
    }

    /** Reports carry the effective model. A null model in web settings inherits checks.yml. */
    public record Rule(boolean enabled, int vlLimit, int decreaseDamage, List<String> actions, Double bufferLimit,
                       String model) {
        public Rule(boolean enabled, int vlLimit, int decreaseDamage, List<String> actions, Double bufferLimit) {
            this(enabled, vlLimit, decreaseDamage, actions, bufferLimit, null);
        }

        public Rule withModel(String id) {
            return new Rule(enabled, vlLimit, decreaseDamage, actions, bufferLimit, id);
        }

        public Rule {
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
