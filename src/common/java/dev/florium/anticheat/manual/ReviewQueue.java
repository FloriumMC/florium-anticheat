package dev.florium.anticheat.manual;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Snapshots are private to each moderator. Reservations span all moderators. */
final class ReviewQueue<K, T> {
    private final Function<T, K> key;
    private final Map<UUID, LinkedHashMap<K, T>> views = new HashMap<>();
    private record Reservation<T>(T row, Set<UUID> viewers) {}
    private final Map<K, Reservation<T>> pending = new HashMap<>();
    private final Map<K, Long> completed = new LinkedHashMap<>();
    private long revision;

    ReviewQueue(Function<T, K> key) {
        this.key = key;
    }

    synchronized long revision() {
        return revision;
    }

    synchronized List<T> load(UUID viewer, long startedAt, List<T> rows) {
        var view = new LinkedHashMap<K, T>();
        for (T row : rows) {
            K id = key.apply(row);
            var reservation = pending.get(id);
            if (reservation != null) {
                reservation.viewers.add(viewer);
            } else if (completed.getOrDefault(id, 0L) <= startedAt) {
                view.put(id, row);
            }
        }
        views.put(viewer, view);
        return List.copyOf(view.values());
    }

    synchronized List<T> visible(UUID viewer) {
        var view = views.get(viewer);
        return view == null ? null : List.copyOf(view.values());
    }

    synchronized boolean begin(UUID viewer, K id) {
        var view = views.get(viewer);
        if (view == null || !view.containsKey(id) || pending.containsKey(id)) return false;
        var reservation = new Reservation<>(view.get(id), new HashSet<>());
        pending.put(id, reservation);
        views.forEach((owner, rows) -> {
            if (rows.remove(id) != null) reservation.viewers.add(owner);
        });
        return true;
    }

    synchronized void finish(K id, boolean accepted) {
        var reservation = pending.remove(id);
        if (reservation == null) return;
        if (accepted) {
            // An older list request may still be in transit after the write succeeds.
            completed.put(id, ++revision);
            if (completed.size() > 4096) completed.remove(completed.keySet().iterator().next());
        } else {
            for (UUID owner : reservation.viewers) {
                var view = views.get(owner);
                if (view != null) view.putIfAbsent(id, reservation.row);
            }
        }
    }

    synchronized void forget(UUID viewer) {
        views.remove(viewer);
        pending.values().forEach(reservation -> reservation.viewers.remove(viewer));
    }

    synchronized void clear() {
        views.clear();
        pending.clear();
        completed.clear();
    }
}
