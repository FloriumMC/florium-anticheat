package dev.florium.anticheat.predictionengine;

import static dev.florium.anticheat.compat.common.OptionalAttributes.*;

import dev.florium.anticheat.compat.common.ServerCompatibility;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

final class PredictionEngine {
    enum Mode { WALK, WATER, LAVA, FLIGHT, GLIDE, ROCKET }

    record Step(Mode mode, Vector movement, Vector velocity, boolean grounded, boolean jumped,
                Vector beforeBoost, boolean inWeb) {}

    private static final float RAD = (float) Math.PI / 180F;
    final CollisionResolver blocks;
    final boolean modern;
    double speed = 0.1, jumpPower = 0.42F, gravity = 0.08, step = 0.6;
    double sneakFactor = 0.3F, useFactor = 1, efficiency, waterEfficiency, drag = 1, bounce;
    double flightSpeed = 0.05F;
    int levitation = -1, rockets;
    boolean slowFalling, dolphin, swimming, sneaking, snowBoots, reportedGround, serverGliding, inWeb;
    private final float yaw, pitch;
    private final Vector look;

    PredictionEngine(CollisionResolver blocks, boolean modern, float yaw, float pitch) {
        this.blocks = blocks;
        this.modern = modern;
        this.yaw = yaw * RAD;
        this.pitch = pitch * RAD;
        float cos = MovementTrig.cos(this.pitch);
        look = new Vector(-MovementTrig.sin(this.yaw) * cos, -MovementTrig.sin(this.pitch), MovementTrig.cos(this.yaw) * cos);
    }

    void read(Player player, MovementInputState.Snapshot input, boolean crouching, boolean useEffects) {
        speed = attr(player, MOVEMENT_SPEED, player.getWalkSpeed() * 0.5);
        jumpPower = (float) (attr(player, JUMP_STRENGTH, 0.42F) * blocks.jumpFactor)
                + 0.1F * (amplifier(player, PotionEffectType.JUMP_BOOST) + 1);
        gravity = player.hasGravity() ? attr(player, GRAVITY, 0.08) : 0;
        step = attr(player, STEP_HEIGHT, 0.6);
        sneaking = crouching;
        sneakFactor = attr(player, SNEAKING_SPEED, 0.3F);
        useFactor = !player.isHandRaised() ? 1 : useEffects
                ? ServerCompatibility.get().itemUseSpeedMultiplier(player) : 0.2F;
        efficiency = Math.clamp(attr(player, MOVEMENT_EFFICIENCY, 0), 0, 1);
        waterEfficiency = Math.clamp(attr(player, WATER_MOVEMENT_EFFICIENCY, 0), 0, 1);
        blocks.friction = modified(blocks.friction, attr(player, FRICTION_MODIFIER, 1));
        drag = attr(player, AIR_DRAG_MODIFIER, 1);
        bounce = attr(player, BOUNCINESS, 0);
        levitation = amplifier(player, PotionEffectType.LEVITATION);
        slowFalling = player.hasPotionEffect(PotionEffectType.SLOW_FALLING);
        dolphin = player.hasPotionEffect(PotionEffectType.DOLPHINS_GRACE);
        swimming = player.isSwimming();
        flightSpeed = input.flightAllowed() ? input.flyingSpeed() : Math.abs(player.getFlySpeed()) * 0.5;
        var boots = player.getInventory().getBoots();
        snowBoots = boots != null && boots.getType() == Material.LEATHER_BOOTS;
    }

    Step simulate(Mode mode, Vector start, boolean ground, boolean sprint, double moveSpeed,
                  int strafe, int forward, int vertical) {
        return simulate(mode, start, ground, sprint, moveSpeed, strafe, forward, vertical, useFactor);
    }

