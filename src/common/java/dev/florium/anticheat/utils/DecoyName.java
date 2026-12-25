package dev.florium.anticheat.utils;

import java.util.concurrent.ThreadLocalRandom;

public final class DecoyName {
    private static final String[] PREFIXES = {
            "Ash", "Blue", "Cloud", "Dust", "Echo", "Frost", "Grey", "Ice",
            "Iron", "Jade", "Mint", "Night", "Nova", "Oak", "Red", "Sky"
    };
    private static final String[] SUFFIXES = {
            "Arrow", "Bear", "Cat", "Dawn", "Finch", "Fox", "Hawk", "Lynx",
            "Moon", "Peak", "Rain", "River", "Stone", "Storm", "Wolf", "Wood"
    };

    private DecoyName() {}

    public static String next() {
        var random = ThreadLocalRandom.current();
        return PREFIXES[random.nextInt(PREFIXES.length)]
                + SUFFIXES[random.nextInt(SUFFIXES.length)] + random.nextInt(10_000);
    }
}
