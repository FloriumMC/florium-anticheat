package dev.florium.anticheat.checks.combat.attack;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.api.config.ServerReport.Parameter;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.player.PlayerProfile;

import java.util.ArrayDeque;

public final class CriticalStepCheck extends Check {
    public CriticalStepCheck(PlayerProfile profile) {
        super(profile, "attack_analysis", Category.COMBAT, "Attack (analysis)", "Complex attack analysis");
        localCfg.put("ideal_crits_blocktime", 1000);
        settingDetails.put("ideal_crits_blocktime", new Parameter("Блокировка атак, мс", Parameter.Kind.INTEGER, 0d, null));
    }

    private final ArrayDeque<Double> verticalSteps = new ArrayDeque<>(25);

    @Override
    public void event(Object event) {
        if (!(event instanceof UseEntityEvent interaction) || !interaction.isAttack()) return;
        double step = profile.getTo().getY() - profile.getFrom().getY();
        if (verticalSteps.size() > 24) verticalSteps.removeFirst();
        if (step != 0) verticalSteps.addLast(step);
        if (verticalSteps.size() < 24 || MathUtil.distinctCount(verticalSteps) != 1) return;
        alert("ideal crits", 1);
        long duration = ((Number) localCfg.get("ideal_crits_blocktime")).longValue();
        profile.setAttackBlockToTime(System.currentTimeMillis() + duration);
    }
}
