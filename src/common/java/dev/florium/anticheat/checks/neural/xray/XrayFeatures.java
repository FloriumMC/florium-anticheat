package dev.florium.anticheat.checks.neural.xray;

import dev.florium.anticheat.geometry.MathUtil;
import org.bukkit.Location;
import org.bukkit.util.Vector;

/** Один кадр поломки руды. Углы в градусах, расстояния в блоках, скорость в блоках за тик. */
public record XrayFeatures(
        double dx, double dy, double dz,
        double distance,
        double yawError, double pitchError,
        double velocityX, double velocityY, double velocityZ,
        double deltaYaw, double deltaPitch
) {
    public static XrayFeatures between(Location eye, Location target, Location previousLook, Vector velocity) {
        // Вектор от глаз игрока к центру руды.
        double dx = target.getX() - eye.getX();
        double dy = target.getY() - eye.getY();
        double dz = target.getZ() - eye.getZ();
        double horizontalDistance = Math.hypot(dx, dz);
        double distance = Math.hypot(horizontalDistance, dy);

        // Minecraft: yaw=0 смотрит вдоль +Z, положительный pitch смотрит вниз.
        double targetYaw = MathUtil.yawTo(dx, dz);
        double targetPitch = MathUtil.pitchTo(dy, horizontalDistance);
        double yawError = horizontalDistance < 1.0e-9 ? 0 : MathUtil.wrapDegrees(targetYaw - eye.getYaw());
        double pitchError = targetPitch - eye.getPitch();

        // Текущий вектор скорости Bukkit. Знак каждой компоненты задаёт направление.
        double velocityX = velocity.getX();
        double velocityY = velocity.getY();
        double velocityZ = velocity.getZ();
        // Поворот камеры с последнего серверного тика до поломки руды.
        double deltaYaw = MathUtil.wrapDegrees(eye.getYaw() - previousLook.getYaw());
        double deltaPitch = eye.getPitch() - previousLook.getPitch();

        return new XrayFeatures(dx, dy, dz, distance, yawError, pitchError,
                velocityX, velocityY, velocityZ, deltaYaw, deltaPitch);
    }
}
