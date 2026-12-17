package dev.florium.anticheat.predictionengine;

/** Match the client lookup table, including float rounding before truncation. */
final class MovementTrig {
    private static final int CYCLE = 1 << 16;
    private static final float INDEX_PER_RADIAN = 10430.378F;
    private static final float[] SINE = new float[CYCLE];

    static {
        for (int i = 0; i < CYCLE; i++) {
            SINE[i] = (float) Math.sin(i * Math.PI * 2 / CYCLE);
        }
    }

    private MovementTrig() {}

    static float sin(float radians) {
        return SINE[(int) (radians * INDEX_PER_RADIAN) & (CYCLE - 1)];
    }

    static float cos(float radians) {
        return SINE[(int) (radians * INDEX_PER_RADIAN + CYCLE / 4) & (CYCLE - 1)];
    }
}
