package dev.florium.anticheat.society;

import dev.florium.anticheat.api.config.PluginConfig;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SocietyAreasTest {
    private static SocietyAreas areas(String config) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(config);
        return new SocietyAreas("survival", yaml, Logger.getAnonymousLogger());
    }

    private static World world(String name) {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> id;
                    case "getName" -> name;
                    case "getEnvironment" -> World.Environment.NORMAL;
                    case "getSpawnLocation" -> new Location((World) proxy, 100, 80, -200);
                    default -> throw new AssertionError(method.getName());
                });
    }

    @Test void onlyPrimaryFamilyWithMatchingDimension() throws Exception {
        var rules = areas("");
        assertTrue(rules.standard("survival", World.Environment.NORMAL));
        assertTrue(rules.standard("survival_nether", World.Environment.NETHER));
        assertTrue(rules.standard("survival_the_end", World.Environment.THE_END));
        assertFalse(rules.standard("survival_nether", World.Environment.NORMAL));
        assertFalse(rules.standard("event_nether", World.Environment.NETHER));
        assertFalse(rules.allows(world("arena"), 5000, 1000));
    }

    @Test void spawnAndEventBoundaries() throws Exception {
        var rules = areas("""
                society:
                  excluded-areas:
                    - {world: survival, x: -30, z: 15, radius: 5}
                    - {world: survival_nether, x: 0, z: 0, radius: 50}
                """);
        var world = world("survival");
        assertFalse(rules.allows(world, 100, -200));
        assertFalse(rules.allows(world, 164, -200));
        assertTrue(rules.allows(world, 165, -200));
        assertFalse(rules.allows(world, -27, 19));
        assertTrue(rules.allows(world, -26, 19));
        assertTrue(rules.allows(world, 0, 0));
        assertTrue(areas("society: {spawn-radius: 0}").allows(world, 100, -200));
    }

    @Test void teamDefaultsMatchEnglishCatalogue() throws Exception {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/messages.yml"), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        var keys = yaml.getConfigurationSection("team").getKeys(false);
        assertTrue(keys.contains("probability"));
        for (String key : keys) {
            assertEquals(PluginConfig.LANGUAGES.get("en").get("team." + key), yaml.getString("team." + key));
            assertTrue(PluginConfig.LANGUAGES.get("ru").containsKey("team." + key));
        }
    }
}
