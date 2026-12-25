package dev.florium.anticheat.checks.neural.aim;

/** Use a server boundary only on connections without client tick-end packets. */
final class AimTickClock {
    private boolean movementSeen;
    private boolean clientBoundaries;

    void movement() {
        movementSeen = true;
    }

    boolean needsStationaryFrame(boolean clientEnd) {
        if (clientEnd) clientBoundaries = true;
        else if (clientBoundaries) return false;
        boolean stationary = !movementSeen;
        movementSeen = false;
        return stationary;
    }

    void reset() {
        movementSeen = false;
        clientBoundaries = false;
    }
}
