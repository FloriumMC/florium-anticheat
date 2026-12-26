package dev.florium.anticheat.society;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Owned by the Society worker. Only UUIDs and immutable coordinates cross the thread boundary. */
final class NeighbourIndex {
    // One cell also accommodates normal movement between staggered two-second samples.
    private static final int SIZE = 32;
    private record Cell(UUID world, int x, int z) { }
    private final Map<Cell, Set<UUID>> buckets = new HashMap<>();
    private final Map<UUID, Society.Position> positions = new HashMap<>();
    private final Map<UUID, Cell> locations = new HashMap<>();

    void remove(UUID id) {
        positions.remove(id);
        Cell old = locations.remove(id);
        if (old == null) return;
        var bucket = buckets.get(old);
        bucket.remove(id);
        if (bucket.isEmpty()) buckets.remove(old);
    }

    List<UUID> update(UUID id, Society.Position point) {
        int x = (int) Math.floor(point.x() / SIZE), z = (int) Math.floor(point.z() / SIZE);
        var cell = new Cell(point.world(), x, z);
        if (!cell.equals(locations.get(id))) {
            remove(id);
            locations.put(id, cell);
            buckets.computeIfAbsent(cell, ignored -> new HashSet<>()).add(id);
        }
        positions.put(id, point);
        var result = new ArrayList<UUID>();
        for (int i = x-1; i <= x+1; i++) for (int j = z-1; j <= z+1; j++) {
            var bucket = buckets.get(new Cell(point.world(), i, j));
            if (bucket == null) continue;
            for (UUID other : bucket) {
                if (id.compareTo(other) >= 0) continue;
                var p = positions.get(other);
                double dx = point.x()-p.x(), dy = point.y()-p.y(), dz = point.z()-p.z();
                if (dx*dx + dy*dy + dz*dz <= SIZE*SIZE) result.add(other);
            }
        }
        return result;
    }
}
