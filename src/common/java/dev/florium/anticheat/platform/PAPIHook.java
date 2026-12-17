package dev.florium.anticheat.platform;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public class PAPIHook {
    static boolean installed = false;
    public static void reload() {
        installed = Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null;
    }
    public static String set(String k, Player p) {
        return installed ? PlaceholderAPI.setPlaceholders(p, k) : k;
    }
}
