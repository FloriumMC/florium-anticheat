package dev.florium.anticheat.checks.network;

/** Arrival-time accounting, independent of how many server ticks execute. */
final class TimerBalance {
    static final long TICK = 50_000_000L;
    private static final long INITIAL_CREDIT = 4 * TICK;
    private static final long MAX_CREDIT = 20 * TICK;
    private static final long MAX_DEBT = 3 * TICK;
    private static final long RECOVERY = 2_000_000_000L;
    private static final long CONFIRMATION = 1_000_000_000L;
    private long lastArrival;
    private long lastTick;
    private long credit = INITIAL_CREDIT;
    private long recoveryUntil;
    private long debtSince;
    private long lastAlert;
    private double tickInterval = TICK;
    private boolean initialized;

    void movement(long arrival, long processedAt) {
        if (!initialized) {
            initialized = true;
            reset(processedAt);
        }
        // Queued work after a freeze and network catch-up cannot prove a timer.
        if (processedAt - arrival > 2 * TICK || (lastArrival != 0 && arrival - lastArrival > 5 * TICK)) {
            reset(processedAt);
        }
        if (processedAt < recoveryUntil) {
            lastArrival = arrival;
            credit = INITIAL_CREDIT;
            debtSince = 0;
            return;
        }
        if (lastArrival == 0 || arrival < lastArrival) {
            lastArrival = arrival;
            credit = INITIAL_CREDIT;
            debtSince = 0;
            return;
        }
        credit = Math.min(MAX_CREDIT, credit + arrival - lastArrival) - TICK;
        lastArrival = arrival;
        if (credit >= -MAX_DEBT) debtSince = 0;
        else if (debtSince == 0) debtSince = processedAt;
    }

    /** Returns debt in client ticks only after sustained excess on a healthy server. */
    double poll(long now, boolean exempt) {
        if (lastTick != 0) {
            long elapsed = now - lastTick;
            tickInterval += (elapsed - tickInterval) * 0.1;
            if (elapsed > 75_000_000L || elapsed < 0 || tickInterval > 55_000_000L) reset(now);
        }
        lastTick = now;
        if (exempt) reset(now);
        if (now < recoveryUntil || debtSince == 0 || now - debtSince < CONFIRMATION
                || now - lastArrival > 5 * TICK || (lastAlert != 0 && now - lastAlert < RECOVERY)) return 0;
        double result = -credit / (double) TICK;
        credit = INITIAL_CREDIT;
        debtSince = 0;
        lastAlert = now;
        return result;
    }

    private void reset(long now) {
        credit = INITIAL_CREDIT;
        debtSince = 0;
        lastArrival = 0;
        recoveryUntil = now + RECOVERY;
    }
}
