package dev.florium.anticheat.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;

/** Migrates config.yml to the template bundled with the current plugin. */
public final class ConfigUpdater {

    private ConfigUpdater() {
    }

    public static boolean update(JavaPlugin plugin) {
        return update(plugin, "config.yml", "config-version");
    }

    public static boolean update(
            JavaPlugin plugin, String resourceName, String versionKey
    ) {
        File configFile = new File(plugin.getDataFolder(), resourceName);
        try (InputStream stream = ConfigUpdater.class
                .getResourceAsStream("/" + resourceName)) {
            if (stream == null) {
                plugin.getLogger().severe("Bundled " + resourceName
                        + " is missing from the core JAR");
                return false;
            }

            YamlConfiguration template = new YamlConfiguration();
            if (dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
                template.options().parseComments(true);
            }
            template.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            int targetVersion = template.getInt(versionKey, 1);

            if (targetVersion <= 0) {
                plugin.getLogger().severe("Bundled " + resourceName
                        + " has no valid " + versionKey);
                return false;
            }
            if (!configFile.isFile()) {
                Files.createDirectories(plugin.getDataFolder().toPath());
                template.save(configFile);
                if ("config.yml".equals(resourceName)) {
                    plugin.reloadConfig();
                }
                plugin.getLogger().info("Created " + resourceName
                        + " from core defaults (version " + targetVersion + ")");
                return true;
            }

            YamlConfiguration current =
                    YamlConfiguration.loadConfiguration(configFile);
            int currentVersion = current.getInt(versionKey, 0);
            if (currentVersion == targetVersion) {
                return false;
            }
            if (currentVersion > targetVersion) {
                plugin.getLogger().warning(
                        resourceName + " has version " + currentVersion
                                + ", but this core only supports version "
                                + targetVersion + "; leaving it unchanged"
                );
                return false;
            }

            File backup = nextBackupFile(
                    plugin.getDataFolder(), resourceName, currentVersion);
            Files.copy(
                    configFile.toPath(),
                    backup.toPath(),
                    StandardCopyOption.COPY_ATTRIBUTES
            );

            // The template owns the schema. Preserve configured values only
            // for leaves that still exist in it; otherwise removed keys and
            // obsolete sections would leak into every regenerated config.
            mergeKnownValues(template, current, versionKey);
            // Do not start sending to a previously disabled destination on upgrade.
            if ("config.yml".equals(resourceName) && !current.getBoolean("discord.enabled", true)) {
                template.set("discord.url", "");
            }
            template.set(versionKey, targetVersion);
            template.save(configFile);
            if ("config.yml".equals(resourceName)) {
                plugin.reloadConfig();
            }
            plugin.getLogger().info(
                    "Updated " + resourceName + " from version " + currentVersion
                            + " to " + targetVersion
                            + "; backup: " + backup.getName()
            );
            return true;
        } catch (Exception exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Could not update " + resourceName, exception);
            return false;
        }
    }

    static void mergeKnownValues(
            YamlConfiguration template,
            YamlConfiguration current,
            String versionKey
    ) {
        for (String path : template.getKeys(true)) {
            if (versionKey.equals(path)
                    || template.isConfigurationSection(path)
                    || !current.contains(path)
                    || current.isConfigurationSection(path)) {
                continue;
            }
            Object templateValue = template.get(path);
            Object currentValue = current.get(path);
            if (compatibleValue(templateValue, currentValue)) {
                template.set(path, currentValue);
            }
        }
    }

    private static boolean compatibleValue(
            Object templateValue,
            Object currentValue
    ) {
        if (templateValue == null || currentValue == null) {
            return false;
        }
        if (templateValue instanceof Number) {
            return currentValue instanceof Number;
        }
        return templateValue.getClass().isInstance(currentValue);
    }

    private static File nextBackupFile(
            File dataFolder, String resourceName, int version
    ) {
        String baseName = resourceName + ".v" + version + ".bak";
        File candidate = new File(dataFolder, baseName);
        int suffix = 1;
        while (candidate.exists()) {
            candidate = new File(dataFolder, baseName + "." + suffix++);
        }
        return candidate;
    }
}
