package dev.florium.anticheat.player.rotation;

import dev.florium.anticheat.geometry.MathUtil;

public record Rotation(float yaw, float pitch) {
    public static final Rotation ZERO = new Rotation(0.0F, 0.0F);

    public Rotation deltaFrom(Rotation previous) {
        return new Rotation(MathUtil.wrapDegrees(yaw - previous.yaw), pitch - previous.pitch);
    }

    public Rotation absolute() {
        return new Rotation(Math.abs(yaw), Math.abs(pitch));
    }
}
