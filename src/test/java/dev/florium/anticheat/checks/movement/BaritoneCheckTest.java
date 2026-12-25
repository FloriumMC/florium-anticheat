package dev.florium.anticheat.checks.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BaritoneCheckTest {
    private final BaritoneCheck pattern = new BaritoneCheck(null);
    private long time;
    private float yaw, pitch;
    private int alerts;
    private static final float[] NOISE = {0.6f, -0.3f, 0.9f, 0.3f, -0.75f, 0.45f, -0.6f, -0.45f};

    private void rotate(float nextYaw, float nextPitch) {
        if (pattern.sample(time += 50, yaw, nextYaw, pitch, nextPitch)) alerts++;
        yaw = nextYaw;
        pitch = nextPitch;
    }

    private void jitter(float heading, int count) {
        for (int i = 0; i < count; i++) rotate(heading + NOISE[i % NOISE.length], pitch);
    }

    private void level(float start, float step) {
        pitch = start;
        for (int i = 0; i < 10; i++) rotate(0, pitch + step);
    }

    @Test void returnsToThreePitchesWithoutYawCorrections() {
        for (float target : new float[]{26.1f, -61.5f, -82.5f, 26.1002f, -82.4999f}) {
            time += 600;
            rotate(yaw, target);
        }
        assertEquals(0, alerts);
        rotate(yaw, -61.501f);
        assertEquals(1, alerts);
    }

    @Test void longNoisyLockAfterOneSnap() {
        rotate(12, -82.5f);
        jitter(12, 40);
        assertEquals(1, alerts);
    }

    @Test void bothSignsFlagOnSixteenthCorrectionAfterSnap() {
        for (float angle : new float[]{26.1f, 61.5f, 82.5f, 6.45f, 89.85f}) {
            for (int sign : new int[]{1, -1}) {
                var trace = new BaritoneCheckTest();
                trace.rotate(12, sign * angle);
                trace.jitter(12, 15);
                assertEquals(0, trace.alerts);
                trace.rotate(12 + NOISE[7], trace.pitch);
                assertEquals(1, trace.alerts, "pitch=" + trace.pitch);
                trace.jitter(12, 60);
                assertEquals(1, trace.alerts);
            }
        }
    }

    @Test void midBlockAndVerticalLimitsNeedLongerConfirmation() {
        for (float angle : new float[]{26.1f, -26.1f, 90, -90}) {
            var trace = new BaritoneCheckTest();
            trace.pitch = angle;
            trace.jitter(0, 23);
            assertEquals(0, trace.alerts);
            trace.rotate(NOISE[7], angle);
            assertEquals(1, trace.alerts);
        }
    }

    @Test void verticalClampingAndOrdinaryTurnsAreSafe() {
        for (int i = 0; i < 10; i++) {
            rotate(yaw, i % 2 == 0 ? 90 : -90);
            for (int j = 0; j < 40; j++) rotate(yaw + 0.45f, pitch);
        }
        assertEquals(0, alerts);
    }

    @Test void threeShortLocksWorkAboveAndBelowHorizon() {
        for (int sign : new int[]{1, -1}) {
            var trace = new BaritoneCheckTest();
            for (float angle : new float[]{26.1f, 61.5f, 82.5f}) {
                trace.rotate(0, sign * angle);
                trace.jitter(0, 6);
            }
            assertEquals(1, trace.alerts);
        }
    }

    @Test void blockCenterAnglesRoundedToMouseSteps() {
        double[] offsets = {-0.98, 0.98, 0.45, -0.55, 0.97, -0.97, -0.42, 0.39};
        for (double sensitivity : new double[]{0.1, 0.5, 0.8, 1.0}) {
            double step = 1.2 * Math.pow(0.6 * sensitivity + 0.2, 3);
            for (double height : new double[]{1.12, -0.88, 2.12, -1.88}) {
                var trace = new BaritoneCheckTest();
                double target = Math.toDegrees(Math.atan2(height, Math.sqrt(2)));
                trace.rotate(0, (float) (Math.round(target / step) * step));
                for (int i = 0; i < 24; i++) {
                    float yaw = (float) (Math.round(offsets[i % offsets.length] / step) * step);
                    if (yaw != trace.yaw) trace.rotate(yaw, trace.pitch);
                }
                assertEquals(1, trace.alerts, "sensitivity=" + sensitivity + ", pitch=" + trace.pitch);
            }
        }
    }

    @Test void holdingOnePitchOrAlternatingTwoIsNotEnough() {
        for (int i = 0; i < 16; i++) {
            rotate(yaw, i % 2 == 0 ? 26.1f : -61.5f);
            for (int j = 0; j < 50; j++) rotate(yaw + (j % 2 == 0 ? 0.6f : -0.6f), pitch);
        }
        assertEquals(0, alerts);
    }

    @Test void roundedDisplayMatchesAndStaleAnglesAreIgnored() {
        for (float target : new float[]{26.1f, -61.5f, -82.5f, 26.12f, -61.52f, -82.52f}) {
            rotate(yaw, target);
        }
        time += 2000;
        for (float target : new float[]{26.1f, -61.5f, -82.5f}) rotate(yaw, target);
        assertEquals(0, alerts);
    }

    @Test void horizontalPanningAndKeyboardTurnsAreSafe() {
        for (int i = 0; i < 150; i++) rotate(yaw + 5, 0);
        for (int i = 0; i < 200; i++) rotate((i / 25) * 90, 0);
        jitter(270, 250);
        assertEquals(0, alerts);
    }

    @Test void requiresCorrectionsAfterLeveling() {
        level(20, -1);
        for (int i = 0; i < 50; i++) rotate(0, pitch);
        assertEquals(0, alerts);
    }

    @Test void recognizesBothPitchBoundariesWithMouseRounding() {
        level(20, -1.05f);
        jitter(0, 25);
        assertEquals(1, alerts);
        level(-29, 0.96f);
        jitter(0, 25);
        assertEquals(2, alerts);
    }

    @Test void pausesAndPitchChangesBreakEvidence() {
        level(20, -1);
        jitter(0, 12);
        time += 500;
        jitter(0, 25);
        level(20, -1);
        jitter(0, 12);
        rotate(yaw, pitch + 0.15f);
        jitter(0, 25);
        assertEquals(0, alerts);
    }

    @Test void stationaryMiningAtSteepAnglesRequiresThreeTargets() {
        rotate(179.7f, 50);
        jitter(-180, 10);
        rotate(-165, 34);
        jitter(-165, 10);
        assertEquals(0, alerts);
        rotate(-148, 48);
        jitter(-148, 10);
        assertEquals(1, alerts);
    }

    @Test void manualMiningWithStillAimOrSmoothPanningIsSafe() {
        for (int i = 0; i < 10; i++) {
            rotate(yaw + 15, i % 2 == 0 ? 50 : 30);
            for (int j = 0; j < 12; j++) rotate(yaw + (i < 5 ? 0 : 0.3f), pitch);
        }
        assertEquals(0, alerts);
    }

    @Test void isolatedTargetsDoNotAccumulate() {
        for (int i = 0; i < 8; i++) {
            rotate(yaw + 15, i % 2 == 0 ? 50 : 30);
            jitter(yaw, 10);
            time += 500;
        }
        assertEquals(0, alerts);
    }

    @Test void requiresFourConfirmedLegsIncludingYawWrap() {
        yaw = 90;
        jitter(90, 25);
        jitter(180, 25);
        jitter(-90, 25);
        assertEquals(0, alerts);
        jitter(0, 25);
        assertEquals(1, alerts);
    }
}
