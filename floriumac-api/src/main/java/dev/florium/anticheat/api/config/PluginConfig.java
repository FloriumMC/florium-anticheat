package dev.florium.anticheat.api.config;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Only display strings and bounded gameplay options can cross the web boundary. */
public record PluginConfig(String language, Map<String, String> messages, Suppression suppression) {
    public enum Mode { LOCAL, OFF, CUSTOM }
    public enum Shuffle { NONE, HOTBAR, INVENTORY }

    public record Stage(int flags, int seconds, int damageCut, int vulnerability,
                        Shuffle shuffle, boolean switchSlot) {
        public Stage {
            if (flags < 1 || flags > 1000 || seconds < 1 || seconds > 120 || damageCut < 0 || damageCut > 100
                    || vulnerability < 0 || vulnerability > 100 || shuffle == null)
                throw new IllegalArgumentException("Invalid suppression stage");
        }

        private boolean hasEffect() {
            return damageCut > 0 || vulnerability > 0 || shuffle != Shuffle.NONE || switchSlot;
        }
    }

    public record Suppression(Mode mode, int resetSeconds, boolean repeatLast, List<String> checks, List<Stage> stages) {
        public Suppression {
            stages = List.copyOf(stages);
            checks = List.copyOf(checks);
            if (checks.size() > 256 || checks.stream().anyMatch(id -> !id.matches("[A-Za-z0-9._-]{1,128}")))
                throw new IllegalArgumentException("Invalid check selection");
            if (mode == null || resetSeconds < 5 || resetSeconds > 600 || stages.size() > 10
                    || mode == Mode.CUSTOM && stages.isEmpty()) throw new IllegalArgumentException("Invalid suppression");
            int last = 0;
            for (Stage stage : stages) {
                if (stage.flags <= last) throw new IllegalArgumentException("Unordered stages");
                last = stage.flags;
            }
            // Old configs may contain stages whose only effect was a sprint reset.
            // Never transfer repetition to a different stage or enable local damage penalties.
            if (!stages.isEmpty() && !stages.getLast().hasEffect()) repeatLast = false;
            stages = stages.stream().filter(Stage::hasEffect).toList();
            if (mode == Mode.CUSTOM && stages.isEmpty()) mode = Mode.OFF;
        }
    }

    public static final PluginConfig LOCAL = new PluginConfig("local", Map.of(),
            new Suppression(Mode.LOCAL, 60, false, List.of(), List.of()));
    public static final Map<String, Map<String, String>> LANGUAGES = Map.of("en", load("en"), "ru", load("ru"));
    private static final Pattern TAG = Pattern.compile("<[^<>]*>");
    private static final Pattern VARIABLE = Pattern.compile("%[a-z_]+%");

    public PluginConfig {
        if (!Set.of("local", "en", "ru").contains(language) || suppression == null)
            throw new IllegalArgumentException("Invalid plugin configuration");
        messages = Map.copyOf(messages);
        messages.forEach(PluginConfig::validate);
    }

    public String message(String key, String fallback) {
        String custom = messages.get(key);
        if (custom != null) return custom;
        return language.equals("local") ? fallback : LANGUAGES.get(language).getOrDefault(key, fallback);
    }

    private static void validate(String key, String value) {
        String source = LANGUAGES.get("en").get(key);
        if (source == null || value.length() > 512 || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid message");
        var vars = VARIABLE.matcher(value);
        while (vars.find()) if (!source.contains(vars.group())) throw new IllegalArgumentException("Unknown variable");
        String plain = VARIABLE.matcher(value).replaceAll("");
        if (plain.matches(".*%[^%]+%.*")) throw new IllegalArgumentException("Unsupported placeholder");
        var tags = TAG.matcher(value);
        while (tags.find()) {
            String tag = tags.group();
            if (!source.contains(tag) && !LANGUAGES.get("ru").get(key).contains(tag)
                    && !tag.matches("</?(?:#[0-9a-fA-F]{6}|b|i|u|white|gray|red|green|yellow|gold|reset)>"))
                throw new IllegalArgumentException("Unsupported tag");
        }
        if (TAG.matcher(value).replaceAll("").contains("<")) throw new IllegalArgumentException("Incomplete tag");
    }

    private static Map<String, String> load(String language) {
        Properties data = new Properties();
        try (var reader = new InputStreamReader(Objects.requireNonNull(PluginConfig.class
                .getResourceAsStream("/florium-" + language + ".properties")), StandardCharsets.UTF_8)) {
            data.load(reader);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
        var result = new TreeMap<String,String>();
        data.stringPropertyNames().forEach(key -> result.put(key, data.getProperty(key)));
        return Collections.unmodifiableMap(result);
    }
}
