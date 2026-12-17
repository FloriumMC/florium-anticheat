package dev.florium.anticheat.checks.combat.attack;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.compat.common.OptionalAttributes;
import dev.florium.anticheat.compensated.CHitbox;
import dev.florium.anticheat.events.EntityActionEvent;
import dev.florium.anticheat.events.MoveEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class HitboxesCheck extends Check {
    private static final double DEFAULT_REACH = 3.2;
    private static final double CREATIVE_REACH = 6.0;
    private static final int MAX_PENDING_ATTACKS = 32;
    private static final long POSE_TRANSITION = TimeUnit.MILLISECONDS.toNanos(150);
    private final ArrayDeque<PendingAttack> pending = new ArrayDeque<>();
    private final EyeHeights eyeHeights = new EyeHeights();

    public HitboxesCheck(PlayerProfile profile) {
        super(profile, "hitboxes", Category.COMBAT, "Attack (hitboxes)", "Player uses expanded hitboxes");
    }

    @Override
    public void event(Object event) {
        if (event instanceof UseEntityEvent attack && attack.isAttack() && !attack.isCancelled()) {
            if (attack.getTarget() instanceof Player pl && pl.isGliding()) return;

            checkAttack(attack, System.nanoTime());
        } else if (event instanceof MoveEvent move) {
            long now = System.nanoTime();
            observeEyeHeight(now);
            if (!pending.isEmpty()) {
                checkNextLook(move.getTo().getDirection());
            }
        } else if (event instanceof PlayerTeleportEvent || event instanceof PlayerChangedWorldEvent
                || event instanceof PlayerRespawnEvent) {
            pending.clear();
            eyeHeights.reset();
        } else if (event instanceof EntityActionEvent) {
            observeEyeHeight(System.nanoTime());
        }
    }

    private void observeEyeHeight(long now) {
        Player local = profile.getPlayer();
        boolean swimming = local.isSwimming();
        boolean clientSprinting = profile.isSprinting();
        boolean sprintDesynced = (local.isUnderWater() || swimming && local.isInWater())
                && clientSprinting != local.isSprinting() && !local.isGliding() && !local.isInsideVehicle();
        boolean sneakDesynced = profile.isSneaking() != local.isSneaking()
                && !swimming && !local.isGliding() && !local.isInsideVehicle();
        double alternate = Double.NaN;
        if (sprintDesynced || sneakDesynced) {
            var scale = OptionalAttributes.SCALE == null ? null : local.getAttribute(OptionalAttributes.SCALE);
            if (sprintDesynced && (swimming || clientSprinting)) alternate = swimming ? 1.62 : 0.4;
            else if (sneakDesynced) alternate = profile.isSneaking() ? 1.27 : 1.62;
            if (scale != null) alternate *= scale.getValue();
        }
        eyeHeights.observe(local.getEyeHeight(), alternate, now);
    }

    private void checkAttack(UseEntityEvent attack, long now) {
        List<CHitbox> hitboxes = profile.getCWorld().hitboxes(attack);
        if (hitboxes.isEmpty()) return;
        Player local = profile.getPlayer();
        GameMode mode = local.getGameMode();
        if (mode == GameMode.SPECTATOR || local.isInsideVehicle()) return;
        double reach = reach(mode, attack.getSyncSnapshot().creative());
        Location packetLocation = profile.getTo();
        if (packetLocation.getWorld() != local.getWorld()) return;
        Vector feet = packetLocation.toVector();
        observeEyeHeight(now);
        List<Vector> eyes = eyeHeights.origins(feet, now);
        Vector direction = packetLocation.getDirection();
        if (eyes.stream().anyMatch(eye -> intersects(hitboxes, eye, direction, reach))) return;
        if (eyes.stream().noneMatch(eye -> canReach(hitboxes, eye, reach))) {
            reject(attack);
            return;
        }

        if (pending.size() >= MAX_PENDING_ATTACKS) pending.removeFirst();
        pending.addLast(new PendingAttack(attack, eyes, reach));
    }

    private void checkNextLook(Vector direction) {
        PendingAttack candidate;
        while ((candidate = pending.pollFirst()) != null) {
            if (candidate.attack().isCancelled()) continue;
            List<CHitbox> hitboxes = profile.getCWorld().hitboxes(candidate.attack());
            double reach = candidate.reach();
            if (!hitboxes.isEmpty() && candidate.eyes().stream().noneMatch(eye -> intersects(hitboxes, eye, direction, reach))) {
                reject(candidate.attack());
            }
        }
    }

    static double reach(GameMode mode, boolean clientCreative) {
        return mode == GameMode.CREATIVE || clientCreative ? CREATIVE_REACH : DEFAULT_REACH;
    }

    static boolean intersects(List<CHitbox> hitboxes, Vector eye, Vector direction) {
        return intersects(hitboxes, eye, direction, DEFAULT_REACH);
    }

    static boolean intersects(List<CHitbox> hitboxes, Vector eye, Vector direction, double reach) {
        for (CHitbox hitbox : hitboxes) {
            if (hitbox.intersects(eye, direction, reach)) return true;
        }
        return false;
    }

    static boolean canReach(List<CHitbox> hitboxes, Vector eye) {
        return canReach(hitboxes, eye, DEFAULT_REACH);
    }

    static boolean canReach(List<CHitbox> hitboxes, Vector eye, double reach) {
        for (CHitbox hitbox : hitboxes) {
            if (hitbox.withinReach(eye, reach)) return true;
        }
        return false;
    }

    private void reject(UseEntityEvent attack) {
        attack.setCancelled(true);
        alert("missed ray_trace to virtual hitboxes[]", 1);
    }

    private record PendingAttack(UseEntityEvent attack, List<Vector> eyes, double reach) { }

    static final class EyeHeights {
        private double current = Double.NaN;
        private double previous = Double.NaN;
        private double alternate = Double.NaN;
        private long changedAt;
        private long desyncedAt;
        private long observedAt;

        void observe(double height, double clientHeight, long now) {
            if (Double.compare(current, height) != 0) {
                previous = now - observedAt <= POSE_TRANSITION ? current : Double.NaN;
                current = height;
                changedAt = now;
            }
            if (Double.compare(alternate, clientHeight) != 0) {
                alternate = clientHeight;
                desyncedAt = now;
            }
            observedAt = now;
        }

        List<Vector> origins(Vector feet, long now) {
            var eyes = new ArrayList<Vector>(3);
            eyes.add(atHeight(feet, current));
            boolean includePrevious = Double.isFinite(previous) && now - changedAt <= POSE_TRANSITION;
            if (includePrevious) eyes.add(atHeight(feet, previous));
            if (Double.isFinite(alternate) && now - desyncedAt <= POSE_TRANSITION
                    && alternate != current && (!includePrevious || alternate != previous)) {
                eyes.add(atHeight(feet, alternate));
            }
            return eyes;
        }

        void reset() {
            current = previous = alternate = Double.NaN;
        }

        private static Vector atHeight(Vector feet, double height) {
            return feet.clone().setY(feet.getY() + height);
        }
    }

}
