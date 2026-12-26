package dev.florium.anticheat.checks;

import dev.florium.anticheat.api.config.ServerReport.Settings;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelSettingsTest {
    @AfterEach void clear() {
        Checks.shutdown();
    }

    @Test void panelOverridesOnlyTheSelectedDetectorAndKeepsLocalFallback() {
        var aim = new AimMLCheck(null);
        aim.applyConfig(Map.of("model", "local-aim"));
        var crystal = new CrystalMLCheck(null);
        Checks.getInstances().put(AimMLCheck.class, aim);
        Checks.getInstances().put(CrystalMLCheck.class, crystal);
        Checks.registerLocalRule(aim);
        Checks.registerLocalRule(crystal);
        var local = Checks.report(0, 10, 20).checks().get("aim_ml").rule();
        Checks.applySettings(new Settings(1, Map.of("aim_ml", local.withModel("advanced"))));
        var report = Checks.report(0, 10, 20);
        assertEquals("advanced", report.checks().get("aim_ml").rule().model());
        assertEquals("local-aim", report.checks().get("aim_ml").localModel());
        assertEquals("default", crystal.model());
        assertThrows(Checks.ManagedModelException.class, () -> Checks.selectModel(AimMLCheck.class, "local-aim"));
        var playerCheck = new AimMLCheck(null);
        playerCheck.reloadFrom(aim);
        assertEquals("advanced", playerCheck.model());
        Checks.applySettings(new Settings(2, Map.of("aim_ml", local.withModel(null))));
        assertEquals("local-aim", aim.model());
        Checks.applySettings(new Settings(3, Map.of("aim_ml", local.withModel("advanced"))));
        Checks.applySettings(new Settings(4, Map.of()));
        assertEquals("local-aim", aim.model());
    }
}
