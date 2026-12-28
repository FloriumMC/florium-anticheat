package dev.florium.anticheat.society;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** One undirected relationship, projected onto the other player's profile. */
public record SocietyRecord(UUID id, String name, String texture, long nearbySeconds, long movingSeconds,
                            long transfers, long assists, long hits, long kills, long lastSeen, double strength) {
    private static final double HOURLY_RETENTION = 0.9999; // Lose 0.01% of the current score per hour.

    public double probability(long now) {
        return fade(strength, lastSeen, now);
    }

    static double fade(double score, long lastSeen, long now) {
        return score * Math.pow(HOURLY_RETENTION, Math.max(0L, now - lastSeen) / (double) TimeUnit.HOURS.toMillis(1));
    }

    // Only the current batch adds evidence. A new encounter cannot revive the historical totals.
    static double update(double prior, long nearby, long moving, long transfers, long assists, long hits, long kills) {
        double base = prior + Math.max(0, .20 - prior) * (1 - Math.exp(-nearby / 60.0));
        double cooperation = moving / 90.0 + transfers * .55 + assists * .45;
        return (1 - (1 - base) * Math.exp(-cooperation)) / (1 + .35 * hits + 2.5 * kills);
    }
}
