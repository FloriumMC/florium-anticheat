package dev.florium.anticheat.predictionengine;

import dev.florium.anticheat.predictionengine.PredictionEngine.Mode;
import dev.florium.anticheat.predictionengine.PredictionEngine.Step;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Owned by one serial prediction queue. Never reads the player or live world. */
final class MovementSimulation {
    private static final double POSITION_EPSILON_SQUARED = 4e-8;
    private static final int MAX_IMPULSES = 8;
    private static final int HELD_JUMP_DELAY = 10;
    static final int ITEM_TRANSITION_TICKS = 2;
    private final ArrayDeque<Impulse> pending = new ArrayDeque<>();
    private final HashMap<UUID, Integer> rockets = new HashMap<>();
    private final Vector remainder = new Vector();
    private Vector velocity = new Vector();
    private long confirmed;
    private boolean attackSlowdown;
    private double lastUseFactor = 1, requestedUseFactor = 1;
    private int useTransitionTicks;
    private boolean ready, grounded;
    private boolean webContact;
    private int glideRequest, glideExit, glideCarry, landingTicks, pistonTicks, jumpDelay;
    private Vector piston, beforeBoost;
    private long ping;
    private record Impulse(long sequence, Vector value, boolean additive) {}
    private record Match(Step step, double error, int consumed) {}

    void reset() {
        ready = grounded = false;
        webContact = false;
        attackSlowdown = false;
        lastUseFactor = requestedUseFactor = 1;
        useTransitionTicks = 0;
        remainder.zero();
        velocity.zero();
        pending.clear();
        rockets.clear();
        confirmed = glideRequest = glideExit = glideCarry = landingTicks = pistonTicks = jumpDelay = 0;
        piston = beforeBoost = null;
    }

    void impulse(long sequence, Vector value, boolean additive) {
        if (!Double.isFinite(value.lengthSquared())) return;
        if (pending.size() >= MAX_IMPULSES) reset();
        pending.addLast(new Impulse(sequence, value.clone(), additive));
    }

    void startRocket(UUID id, int duration) {
        rockets.put(id, Math.clamp(duration, 1, 200));
    }

    void stopRocket(UUID id) { rockets.remove(id); }
    void requestGlide() { glideRequest = 3; }
    void attack() { attackSlowdown = true; }

    void itemUse(double factor) {
        if (!Double.isFinite(factor) || factor < 0) return;
        if (requestedUseFactor == factor && (factor == 1 || useTransitionTicks > 0)) return;
        requestedUseFactor = factor;
        useTransitionTicks = ITEM_TRANSITION_TICKS;
    }

    private double alternateUseFactor(double observed) {
        double previous = lastUseFactor;
        lastUseFactor = observed;
        if (useTransitionTicks > 0 && observed != requestedUseFactor) {
            useTransitionTicks--;
            return requestedUseFactor;
        }
        useTransitionTicks = 0;
        if (previous != observed) requestedUseFactor = observed;
        return previous;
    }

    void piston(Vector direction) {
        piston = direction.clone();
        pistonTicks = 4;
    }

    record Frame(PredictionEngine tick, MovementInputState.Snapshot input, Vector actual,
                 boolean position, boolean tickEnd, boolean flying, boolean elytra, boolean sprint,
                 boolean serverSprint, boolean endingUse, long ping, String exemption, long confirmed,
                 List<Consumer<MovementSimulation>> changes) {}

