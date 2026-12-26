package dev.florium.anticheat.checks.neural;

import dev.florium.anticheat.events.ClientTickEvent;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MovementFrameTest {
    @Test void tickSignalsNeedNoPlayerOrFrame() {
        for (var def : NeuralCheckRegistry.all()) {
            var check = def.factory().apply(null);
            for (int i = 0; i < 64; i++) {
                check.event(new ServerTickEvent(i));
                check.event(ClientTickEvent.INSTANCE);
            }
        }
    }

    @Test void positionAndGroundPacketsNeverRepeatTheLastTurn() {
        var pose = new Location(null, 1, 2, 3, 10, 4);
        for (boolean position : new boolean[]{true, false}) {
            var frame = new MovementFrameEvent(new Rotation(10, 4), false, position, 50, pose);
            assertEquals(Rotation.ZERO, frame.delta());
            assertEquals(10, frame.location().getYaw());
            assertEquals(3.62, frame.eye(1.62).getY());
            assertEquals(2, frame.location().getY());
        }
    }
}
