package dev.florium.anticheat.compat.viaversion;

import dev.florium.anticheat.utils.MessageUtils;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;

public class ViaVersionCompat {
    public static boolean installed = false;
    public static void check() {
        installed = Bukkit.getPluginManager().getPlugin("ViaVersion") != null;
        if (installed) {
            MessageUtils.log("ViaVersion plugin found.", NamedTextColor.GREEN);
        }
    }
}
