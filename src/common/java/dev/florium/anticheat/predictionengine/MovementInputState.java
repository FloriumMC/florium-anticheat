package dev.florium.anticheat.predictionengine;

public final class MovementInputState {
    private int forward, strafe;
    private boolean jump, shift, sprint, known, flying, flightAllowed;
    private float flyingSpeed = 0.05F;

    public void updateInput(boolean forward, boolean backward, boolean left, boolean right,
                            boolean jump, boolean shift, boolean sprint) {
        this.forward = Boolean.compare(forward, backward);
        strafe = Boolean.compare(left, right);
        this.jump = jump;
        this.shift = shift;
        this.sprint = sprint;
        known = true;
    }

    public void updateClientFlying(boolean value) {
        flying = flightAllowed && value;
    }

    public void updateAbilities(boolean flying, boolean allowed, float speed) {
        flightAllowed = allowed;
        updateClientFlying(flying);
        if (Float.isFinite(speed) && speed >= 0) flyingSpeed = speed;
    }

    public Snapshot snapshot() {
        return new Snapshot(forward, strafe, jump, shift, sprint, flying, flightAllowed, flyingSpeed, known);
    }

    public void reset() {
        forward = strafe = 0;
        jump = shift = sprint = flying = flightAllowed = known = false;
        flyingSpeed = 0.05F;
    }

    public record Snapshot(int forward, int strafe, boolean jump, boolean shift, boolean sprint,
                           boolean flying, boolean flightAllowed, float flyingSpeed, boolean inputKnown) {}
}
