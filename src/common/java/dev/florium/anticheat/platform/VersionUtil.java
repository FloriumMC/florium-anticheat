package dev.florium.anticheat.platform;

import dev.florium.anticheat.compat.common.MinecraftVersion;
import lombok.Getter;
import org.bukkit.Bukkit;

public final class VersionUtil {

    @Getter
    private static final String version = Bukkit.getBukkitVersion().split("-")[0];

    /** Empty on modern Paper, whose CraftBukkit package is no longer versioned. */
    public static String getBukkitVersion() {
        String packageName = Bukkit.getServer().getClass().getPackage().getName();
        String prefix = "org.bukkit.craftbukkit.";
        return packageName.startsWith(prefix) ? packageName.substring(prefix.length()) : "";
    }

    public static boolean is1_8() {
        return version.startsWith("1.8");
    }

    public static boolean is1_8orAbove() {
        return compareVersion("1.8") >= 0;
    }

    public static boolean is1_9orAbove() {
        return compareVersion("1.9") >= 0;
    }

    public static boolean is1_12orAbove() {
        return compareVersion("1.12") >= 0;
    }

    public static boolean is1_13orAbove() {
        return compareVersion("1.13") >= 0;
    }

    public static boolean is1_14orAbove() {
        return compareVersion("1.14") >= 0;
    }

    public static boolean is1_15orAbove() {
        return compareVersion("1.15") >= 0;
    }

    public static boolean is1_16orAbove() {
        return compareVersion("1.16") >= 0;
    }

    public static boolean is1_17orAbove() {
        return compareVersion("1.17") >= 0;
    }

    public static boolean is1_18orAbove() {
        return compareVersion("1.18") >= 0;
    }

    public static boolean is1_19orAbove() {
        return compareVersion("1.19") >= 0;
    }

    public static boolean is1_20orAbove() {
        return compareVersion("1.20") >= 0;
    }

    public static boolean is1_21orAbove() {
        return compareVersion("1.21") >= 0;
    }

    private static int compareVersion(String v2) {
        return MinecraftVersion.parse(version).compareTo(MinecraftVersion.parse(v2));
    }
}
