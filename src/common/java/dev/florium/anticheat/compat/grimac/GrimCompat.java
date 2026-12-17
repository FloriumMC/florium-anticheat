package dev.florium.anticheat.compat.grimac;

import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;

public class GrimCompat {
    public static boolean installed = false;
    public static void check() {
        installed = Bukkit.getPluginManager().getPlugin("GrimAC") != null;
        if (installed) {
            MessageUtils.log("GrimAC plugin found, Move check disabled.", NamedTextColor.YELLOW);
        }
    }
}