    Step simulate(Mode mode, Vector start, boolean ground, boolean sprint, double moveSpeed,
                  int strafe, int forward, int vertical, double itemFactor) {
        Vector v = start.clone();
        if (mode == Mode.WATER || mode == Mode.LAVA) {
            Vector flow = blocks.current;
            if (flow.lengthSquared() > 0) {
                if (Math.abs(v.getX()) < 0.003 && Math.abs(v.getZ()) < 0.003 && flow.lengthSquared() < 0.0045 * 0.0045)
                    flow = flow.clone().normalize().multiply(0.0045);
                v.add(flow);
            }
        }
        snap(v, modern);
        boolean falling = v.getY() <= 0;
        double g = slowFalling && falling ? Math.min(gravity, 0.01) : gravity;
        float scale = 0.98F * (float) itemFactor;
        if (sneaking && mode == Mode.WALK) scale *= (float) sneakFactor;
        double resistance = 0;
        boolean gliding = mode == Mode.GLIDE || mode == Mode.ROCKET;
        boolean jumped = (mode == Mode.WALK || gliding) && ground && vertical > 0 && jumpPower > 1e-5;
        if (jumped) {
            v.setY(Math.max(v.getY(), jumpPower));
            if (sprint) {
                v.setX(v.getX() - MovementTrig.sin(yaw) * 0.2F);
                v.setZ(v.getZ() + MovementTrig.cos(yaw) * 0.2F);
            }
        }
        float friction = (float) blocks.friction;
        switch (mode) {
            case GLIDE, ROCKET -> glide(v, g);
            case WALK, FLIGHT -> {
                boolean flight = mode == Mode.FLIGHT;
                if (flight) v.setY(v.getY() + vertical * flightSpeed * 3);
                double acceleration = ground && friction > 0
                        ? (float) moveSpeed * (0.21600002F / (friction * friction * friction))
                        : flight ? flightSpeed * (sprint ? 2 : 1) : sprint ? 0.025999999F : 0.02F;
                accelerate(v, strafe, forward, scale, acceleration);
                if (blocks.ladder && !flight) {
                    v.setX(Math.clamp(v.getX(), -0.15F, 0.15F));
                    v.setZ(Math.clamp(v.getZ(), -0.15F, 0.15F));
                    v.setY(Math.max(v.getY(), sneaking && !blocks.scaffolding ? 0 : -0.15F));
                }
            }
            case WATER -> {
                v.setY(v.getY() + vertical * 0.04F);
                if (swimming && (look.getY() <= 0 || vertical > 0 || blocks.submerged)) {
                    v.setY(v.getY() + (look.getY() - v.getY()) * (look.getY() < -0.2 ? 0.085 : 0.06));
                }
                double depth = waterEfficiency * (ground ? 1 : 0.5);
                double base = sprint ? 0.9F : 0.8F;
                resistance = dolphin ? 0.96F : (float) (base + (0.54600006F - base) * depth);
                accelerate(v, strafe, forward, scale, (float) (0.02F + (moveSpeed - 0.02F) * depth));
            }
            case LAVA -> {
                if (vertical > 0) v.setY(v.getY() + 0.04F);
                accelerate(v, strafe, forward, scale, 0.02F);
            }
        }

        boolean stuck = blocks.stuck != null && !(blocks.powder && snowBoots);
        if (inWeb) {
            horizontal(v, blocks.weaving ? 0.5 : 0.25);
            v.setY(v.getY() * (blocks.weaving ? 0.25 : 0.05F));
        } else if (stuck) v.multiply(blocks.stuck);
        Vector movement = blocks.move(v, ground, step, mode == Mode.WALK && sneaking, gliding);
        boolean hitX = Math.abs(v.getX() - movement.getX()) > 1e-7;
        boolean hitZ = Math.abs(v.getZ() - movement.getZ()) > 1e-7;
        boolean hitY = v.getY() != movement.getY();
        boolean landed = hitY && v.getY() < 0
                || mode == Mode.WALK && ground && reportedGround && v.getY() == 0 && blocks.supported();
        double restitution = sneaking ? 0 : bounce;
        if (inWeb || stuck) v.zero();
        if (hitX) v.setX(-v.getX() * restitution);
        if (hitZ) v.setZ(-v.getZ() * restitution);
        if (hitY) {
            if (landed && !sneaking) restitution = Math.max(restitution, blocks.landingBounce(movement));
            v.setY(-v.getY() * restitution);
        }
        if (blocks.slime && landed && !sneaking && Math.abs(v.getY()) < 0.1) {
            horizontal(v, 0.4 + Math.abs(v.getY()) * 0.2);
        }
        if (!gliding && mode != Mode.FLIGHT)
            horizontal(v, blocks.speedFactor + (1 - blocks.speedFactor) * efficiency);
        if (mode == Mode.WALK && (blocks.ladder || blocks.powder && snowBoots)
                && (hitX || hitZ || vertical > 0)) v.setY(0.2);
        switch (mode) {
            case WALK, FLIGHT -> {
                horizontal(v, (ground ? friction : 1F) * modified(0.91F, drag));
                if (mode == Mode.FLIGHT) v.setY(v.getY() * 0.6);
                else {
                    double y = v.getY();
                    y += levitation < 0 ? -g : (0.05 * (levitation + 1) - y) * 0.2;
                    v.setY(y * modified(0.98F, drag));
                }
            }
            case WATER, LAVA -> {
                boolean hot = mode == Mode.LAVA;
                if (hot && !blocks.shallowLava) v.multiply(0.5);
                else {
                    horizontal(v, hot ? 0.5 : resistance);
                    double y = v.getY() * 0.8F;
                    if (!sprint && g != 0) {
                        y = falling && Math.abs(y - 0.005) >= 0.003 && Math.abs(y - g / 16) < 0.003
                                ? -0.003 : y - g / 16;
                    }
                    v.setY(y);
                }
                if (hot) v.setY(v.getY() - g / 4);
                if ((hitX || hitZ) && blocks.canSurface(movement, v)) v.setY(0.3F);
            }
            case GLIDE, ROCKET -> {}
        }
        if (blocks.bubble > 0) v.setY(Math.min(0.7, v.getY() + 0.06));
        if (blocks.bubble < 0) v.setY(Math.max(-0.3, v.getY() - 0.03));
        if (blocks.honey && !landed && v.getY() < -0.1568) {
            double before = v.getY() / 0.98 + 0.08;
            if (before < -0.13) horizontal(v, -0.05 / before);
            v.setY(-0.13 * 0.98);
        }
        Vector beforeBoost = null;
        if (mode == Mode.ROCKET && rockets > 0) {
            if (landed) beforeBoost = v.clone();
            double retained = Math.scalb(1.0, -rockets);
            v.multiply(retained).add(look.clone().multiply(1.7 * (1 - retained)));
        }
        return new Step(mode, movement, v, landed, jumped, beforeBoost, inWeb);
    }

