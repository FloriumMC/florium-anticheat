package dev.florium.anticheat.checks.neural.aim;

import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AimMobTest {
    private static Entity entity(Class<? extends Entity> type, boolean npc) {
        return (Entity) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getName().equals("hasMetadata")) return npc && "NPC".equals(args[0]);
            throw new AssertionError(method.getName());
        });
    }

    @Test void onlyOrdinaryMobsNeedTheToggle() {
        var aim = new AimMLCheck(null);
        var mob = entity(Mob.class, false);
        assertFalse(aim.isAimTarget(mob));
        assertTrue(aim.isAimTarget(entity(Player.class, false)));
        assertTrue(aim.isAimTarget(entity(Mob.class, true)));
        aim.applyConfig(Map.of("inference_mobs", true));
        assertTrue(aim.isAimTarget(mob));
        assertFalse(aim.isAimTarget(entity(ArmorStand.class, false)));
        assertFalse(aim.isAimTarget(null));
        aim.applyConfig(Map.of());
        assertFalse(aim.isAimTarget(mob));
    }

    @Test void mobWindowPassesQualityWithOnlyLiveGeometry() {
        var world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "isLoaded" -> true;
                    default -> throw new AssertionError(method.getName());
                });
        var id = UUID.randomUUID();
        var mob = (Mob) Proxy.newProxyInstance(Mob.class.getClassLoader(), new Class<?>[]{Mob.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getHeight" -> 1.0;
                    default -> throw new AssertionError(method.getName());
                });
        var window = new AimMLCheck.PendingWindow(42, mob, true);
        var frames = new ArrayList<AimMLCheck.AimFrame>();
        var motion = new AimKinematics();
        var actor = new Location(world, 0, 64, 0);
        var previous = AimTargetFeatures.MISSING;
        int anchor = AimAttackWindow.BEFORE;
        for (int i = 0; i < AimCapture.WINDOW_TICKS; i++) {
            long now = 1000L + i * 50L;
            var tick = new AimMLCheck.AimFrame(new Rotation(1, 0), true, motion.tick(1, 0), now, 50, 0, actor, false);
            frames.add(tick);
            if (i < anchor) {
                window.append(tick, false);
                continue;
            }
            if (i == anchor) {
                tick.mark(42);
                motion.attack();
                window.attack(0, true);
            }
            var snapshot = new AimPositionHistory.Snapshot(now, new Location(world, 0, 64, 3), 0, false);
            previous = AimTargetFeatures.capture(actor, false, now, mob, snapshot, previous);
            window.targets.add(previous);
        }
        var input = AimInputFrame.window(AimMLCheck.collectFrames(frames, window, anchor));
        assertTrue(window.includesMob);
        assertEquals(0.0, input.fields().get("targetValid").get(anchor - 1));
        assertEquals(1.0, input.fields().get("targetValid").get(anchor));
        assertEquals(Math.toDegrees(Math.atan2(1.62 - 0.5, 3)), input.fields().get("bearingPitch").get(anchor), 1e-4);
        assertEquals(1., input.fields().get("attackPhase").get(anchor));
        assertEquals(0., input.fields().get("ticksSinceAttack").get(anchor));
        assertEquals(0., input.fields().get("attackPhase").get(anchor - 1));
        assertEquals(0., input.fields().get("attackPhase").get(anchor + 1));
        assertNull(AimSampleQuality.rejectionReason(input.archivedChannels(AimCapture.PACKETS)));
    }
}
