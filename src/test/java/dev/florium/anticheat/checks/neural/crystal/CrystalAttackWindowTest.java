package dev.florium.anticheat.checks.neural.crystal;

import dev.florium.anticheat.checks.neural.crystal.adapters.CrystalMotion;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CrystalAttackWindowTest {
    private final CrystalAttackWindow window = new CrystalAttackWindow();
    private final CrystalMotion motion = new CrystalMotion();

    @Test void packetAgesIgnoreServerTimeAndResetOnBoundaries() {
        var pose = new Location(null, 0, 0, 0);
        var turn = new MovementFrameEvent(new Rotation(3, 2), true, false, 500, pose);
        var hit = motion.sample(turn, true, 2, 0, 0, false, 0, 0, 0, 0, 0);
        assertEquals(0, hit.ticksSinceAttack());
        assertEquals(1, hit.packets());
        var ground = new MovementFrameEvent(Rotation.ZERO, false, false, 500, pose);
        var idle = motion.sample(ground, false, 0, 0, 0, false, 0, 0, 0, 0, 0);
        assertEquals(1, idle.ticksSincePlace());
        assertEquals(1, idle.ticksSinceAttack());
        assertEquals(-3, idle.accelYaw());
        assertEquals(0, idle.millis());
        assertEquals(0, idle.packets());
        assertEquals(2, tick(1000, false, 0).ticksSinceAttack());
        motion.reset();
        assertEquals(255, tick(1001, false, 0).ticksSinceAttack());
    }

    private CrystalInputFrame tick(int index, boolean placement, int hits) {
        var frame = new MovementFrameEvent(Rotation.ZERO, false, false, index * 50L, new Location(null, 0, 0, 0));
        return motion.sample(frame, placement, hits, index, 0, false, 0, 0, 0, 0, 0);
    }

    @Test void placementsDoNotStartAndHitsStackWithoutMovingAnchor() {
        for (int i = 0; i < 40; i++) {
            if (i == 39) assertFalse(window.start(true));
            assertNull(window.append(tick(i, i == 39, 0)));
        }
        assertTrue(window.start(false));
        assertFalse(window.start(false));
        assertNull(window.append(tick(40, true, 2)));
        for (int i = 41; i < 55; i++) {
            if (i == 43) assertFalse(window.start(false));
            assertNull(window.append(tick(i, false, i == 43 ? 1 : 0)));
        }
        var rows = window.append(tick(55, false, 0));
        assertEquals(32, rows.size());
        for (int i = 0; i < 32; i++) assertEquals(24 + i, rows.get(i).distance());
        var fields = CrystalInputFrame.window(rows).fields();
        assertEquals(1., fields.get("placement").get(15));
        assertEquals(1., fields.get("placement").get(16));
        assertEquals(2., fields.get("attacksInTick").get(16));
        assertEquals(fields.get("attackCrystal"), fields.get("attackPhase"));
        assertEquals(0., fields.get("attackPhase").get(15));
        assertEquals(1., fields.get("attackPhase").get(16));
        assertEquals(1., fields.get("attackCrystal").get(19));
        assertTrue(window.start(false));
    }

    @Test void boundaryDiscardsPartialWindowAndRequiresRealHistory() {
        for (int i = 0; i < 16; i++) assertNull(window.append(tick(i, false, 0)));
        assertTrue(window.start(false));
        assertNull(window.append(tick(16, false, 1)));
        window.reset();
        for (int i = 0; i < 16; i++) {
            assertFalse(window.start(false));
            assertNull(window.append(tick(i, false, 1)));
        }
        assertTrue(window.start(false));
    }
}