    private void accelerate(Vector v, int strafe, int forward, float scale, double acceleration) {
        if (strafe == 0 && forward == 0) return;
        double x = strafe * scale, z = forward * scale;
        double magnitude = x * x + z * z;
        if (magnitude < 1e-7) return;
        double factor = acceleration / Math.max(1, Math.sqrt(magnitude));
        double sin = MovementTrig.sin(yaw), cos = MovementTrig.cos(yaw);
        v.setX(v.getX() + (x * cos - z * sin) * factor);
        v.setZ(v.getZ() + (x * sin + z * cos) * factor);
    }

    private void glide(Vector v, double g) {
        double speed = Math.hypot(v.getX(), v.getZ());
        double length = Math.hypot(look.getX(), look.getZ());
        double lift = Math.cos(pitch) * Math.cos(pitch);
        v.setY(v.getY() + g * (lift * 0.75 - 1));
        if (length > 0) {
            double x = look.getX() / length, z = look.getZ() / length;
            double dive = Math.max(0, -v.getY() * 0.1 * lift);
            double climb = pitch < 0 ? -speed * Math.sin(pitch) * 0.04 : 0;
            v.setY(v.getY() + dive + climb * 3.2);
            v.setX((v.getX() + x * (dive - climb)) * 0.9 + x * speed * 0.1);
            v.setZ((v.getZ() + z * (dive - climb)) * 0.9 + z * speed * 0.1);
        }
        horizontal(v, 0.99F);
        v.setY(v.getY() * 0.98F);
    }

    static void snap(Vector v, boolean modern) {
        if (modern) {
            if (v.getX() * v.getX() + v.getZ() * v.getZ() < 9e-6) v.setX(0).setZ(0);
        } else {
            if (Math.abs(v.getX()) < 0.003) v.setX(0);
            if (Math.abs(v.getZ()) < 0.003) v.setZ(0);
        }
        if (Math.abs(v.getY()) < 0.003) v.setY(0);
    }

    private static void horizontal(Vector v, double factor) {
        v.setX(v.getX() * factor).setZ(v.getZ() * factor);
    }

    private static float modified(double base, double factor) {
        return (float) Math.clamp(1 - (1 - base) * factor, 0, 1);
    }

    private static int amplifier(Player player, PotionEffectType type) {
        var effect = player.getPotionEffect(type);
        return effect == null ? -1 : effect.getAmplifier();
    }

    private static double attr(Player player, Attribute key, double fallback) {
        var value = key == null ? null : player.getAttribute(key);
        if (value == null) return fallback;
        double amount = value.getValue();
        return Double.isFinite(amount) ? Math.max(0, amount) : fallback;
    }
}
