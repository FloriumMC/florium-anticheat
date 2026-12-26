package dev.florium.anticheat.checks;

import dev.florium.anticheat.api.config.ServerReport.Settings;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.checks.neural.crystal.CrystalMLCheck;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ModelSettingsTest {
    @Test void customSettingsFollowYamlPanelReloadAndReset() {
        var aim = new AimMLCheck(null);
        var yaml = new YamlConfiguration();
        yaml.set("aim_ml.private", "not a declared option");
        CheckConfig.load(aim, yaml, List.of(), Logger.getAnonymousLogger());
        assertEquals(false, yaml.get("aim_ml.inference_mobs"));
        Checks.getInstances().put(AimMLCheck.class, aim);
        Checks.registerLocalRule(aim);
        var check = Checks.report(0, 10, 20).checks().get("aim_ml");
        assertEquals("Aim (ML)", check.definition().name());
        assertEquals(Map.of("inference_mobs", false), check.rule().options());
        assertEquals(check.rule().options().keySet(), check.definition().parameters().keySet());
        var remote = check.rule().withModel("panel").withParameters(Map.of("inference_mobs", true));
        Checks.applySettings(new Settings(1, Map.of("aim_ml", remote)));
        var player = new AimMLCheck(null);
        player.reloadFrom(aim);
        assertEquals(true, player.getConfig().get("inference_mobs"));
        assertEquals("panel", player.model());
        assertEquals(false, yaml.get("aim_ml.inference_mobs"));
        Checks.applySettings(new Settings(2, Map.of("aim_ml", remote.withParameters(Map.of()))));
        assertEquals(false, aim.getConfig().get("inference_mobs"));
        Checks.applySettings(new Settings(3, Map.of("aim_ml", remote)));
        Checks.applySettings(new Settings(4, Map.of()));
        assertEquals(check.rule(), Checks.report(0, 10, 20).checks().get("aim_ml").rule());
    }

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