    SimulationResult advance(Frame frame) {
        frame.changes.forEach(change -> change.accept(this));
        confirmed = frame.confirmed;
        ping = frame.ping;
        var tick = frame.tick;
        var actual = frame.actual;
        String uncertainty = frame.exemption;
        var space = tick.blocks;
        boolean gliding = tick.serverGliding;
        boolean starting = (glideRequest > 0 || glideCarry > 0) && !grounded && frame.elytra;
        boolean airborneGlide = !grounded && (gliding || starting);
        if (!ready) {
            if (!frame.position) return SimulationResult.unavailable("initializing");
            ready = true;
            grounded = space.supported();
            webContact = space.touchesWeb(null, airborneGlide, tick.modern);
            velocity.setY(grounded ? -0.08 * 0.98F : 0);
            return SimulationResult.unavailable("initializing");
        }
        if (frame.tickEnd) tick.reportedGround = grounded;
        space.offset(remainder, airborneGlide);
        actual.subtract(remainder);
        if (frame.endingUse) itemUse(1);
        Mode mode = frame.flying ? Mode.FLIGHT : space.water ? Mode.WATER : space.lava ? Mode.LAVA
                : airborneGlide ? Mode.GLIDE : Mode.WALK;
        if (pistonTicks > 0 && actual.dot(piston) > 0.01) {
            double distance = Math.min(0.51, actual.dot(piston));
            actual.subtract(piston.clone().multiply(distance));
            uncertainty = "piston";
            pistonTicks = 0;
        }
        if (pistonTicks > 0) pistonTicks--;
        if (glideCarry > 0) glideCarry--;
        return predict(tick, frame.input, mode, actual, frame.position, frame.sprint, frame.serverSprint,
                starting && !gliding && mode == Mode.GLIDE, uncertainty);
    }

    SimulationResult predict(PredictionEngine tick, MovementInputState.Snapshot input, Mode mode, Vector actual,
                             boolean position, boolean sprint, boolean serverSprint, boolean allowWalk, String exemption) {
        boolean landing = landingTicks > 0;
        tick.rockets = rockets.size();
        Mode glideMode = tick.rockets > 0 ? Mode.ROCKET : Mode.GLIDE;
        if (tick.rockets > 0) {
            rockets.replaceAll((id, left) -> left - 1);
            rockets.values().removeIf(left -> left <= 0);
        }
        if (mode == Mode.GLIDE || mode == Mode.ROCKET) {
            mode = grounded ? Mode.WALK : glideMode;
            allowWalk = !grounded && (landing || allowWalk || glideExit > 0 || glideRequest > 0);
        }
        if (glideRequest > 0) glideRequest--;
        if (glideExit > 0) glideExit--;
        if (!input.inputKnown() || !input.jump()) jumpDelay = 0;
        else if (jumpDelay > 0) jumpDelay--;
        double alternateUse = alternateUseFactor(tick.useFactor);
        Match best = null;
        int required = 0;
        for (Impulse impulse : pending) {
            if (impulse.sequence <= confirmed) required++;
        }
        Mode alternate = landing && mode == Mode.WALK ? glideMode : allowWalk ? Mode.WALK : null;
        Vector start = velocity.clone();
        Vector fallback = beforeBoost;
        var iterator = pending.iterator();
        for (int applied = 0; ; applied++) {
            if (applied >= required) {
                for (int i = 0; i < (fallback == null ? 1 : 2); i++) {
                    Vector candidate = i == 0 ? start : fallback;
                    best = search(tick, input, mode, actual, candidate, applied, sprint, serverSprint, alternateUse, best);
                    if (alternate != null)
                        best = search(tick, input, alternate, actual, candidate, applied, sprint, serverSprint, alternateUse, best);
                    if (attackSlowdown && mode == Mode.WALK) {
                        Vector slowed = candidate.clone().multiply(new Vector(0.6, 1, 0.6));
                        best = search(tick, input, mode, actual, slowed, applied, false, serverSprint, alternateUse, best);
                    }
                    if (best.error < 1e-18) break;
                }
            }
            if (!iterator.hasNext()) break;
            Impulse impulse = iterator.next();
            if (impulse.additive) {
                start.add(impulse.value);
                if (fallback != null) fallback.add(impulse.value);
            } else {
                start.copy(impulse.value);
                fallback = null;
            }
        }
        attackSlowdown = false;
        if (!tick.blocks.available() || best == null || !Double.isFinite(best.error)
                || position && best.error > 1e-14 && !tick.blocks.scanMovement(actual)) {
            reset();
            return SimulationResult.unavailable("unloaded-area");
        }
        Step step = best.step;
        boolean glide = step.mode() == Mode.GLIDE || step.mode() == Mode.ROCKET;
        webContact = tick.blocks.touchesWeb(position ? actual : step.movement(), glide, tick.modern);
        if (position) remainder.zero();
        else {
            remainder.add(step.movement());
            if (remainder.lengthSquared() > POSITION_EPSILON_SQUARED) {
                reset();
                return SimulationResult.unavailable("missing-position");
            }
            exemption = "no-position";
        }
        for (int i = 0; i < best.consumed; i++) pending.removeFirst();
        if (step.jumped()) jumpDelay = HELD_JUMP_DELAY;
        velocity = step.velocity();
        beforeBoost = step.beforeBoost();
        if (!glide) landingTicks = 0;
        else if (landing) landingTicks--;
        else if (!grounded && step.grounded()) {
            landingTicks = 2 + (int) ((Math.clamp(ping, 0, 500) + 49) / 50);
        }
        grounded = step.grounded();
        if (grounded) {
            glideCarry = glideRequest = 0;
            if (glide) glideExit = 3;
        } else if (glide) {
            glideExit = 0;
            if (tick.serverGliding) glideCarry = 2;
        } else if (step.jumped()) {
            glideExit = 2;
        }
        String movementMode = step.mode().name();
        if (step.inWeb()) movementMode = step.mode() == Mode.WALK ? "WEB" : movementMode + "/WEB";
        return new SimulationResult(movementMode, actual, step.movement(), velocity, grounded,
                best.consumed != 0, exemption);
    }

