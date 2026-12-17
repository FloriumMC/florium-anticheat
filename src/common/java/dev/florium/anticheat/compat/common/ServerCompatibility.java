package dev.florium.anticheat.compat.common;

import dev.florium.anticheat.compat.v1_21.Paper121Adapter;
import dev.florium.anticheat.compat.v1_21_11.Paper12111Adapter;
import dev.florium.anticheat.compat.v1_21_9.Paper1219Adapter;
import dev.florium.anticheat.compat.v26_4_rc1.Paper264Adapter;
import org.bukkit.Bukkit;

public final class ServerCompatibility {
    private ServerCompatibility() {}

    private static final class Holder {
        private static final VersionAdapter ADAPTER = create(MinecraftVersion.parse(Bukkit.getBukkitVersion()));
    }

    public static VersionAdapter get() {
        return Holder.ADAPTER;
    }

    public static VersionAdapter create(MinecraftVersion version) {
        if (version == null) return new Paper12111Adapter();
        String adapter = adapterName(version);
        return switch (adapter) {
            case "v26_4" -> new Paper264Adapter();
            case "v1_16_5" -> new dev.florium.anticheat.compat.v1_16_5.Paper1165Adapter();
            case "v1_21_11" -> new Paper12111Adapter();
            case "v1_21_9" -> new Paper1219Adapter();
            default -> new Paper121Adapter();
        };
    }

    public static String adapterName(MinecraftVersion version) {
        if (version.equals(MinecraftVersion.parse("1.16.5"))) return "v1_16_5";
        if (!version.atLeast("1.21")) {
            throw new IllegalArgumentException("FloriumAC requires Paper 1.16.5 or Paper/Folia 1.21+, found " + version);
        }
        // Add newer adapters first; older versions must never initialize their optional APIs.
        if (version.atLeast("26.4")) return "v26_4";
        if (version.atLeast("1.21.11")) return "v1_21_11";
        return version.atLeast("1.21.9") ? "v1_21_9" : "v1_21";
    }
}
