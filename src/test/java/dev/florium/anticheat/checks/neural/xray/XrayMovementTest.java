package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.api.neural.XrayCapture;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class XrayMovementTest {
    private final XrayMiningHistory history = new XrayMiningHistory(3);

    private List<XrayMiningHistory.Window> packet(long time) {
        var frame = new MovementFrameEvent(new Rotation(2, 1), true, false, time, new Location(null, 0, 0, 0));
        return history.movement(frame, 1.62, new Vector());
    }

    @Test void severalBreaksAnnotateOnePacketAndOnlyMovementAdvancesTheWindow() {
        for (int i = 0; i < 24; i++) assertTrue(packet(500).isEmpty());
        history.recordBreak(new Location(null, 1, 0, 0), "IRON_ORE", 500);
        history.recordBreak(new Location(null, 2, 0, 0), "IRON_ORE", 500);
        history.recordBreak(new Location(null, 3, 0, 0), null, 500);
        assertTrue(packet(500).isEmpty());
        for (int i = 1; i < 10; i++) assertTrue(packet(30_000).isEmpty());
        var ready = packet(30_000);
        assertEquals(1, ready.size());
        var input = ready.getFirst().input();
        assertEquals(32, input.archivedChannels(XrayCapture.ROUTE).getFirst().size());
        var fields = input.fields();
        assertEquals(21, fields.get("oreTarget").indexOf(1.));
        assertEquals(3., fields.get("blockBreaks").get(21));
        assertEquals(2., fields.get("oreBreaks").get(21));
        assertEquals(0., fields.get("blockBreaks").get(22));
        assertEquals(2., fields.get("deltaYaw").get(22));
        assertEquals(29_500., fields.get("millisFromOre").get(22));
        assertTrue(history.finishPending().isEmpty());
    }

    @Test void resetClearsBothUnmarkedBreaksAndOpenWindows() {
        history.recordBreak(new Location(null, 1, 0, 0), "IRON_ORE", 1);
        packet(2);
        history.recordBreak(new Location(null, 5, 0, 0), "GOLD_ORE", 3);
        history.reset();
        for (int i = 0; i < 32; i++) assertTrue(packet(i).isEmpty());
        assertTrue(history.finishPending().isEmpty());
    }
}
