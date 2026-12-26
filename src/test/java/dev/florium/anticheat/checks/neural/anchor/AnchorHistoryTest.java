package dev.florium.anticheat.checks.neural.anchor;

import dev.florium.anticheat.neural.NeuralWindow;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnchorHistoryTest {
    @Test void shortHistoryWaitsForRealPacketsInsteadOfPadding() {
        var windows = new ArrayList<NeuralWindow>();
        var history = new AnchorHistory(windows::add);
        var action = new AnchorHistory.Action(AnchorHistory.ActionKind.PLACE_ANCHOR, new Vector(1, 1, 1), null);
        var explosion = new AnchorHistory.Action(AnchorHistory.ActionKind.DETONATE_ANCHOR, action.center(), null);
        for (int i = 0; i < 32; i++) {
            assertTrue(windows.isEmpty());
            history.add(new AnchorHistory.Tick(new Vector(), 0, 0, i, 0, 0, i == 7,
                    i == 2 ? List.of(action) : i == 4 ? List.of(explosion) : List.of(), false));
        }
        assertEquals(1, windows.size());
        var fields = windows.getFirst().fields();
        assertEquals(2, fields.get("placedAnchor").indexOf(1.));
        assertEquals(4, fields.get("explodedAnchor").indexOf(1.));
        for (int i = 0; i < 32; i++) {
            assertEquals((double) i, fields.get("deltaYaw").get(i));
            assertEquals(i == 4 || i == 7 ? 1. : 0., fields.get("attackPhase").get(i));
        }
    }
}
