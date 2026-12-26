package dev.florium.anticheat.gui.impl;

import dev.florium.anticheat.api.neural.PassiveProfile;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PassiveProfileGuiTest {
    @Test void aimWindowWithoutCombatReportKeepsItsScore() {
        var summary = new PassiveProfile.Summary(UUID.randomUUID(), "test", 0, "aim-model",
                Map.of("aim-model", List.of(0.6, 1.0)));
        var window = new PassiveProfile.Window(UUID.randomUUID(), 0, "aim", "named-v1",
                List.of(), List.of(), Map.of("yaw", List.of(0.1)));
        var card = PassiveProfile.Card.from(new PassiveProfile.Entry(summary, window, null));
        assertEquals(0, card.attacks());
        var panel = PassiveProfileGui.reportPanel(card, true);
        assertEquals(Material.RED_STAINED_GLASS_PANE, panel.material());
        assertTrue(panel.title().endsWith("0.8000"));
    }

    @Test void shortReportStillShowsItsActualScore() {
        var card = new PassiveProfile.Card(UUID.randomUUID(), 0, "aim", null, 3, List.of(0.0), true);
        var panel = PassiveProfileGui.reportPanel(card, true);
        assertEquals(Material.LIME_STAINED_GLASS_PANE, panel.material());
        assertTrue(panel.title().endsWith("0.0000"));
    }

    @Test void unavailableScoresGetANeutralPanelInsteadOfAZeroAverage() {
        for (var scores : List.<List<Double>>of(List.of(), Arrays.asList(0.5, null),
                List.of(Double.NaN), List.of(-1.0), List.of(1.1))) {
            var card = new PassiveProfile.Card(UUID.randomUUID(), 0, "xray", null, 0, scores, false);
            var panel = PassiveProfileGui.reportPanel(card, true);
            assertEquals(Material.GRAY_STAINED_GLASS_PANE, panel.material());
            assertFalse(panel.title().contains("AVG"));
        }
    }
}
