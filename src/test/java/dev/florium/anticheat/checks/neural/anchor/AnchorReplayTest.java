package dev.florium.anticheat.checks.neural.anchor;

import com.google.gson.Gson;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.manual.ManualReplayRepository;
import dev.florium.anticheat.neural.NeuralWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AnchorReplayTest {
    @Test void archivedAnchorRestoresAllNamedInputFields(@TempDir Path root) throws Exception {
        var input = AnchorInputFrame.window(Collections.nCopies(32,
                new AnchorInputFrame(1, -2, 3, 4, true, false, false, 5, true, false)));
        var layout = AnchorInputFrame.REPLAY;
        var actor = new ManualReplay.Snapshot(0, 64, 0, 45, 0, true, false, false);
        var block = new ManualReplay.Snapshot(1.5, 64.5, .5, 0, 0, false, false, false);
        var replay = new ManualReplay(ManualReplay.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), UUID.randomUUID(),
                "actor", UUID.randomUUID(), "Anchor", 0, 50, "world",
                List.of(new ManualReplay.Frame(0, actor, null), new ManualReplay.Frame(50, actor, block)),
                List.of(), List.of(input.archivedChannels(layout)), new ManualReplay.Prediction(1, .9, .9, .8),
                ManualReplay.InventorySnapshot.empty(), "anchor", layout.version());
        new ManualReplayRepository(root, new Gson()).savePending(replay);
        var repository = new ManualReplayRepository(root, new Gson());
        assertEquals("anchor", repository.listPending().getFirst().detector());
        var loaded = repository.load(replay.replayId()).orElseThrow();
        assertEquals(input, NeuralWindow.archived(layout, loaded.samples().getFirst()));
        assertEquals(block, loaded.frames().getLast().target());
    }
}
