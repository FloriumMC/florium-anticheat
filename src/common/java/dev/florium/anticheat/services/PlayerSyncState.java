package dev.florium.anticheat.services;

import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import dev.florium.anticheat.compensated.CHitbox;

import java.util.*;

public final class PlayerSyncState {
    private static final int MAX_MARKERS = 32, MAX_ENTITIES = 256, MAX_SAMPLES = 64;
    private static final int MAX_BLOCK_UPDATES = 2048;
    private static final long TICK_MS = 50, SILENCE_MS = 1500, INTERPOLATION_MS = 3 * TICK_MS;
    private static final long MAX_TICK_DELAY_MS = 500;
    private static final long NO_VIEW = Long.MIN_VALUE;
    private final Deque<Marker> pending = new ArrayDeque<>();
    private final Deque<Receipt> recent = new ArrayDeque<>();
    private final Map<Integer, Long> reserved = new HashMap<>();
    private final Set<Integer> retired = new LinkedHashSet<>();
    private final Map<Integer, Deque<Position>> entities = new HashMap<>();
    private final LinkedHashMap<Vector3i, BlockUpdate> blockUpdates = new LinkedHashMap<>();
    private final Map<Integer, Set<Integer>> passengersByVehicle = new HashMap<>();
    private final Set<Integer> waitingForAbsolutePosition = new HashSet<>();
    private final Set<Integer> truncated = new HashSet<>();
    private int nextModernId = java.util.concurrent.ThreadLocalRandom.current().nextInt(-1_000_000_000, -1_000_000);
    private int nextLegacyId = java.util.concurrent.ThreadLocalRandom.current().nextInt(16_384, Short.MAX_VALUE);
    private long sequence, confirmedSequence, confirmedSentAt = -1, lastAckAt = -1;
    private long lastRequestAt = -1;
    private long lastTickAt = -1, tickDelay, delayUntil;
    private boolean creative;
    private long creativeUntilConfirmed, teleportSequence;
    private long generation;
    private boolean inBundle;

    public synchronized Integer reserve(long now, boolean legacy) {
        expireUnsent(now);
        if (inBundle || pending.size() + reserved.size() >= MAX_MARKERS
                || lastRequestAt >= 0 && now - lastRequestAt < TICK_MS) return null;
        int id = legacy ? nextLegacyId-- : nextModernId--;
        retired.remove(id);
        if (nextLegacyId < 16_384) nextLegacyId = Short.MAX_VALUE;
        if (nextModernId == Integer.MIN_VALUE) nextModernId = -1_000_000;
        reserved.put(id, now);
        lastRequestAt = now;
        return id;
    }

    public synchronized void bundleBoundary() { inBundle = !inBundle; }

    public synchronized boolean timedOut(long now) {
        Marker oldest = pending.peekFirst();
        return oldest != null && now - oldest.sentAt >= SILENCE_MS;
    }

    public synchronized boolean isReserved(int id) { return reserved.containsKey(id); }

