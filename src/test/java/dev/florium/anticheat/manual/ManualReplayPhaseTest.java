package dev.florium.anticheat.manual;

import dev.florium.anticheat.api.neural.AimCapture;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ManualReplayPhaseTest {
    private static ManualReplay replay(int version) {
        return new ManualReplay(version, UUID.randomUUID(), UUID.randomUUID(), "actor", UUID.randomUUID(),
                "target", 0, 1, "world", List.of(), List.of(), List.of(), ManualReplay.Prediction.empty());
    }

    @Test void sameWidthReplaysKeepTheirOriginalEncoding() {
        assertEquals("aim-tick-v6", replay(3).aimSampleSchema(16).version());
        assertEquals(AimCapture.TICK, replay(4).aimSampleSchema(16));
        assertEquals(AimCapture.PACKETS, replay(ManualReplay.CURRENT_SCHEMA_VERSION).aimSampleSchema(16));
    }
}
