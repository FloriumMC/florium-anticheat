package dev.florium.anticheat.checks.neural.aim;

import com.google.gson.Gson;
import dev.florium.anticheat.api.neural.AimCapture;
import dev.florium.anticheat.manual.ManualLabel;
import dev.florium.anticheat.manual.ManualReplayRepository;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AimFlagReplayTest {
    @Test void singleAttackRetainsScoredPacketWindowWithoutAnActiveFight(@TempDir Path root) throws Exception {
        var rows = new ArrayList<AimInputFrame>();
        var motion = new AimKinematics();
        for (int i = 0; i < 32; i++) {
            var actor = new Location(null, i * .01, 65, 0, i, 0);
            var target = new AimTargetFeatures(2, 0, new Location(null, 0, 65, 2), 0,
                    false, 0, 0, 0, 0, 0, 0);
            rows.add(new AimInputFrame(actor, new Rotation(1, 0), motion.tick(1, 0), target,
                    50, .01, true, i == 16, false, false));
        }
        var channels = AimInputFrame.window(rows).archivedChannels(AimCapture.PACKETS);
        var evidence = new AimMLCheck.AimEvidence(UUID.randomUUID(), "actor", UUID.randomUUID(),
                "target", 3000, "world", rows, List.of(channels));
        var replay = evidence.replay(.94, .8);
        var repository = new ManualReplayRepository(root, new Gson());
        repository.savePending(replay);
        var loaded = repository.load(replay.replayId()).orElseThrow();
        assertEquals(32, loaded.frames().size());
        assertEquals(1, loaded.actions().size());
        assertEquals(800, loaded.actions().getFirst().offsetMillis());
        assertEquals(channels, loaded.samples().getFirst());
        assertEquals(.94, loaded.prediction().average());
        assertEquals(.8, loaded.prediction().threshold());

        var mob = new AimMLCheck.AimEvidence(evidence.playerId(), "actor", UUID.randomUUID(),
                "mob", 3000, "world", rows, List.of()).replay(.92, .8);
        repository.savePending(mob);
        assertTrue(repository.load(mob.replayId()).orElseThrow().samples().isEmpty());
        assertTrue(repository.archive(mob.replayId(), ManualLabel.CHEAT));
        assertEquals(1, repository.listPending().size());
    }
}
