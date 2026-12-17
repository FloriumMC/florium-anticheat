package dev.florium.anticheat.utils.config;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.Checks;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

public class Translation {
    private static volatile Map<String, String> values = Map.of();
    public static void loadConfig() {
        JavaPlugin plugin = FloriumAC.getInstance();
        File file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) {
            plugin.getLogger().severe(
                    "messages.yml is missing and could not be created");
            values = Map.of();
            return;
        }
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
        var loaded = new HashMap<String, String>();
        for (String k : cfg.getKeys(true)) {
            if (cfg.isString(k)) {
                loaded.put(k, cfg.getString(k));
            }
        }
        values = Map.copyOf(loaded);
    }
    public static String get(String key) {
        return get(key, null);
    }
    public static String get(String key, String defaultValue) {
        return Checks.getPluginConfig().message(key, values.getOrDefault(key, defaultValue));
    }

    public static String format(String key, String... replacements) {
        String message = get(key, "<red>Missing message: " + key);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            message = message.replace("%" + replacements[i] + "%",
                    replacements[i + 1] == null ? "" : replacements[i + 1]);
        }
        return message;
    }
}