    public synchronized void expireUnsent(long now) {
        var iterator = reserved.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (now - entry.getValue() >= SILENCE_MS) {
                retire(entry.getKey());
                iterator.remove();
            }
        }
    }

    public synchronized void sent(int id, long now) {
        if (reserved.remove(id) != null) pending.addLast(new Marker(id, sequence, now));
    }

    public synchronized void failed(int id) {
        if (reserved.remove(id) != null) retire(id);
    }

    public synchronized Ack acknowledge(int id, long now) {
        Marker first = pending.peekFirst();
        if (first == null || first.id != id) return null;
        if (timedOut(now)) {
            invalidateAcknowledgements();
            return null;
        }
        pending.removeFirst();
        retire(id);
        confirmedSequence = first.sequence;
        confirmedSentAt = first.sentAt;
        lastAckAt = now;
        long rtt = Math.max(1, now - first.sentAt);
        while (!recent.isEmpty() && (recent.size() >= MAX_MARKERS || now - recent.getFirst().at >= INTERPOLATION_MS)) {
            recent.removeFirst();
        }
        recent.addLast(new Receipt(now, rtt));
        return new Ack(rtt, generation, confirmedSequence);
    }

    public synchronized void serverTick(long now) {
        if (lastTickAt >= 0) {
            long delay = Math.max(0, now - lastTickAt - TICK_MS);
            if (now >= delayUntil || delay > tickDelay) {
                tickDelay = delay;
                delayUntil = now + INTERPOLATION_MS;
            }
        }
        lastTickAt = now;
    }

    public synchronized void creative(boolean enabled) {
        if (creative && !enabled) creativeUntilConfirmed = ++sequence;
        creative = enabled;
    }

    public synchronized void observerTeleport() {
        teleportSequence = ++sequence;
        generation++;
    }

    public synchronized boolean owns(int id) {
        return reserved.containsKey(id) || retired.contains(id) || pending.stream().anyMatch(m -> m.id == id);
    }

    public synchronized void spawn(int id, double x, double y, double z, long now) {
        destroy(id);
        if (entities.size() >= MAX_ENTITIES) return;
        entities.put(id, new ArrayDeque<>());
        position(id, x, y, z, false, now);
    }

    public synchronized boolean tracksPlayer(int id) { return entities.containsKey(id); }

    public synchronized void teleport(int id, double x, double y, double z, boolean relative, long now) {
        if (relative) {
            if (tracksPlayer(id)) waitingForAbsolutePosition.add(id);
        } else {
            position(id, x, y, z, false, now);
        }
    }

    public synchronized void position(int id, double x, double y, double z, boolean relative, long now) {
        Deque<Position> history = entities.get(id);
        if (history == null) return;
        Position previous = history.peekLast();
        if (relative) {
            if (previous == null || waitingForAbsolutePosition.contains(id)) return;
            x += previous.x;
            y += previous.y;
            z += previous.z;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            waitingForAbsolutePosition.add(id);
            return;
        }
        if (waitingForAbsolutePosition.remove(id)) {
            history.clear();
            truncated.remove(id);
        }
        EntityPose pose = previous == null ? EntityPose.STANDING : previous.pose;
        double scale = previous == null ? 1 : previous.scale;
        boolean sprinting = previous != null && previous.sprinting;
        long swimSprintStoppedAt = previous == null ? -1 : previous.swimSprintStoppedAt;
        append(id, history, new Position(++sequence, now, x, y, z, !history.isEmpty(), pose, scale,
                sprinting, swimSprintStoppedAt));
    }

    public synchronized void pose(int id, EntityPose pose, long now) {
        metadata(id, pose, null, now);
    }

    public synchronized void metadata(int id, EntityPose pose, Boolean sprinting, long now) {
        updateDimensions(id, pose, null, sprinting, now);
    }

    public synchronized void scale(int id, double scale, long now) {
        if (Double.isFinite(scale)) updateDimensions(id, null, Math.clamp(scale, 0.0625, 16), null, now);
    }

    private void updateDimensions(int id, EntityPose pose, Double scale, Boolean sprinting, long now) {
        Deque<Position> history = entities.get(id);
        Position previous = history == null ? null : history.peekLast();
        if (previous == null) return;
        EntityPose nextPose = pose == null ? previous.pose : pose;
        double nextScale = scale == null ? previous.scale : scale;
        boolean nextSprinting = sprinting == null ? previous.sprinting : sprinting;
        if (nextPose == previous.pose && nextScale == previous.scale && nextSprinting == previous.sprinting) return;
        long swimSprintStoppedAt = -1;
        if (previous.pose == EntityPose.SWIMMING && nextPose == EntityPose.SWIMMING && !nextSprinting) {
            swimSprintStoppedAt = previous.sprinting ? now : previous.swimSprintStoppedAt;
        }
        append(id, history, new Position(++sequence, now, previous.x, previous.y, previous.z, false,
                nextPose, nextScale, nextSprinting, swimSprintStoppedAt));
    }

    private void append(int id, Deque<Position> history, Position position) {
        history.addLast(position);
        while (history.size() > MAX_SAMPLES) {
            history.removeFirst();
            truncated.add(id);
        }
    }

    public synchronized void passengers(int vehicleId, int[] passengers) {
        forgetVehicle(vehicleId);
        Set<Integer> tracked = new HashSet<>();
        for (int id : passengers) {
            if (entities.containsKey(id)) {
                tracked.add(id);
                waitingForAbsolutePosition.add(id);
            }
        }
        if (!tracked.isEmpty()) passengersByVehicle.put(vehicleId, tracked);
    }

    private void forgetVehicle(int vehicleId) {
        Set<Integer> previous = passengersByVehicle.remove(vehicleId);
        if (previous != null) waitingForAbsolutePosition.addAll(previous);
    }

    public synchronized Vector3d latestPosition(int entityId) {
        Deque<Position> history = entities.get(entityId);
        Position latest = history == null ? null : history.peekLast();
        return latest == null ? null : new Vector3d(latest.x, latest.y, latest.z);
    }

    public synchronized void destroy(int id) {
        entities.remove(id);
        truncated.remove(id);
        waitingForAbsolutePosition.remove(id);
        forgetVehicle(id);
        passengersByVehicle.values().removeIf(passengers -> {
            passengers.remove(id);
            return passengers.isEmpty();
        });
    }

    public synchronized void blockUpdate(int x, int y, int z, long writtenAt) {
        recordBlockUpdate(new Vector3i(x, y, z), new BlockUpdate(++sequence, writtenAt));
    }

    public synchronized void blockUpdates(Vector3i[] positions, long writtenAt) {
        if (positions.length == 0) return;
        var update = new BlockUpdate(++sequence, writtenAt);
        for (var position : positions) recordBlockUpdate(position, update);
    }

    private void recordBlockUpdate(Vector3i position, BlockUpdate update) {
        blockUpdates.remove(position);
        blockUpdates.put(position, update);
        if (blockUpdates.size() > MAX_BLOCK_UPDATES) blockUpdates.pollFirstEntry();
    }

    public synchronized boolean pendingBlocks(long acknowledged, org.bukkit.util.BoundingBox area) {
        for (var entry : blockUpdates.reversed().entrySet()) {
            if (entry.getValue().sequence <= acknowledged) break;
            Vector3i p = entry.getKey();
            if (area.contains(p.x + 0.5, p.y + 0.5, p.z + 0.5)) return true;
        }
        return false;
    }

    public synchronized boolean confirmedBlockUpdate(CombatSnapshot attack, int x, int y, int z, long placedAt) {
        if (attack == null || !attack.allowed || attack.generation != generation) return false;
        BlockUpdate update = blockUpdates.get(new Vector3i(x, y, z));
        return update != null && update.writtenAt - placedAt >= 0 && update.sequence <= attack.confirmedSequence;
    }

    public synchronized void reset() {
        resetView();
        invalidateAcknowledgements();
        sequence = confirmedSequence = 0;
        lastTickAt = -1;
        tickDelay = delayUntil = 0;
        creative = false;
        inBundle = false;
    }

    public synchronized void invalidateAcknowledgements() {
        for (Marker marker : pending) retire(marker.id);
        for (int id : reserved.keySet()) retire(id);
        pending.clear(); reserved.clear();
        recent.clear();
        confirmedSentAt = lastAckAt = lastRequestAt = -1;
        generation++;
    }

    private void retire(int id) {
        retired.add(id);
        while (retired.size() > MAX_MARKERS * 2) retired.remove(retired.iterator().next());
    }

    public synchronized void resetView() {
        entities.clear();
        blockUpdates.clear();
        truncated.clear();
        passengersByVehicle.clear();
        waitingForAbsolutePosition.clear();
        recent.clear();
        creativeUntilConfirmed = teleportSequence = 0;
        confirmedSentAt = lastAckAt = -1;
        generation++;
    }

    public synchronized CombatSnapshot capture(int entityId, long now) {
        boolean allowed = hasRecentAcknowledgement(now);
        long from = interpolationStart(now);
        return new CombatSnapshot(allowed, generation,
                allowed && from != NO_VIEW ? hitboxes(entityId, from, true) : List.of(),
                confirmedSequence, now, creative || confirmedSequence < creativeUntilConfirmed);
    }

    public synchronized Map<Integer, List<CHitbox>> capturePlayers(long now) {
        if (!hasRecentAcknowledgement(now)) return Map.of();
        long from = interpolationStart(now);
        if (from == NO_VIEW) return Map.of();
        Map<Integer, List<CHitbox>> result = new HashMap<>();
        for (int id : entities.keySet()) {
            List<CHitbox> boxes = hitboxes(id, from, false);
            if (!boxes.isEmpty()) result.put(id, boxes);
        }
        return Map.copyOf(result);
    }

    private boolean hasRecentAcknowledgement(long now) {
        Marker oldest = pending.peekFirst();
        return lastAckAt >= 0 && now >= lastAckAt && now - lastAckAt < SILENCE_MS
                && confirmedSentAt >= 0 && now - confirmedSentAt < SILENCE_MS
                && (oldest == null || now - oldest.sentAt < SILENCE_MS);
    }

    private long interpolationStart(long now) {
        long delay = now < delayUntil ? tickDelay : 0;
        if (lastTickAt >= 0) delay = Math.max(delay, now - lastTickAt - TICK_MS);
        if (delay > MAX_TICK_DELAY_MS || confirmedSequence < teleportSequence) return NO_VIEW;
        long frontier = confirmedSentAt - delay;
        for (Receipt receipt : recent) {
            if (now - receipt.at < INTERPOLATION_MS) frontier = Math.min(frontier, now - receipt.rtt);
        }
        return frontier - INTERPOLATION_MS;
    }

    private List<CHitbox> hitboxes(int entityId, long from, boolean compensateSprint) {
        Deque<Position> history = entities.get(entityId);
        if (history == null || history.isEmpty() || waitingForAbsolutePosition.contains(entityId)
                || passengersByVehicle.values().stream().anyMatch(passengers -> passengers.contains(entityId))) {
            return List.of();
        }
        Position anchor = null;
        for (Position p : history) {
            if (p.sentAt <= from && p.sequence <= confirmedSequence) anchor = p;
        }
        if (anchor == null) {
            if (truncated.contains(entityId)) return List.of();
            anchor = history.peekFirst();
        }
        if (anchor.sequence > confirmedSequence) return List.of();
        List<CHitbox> boxes = new ArrayList<>();
        Position previous = anchor, movementStart = anchor;
        for (Position p : history) {
            if (p.sequence < anchor.sequence) continue;
            if (p.interpolate) movementStart = previous;
            boxes.add(box(movementStart, p, from, compensateSprint));
            previous = p;
        }
        return List.copyOf(boxes);
    }

    private static CHitbox box(Position start, Position p, long from, boolean compensateSprint) {
        double width = switch (p.pose) {
            case SLEEPING, DYING -> 0.2;
            default -> 0.6;
        };
        double height = switch (p.pose) {
            case SLEEPING, DYING -> 0.2;
            case SWIMMING -> compensateSprint && p.swimSprintStoppedAt >= 0
                    && p.swimSprintStoppedAt >= from ? 1.8 : 0.6;
            case FALL_FLYING, SPIN_ATTACK -> 0.6;
            case CROUCHING -> 1.65;
            default -> 1.8;
        };
        return CHitbox.swept(start.x, start.y, start.z, p.x, p.y, p.z, width * p.scale, height * p.scale);
    }

    public synchronized long generation() { return generation; }
    public synchronized long velocitySent() { return ++sequence; }
    public record Ack(long rttMillis, long generation, long sequence) {}
    public record CombatSnapshot(boolean allowed, long generation, List<CHitbox> boxes, long confirmedSequence,
                                 long capturedAt, boolean creative) {
        public CombatSnapshot { boxes = List.copyOf(boxes); }
    }
    private record Receipt(long at, long rtt) {}
    private record Marker(int id, long sequence, long sentAt) {}
    private record BlockUpdate(long sequence, long writtenAt) {}
    private record Position(long sequence, long sentAt, double x, double y, double z, boolean interpolate,
                            EntityPose pose, double scale, boolean sprinting, long swimSprintStoppedAt) {}
}
