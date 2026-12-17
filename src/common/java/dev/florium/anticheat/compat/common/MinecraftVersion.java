package dev.florium.anticheat.compat.common;

import java.util.regex.Pattern;

/** Numeric server version, independent of Bukkit initialization. */
public record MinecraftVersion(int major, int minor, int patch) implements Comparable<MinecraftVersion> {
    private static final Pattern PATTERN = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:[._+\\-\\s].*)?$");

    public static MinecraftVersion parse(String value) {
        if (value == null) throw new IllegalArgumentException("Minecraft version must not be null");
        var matcher = PATTERN.matcher(value.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid Minecraft version: " + value);
        }
        try {
            return new MinecraftVersion(Integer.parseInt(matcher.group(1)),
                Integer.parseInt(matcher.group(2)),
                matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3)));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("Minecraft version number is too large: " + value, failure);
        }
    }

    public boolean atLeast(String value) { return compareTo(parse(value)) >= 0; }

    @Override
    public int compareTo(MinecraftVersion other) {
        int result = Integer.compare(major, other.major);
        if (result == 0) result = Integer.compare(minor, other.minor);
        return result == 0 ? Integer.compare(patch, other.patch) : result;
    }
}
