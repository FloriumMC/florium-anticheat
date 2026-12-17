package dev.florium.anticheat.checks.combat.aim;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.RotationEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.util.Vector;

import java.util.Deque;
import java.util.LinkedList;

public final class AimGcdCheck extends Check {

    private final Deque<Float> delays = new LinkedList<>();

    public AimGcdCheck(PlayerProfile profile) {
        super(profile, "aim_gcd", Category.COMBAT, "Aim (gcd)", "Rotation sensitivity grid check");
        experimental = true;
    }

    double violations = 0;

    @Override
    public void event(Object event) {
        if (!(event instanceof RotationEvent e)) {
            return;
        }

        Rotation absDelta = e.getDelta().absolute();

        float pitch = absDelta.pitch();
        float yaw = absDelta.yaw();
        if ((yaw > 0.0f || pitch > 0.0f) && profile.getPlayer().getVelocity().multiply(new Vector(1, 0, 1)).length() > 0.1) {
            delays.add(pitch);
        }

    }

    private static String format(double value) {
        return String.format(
                java.util.Locale.US,
                "%.6f",
                value
        );
    }
}
