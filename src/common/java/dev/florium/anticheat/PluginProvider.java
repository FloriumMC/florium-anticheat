package dev.florium.anticheat;

import org.bukkit.plugin.java.JavaPlugin;

public final class PluginProvider extends JavaPlugin {
    private final FloriumAC instance = new FloriumAC();

    @Override
    public void onLoad() {
        instance.loaded(this);
    }

    @Override
    public void onEnable() {
        instance.enabled(this);
    }

    @Override
    public void onDisable() {
        instance.disabled();
    }
}