    private Match search(PredictionEngine tick, MovementInputState.Snapshot input, Mode mode, Vector actual,
                         Vector start, int applied, boolean sprint, boolean serverSprint, double alternateUse, Match best) {
        boolean glide = mode == Mode.GLIDE || mode == Mode.ROCKET;
        tick.inWeb = tick.blocks.touchesWeb(null, glide, tick.modern);
        if (webContact && !tick.inWeb) {
            tick.inWeb = true;
            best = searchInputs(tick, input, mode, actual, start, applied, sprint, serverSprint, alternateUse, best);
            if (best.error < 1e-18) return best;
            tick.inWeb = false;
        }
        return searchInputs(tick, input, mode, actual, start, applied, sprint, serverSprint, alternateUse, best);
    }

    private Match searchInputs(PredictionEngine tick, MovementInputState.Snapshot input, Mode mode, Vector actual,
                               Vector start, int applied, boolean sprint, boolean serverSprint, double alternateUse, Match best) {
        boolean glide = mode == Mode.GLIDE || mode == Mode.ROCKET;
        if (glide && !grounded)
            return closest(best, tick.simulate(mode, start, false, false, 0, 0, 0, 0), actual, applied);
        int minX = input.inputKnown() ? input.strafe() : -1;
        int maxX = input.inputKnown() ? minX : 1;
        int minZ = input.inputKnown() ? input.forward() : -1;
        int maxZ = input.inputKnown() ? minZ : 1;
        if (glide) minX = maxX = minZ = maxZ = 0;
        boolean canRise = grounded || tick.blocks.ladder || tick.blocks.powder || mode != Mode.WALK;
        boolean canSink = mode == Mode.FLIGHT || mode == Mode.WATER;
        int minY = canSink ? -1 : 0, maxY = canRise ? 1 : 0;
        if (input.inputKnown()) {
            boolean jumpReady = !(mode == Mode.WALK || glide) || !grounded || jumpDelay == 0;
            minY = maxY = (canRise && input.jump() && jumpReady ? 1 : 0) - (canSink && input.shift() ? 1 : 0);
            if (tick.inWeb && mode == Mode.WALK && grounded && tick.blocks.supported()) {
                if (tick.reportedGround || actual.getY() <= 0) minY = 0;
                else maxY = 1;
            }
        }
        for (int variant = 0; variant < (sprint == serverSprint ? 1 : 2); variant++) {
            boolean running = variant == 0 ? sprint : serverSprint;
            double speed = running == serverSprint ? tick.speed : running ? tick.speed * 1.3 : tick.speed / 1.3;
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        Step step = tick.simulate(mode, start, grounded, running, speed, x, z, y);
                        best = closest(best, step, actual, applied);
                        if (best.error < 1e-18) return best;
                        if (alternateUse != tick.useFactor && (x != 0 || z != 0)) {
                            Step other = tick.simulate(mode, start, grounded, running, speed, x, z, y, alternateUse);
                            best = closest(best, other, actual, applied);
                        }
                    }
                }
            }
        }
        return best;
    }

    private static Match closest(Match best, Step step, Vector actual, int applied) {
        double error = step.movement().distanceSquared(actual);
        return best == null || error < best.error ? new Match(step, error, applied) : best;
    }
}
