package dev.florium.anticheat.checks.neural.aim;

import org.bukkit.Location;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short timestamped position history used to align attacker frames with the
 * target position from the same client tick.
 */
public final class AimPositionHistory {

    private static final int MAX_ENTRIES = 256;
    private static final long MAX_HISTORY_MILLIS = 8_000L;
    private static final Map<UUID, History> HISTORIES =
            new ConcurrentHashMap<>();

    private AimPositionHistory() {
    }

    public static void record(
            UUID playerId,
            Location location,
            long capturedAt,
            boolean sneaking
    ) {
        if (playerId == null || location == null
                || location.getWorld() == null
                || capturedAt < 0L) {
            return;
        }
        HISTORIES.computeIfAbsent(
                playerId, ignored -> new History()
        ).record(new Snapshot(
                capturedAt, location.clone(), 0L, sneaking));
    }

    static Snapshot at(
            UUID playerId,
            long capturedAt,
            long maximumAgeMillis
    ) {
        History history = HISTORIES.get(playerId);
        return history == null
                ? null
                : history.at(capturedAt, maximumAgeMillis);
    }

    public static void remove(UUID playerId) {
        if (playerId != null) {
            HISTORIES.remove(playerId);
        }
    }

    public static void clear() {
        HISTORIES.clear();
    }

    static record Snapshot(
            long capturedAt,
            Location location,
            long ageMillis,
            boolean sneaking
    ) {
    }

    private static final class History {
        private final Deque<Snapshot> entries = new ArrayDeque<>();

        private synchronized void record(Snapshot snapshot) {
            entries.addLast(snapshot);
            long cutoff = snapshot.capturedAt() - MAX_HISTORY_MILLIS;
            while (!entries.isEmpty()
                    && (entries.size() > MAX_ENTRIES
                    || entries.getFirst().capturedAt() < cutoff)) {
                entries.removeFirst();
            }
        }

        private synchronized Snapshot at(
                long capturedAt,
                long maximumAgeMillis
        ) {
            Snapshot before = null;
            Snapshot after = null;
            for (Snapshot entry : entries) {
                if (entry.capturedAt() <= capturedAt) {
                    before = entry;
                }
                if (entry.capturedAt() >= capturedAt) {
                    after = entry;
                    break;
                }
            }
            Snapshot nearest;
            if (before == null) {
                nearest = after;
            } else if (after == null) {
                nearest = before;
            } else {
                long beforeDistance =
                        capturedAt - before.capturedAt();
                long afterDistance =
                        after.capturedAt() - capturedAt;
                nearest = beforeDistance <= afterDistance
                        ? before : after;
                if (before.location().getWorld().equals(
                        after.location().getWorld())
                        && after.capturedAt() > before.capturedAt()
                        && after.capturedAt() - before.capturedAt()
                        <= maximumAgeMillis * 2L) {
                    double progress = (double) beforeDistance
                            / (after.capturedAt()
                            - before.capturedAt());
                    Location interpolated = before.location().clone();
                    interpolated.setX(lerp(
                            before.location().getX(),
                            after.location().getX(),
                            progress));
                    interpolated.setY(lerp(
                            before.location().getY(),
                            after.location().getY(),
                            progress));
                    interpolated.setZ(lerp(
                            before.location().getZ(),
                            after.location().getZ(),
                            progress));
                    nearest = new Snapshot(
                            capturedAt,
                            interpolated,
                            Math.min(beforeDistance, afterDistance),
                            nearest.sneaking()
                    );
                }
            }
            if (nearest == null) {
                return null;
            }
            long age = Math.max(nearest.ageMillis(), Math.abs(capturedAt - nearest.capturedAt()));
            if (age > Math.max(1L, maximumAgeMillis)) {
                return null;
            }
            return new Snapshot(
                    nearest.capturedAt(),
                    nearest.location().clone(),
                    age,
                    nearest.sneaking()
            );
        }

        private static double lerp(
                double first,
                double second,
                double progress
        ) {
            return first + (second - first)
                    * Math.max(0.0D, Math.min(1.0D, progress));
        }
    }
}
