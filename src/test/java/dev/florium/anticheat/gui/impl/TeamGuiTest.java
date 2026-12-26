package dev.florium.anticheat.gui.impl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TeamGuiTest {
    @Test void headsOnLaterPagesKeepTheirPlayerAndFooterIsNeverAHead() {
        assertEquals(44, TeamGui.rowIndex(0, 44, 60));
        assertEquals(-1, TeamGui.rowIndex(0, 45, 60));
        assertEquals(45, TeamGui.rowIndex(1, 0, 60));
        assertEquals(59, TeamGui.rowIndex(1, 14, 60));
        assertEquals(-1, TeamGui.rowIndex(1, 15, 60));
    }
}
