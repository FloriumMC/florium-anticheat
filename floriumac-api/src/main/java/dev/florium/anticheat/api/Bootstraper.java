package dev.florium.anticheat.api;

import org.bukkit.plugin.java.JavaPlugin;

public interface Bootstraper {
    /**
     * Called during the loader plugin's load phase. Implementations should do
     * work which must happen before Bukkit enables plugins here.
     */
    default void loaded(JavaPlugin plugin) {
    }

    void enabled(JavaPlugin plugin);

    void disabled();
}
