package dev.florium.anticheat.manual;

import com.google.gson.Gson;
import dev.florium.anticheat.api.neural.AimCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ManualFlagTest {
    @Test void lostInventoryDoesNotLoseFlag(@TempDir Path root) throws Exception {
        var actor = new ManualReplay.Snapshot(1, 2, 3, 0, 0, true, false, false);
        var frames = List.of(new ManualReplay.Frame(0, actor, null), new ManualReplay.Frame(50, actor, null));
        var sample = Collections.nCopies(AimCapture.PACKETS.channels().size(), Collections.nCopies(32, 0.0));
        var replay = new ManualReplay(ManualReplay.CURRENT_SCHEMA_VERSION, UUID.randomUUID(), UUID.randomUUID(),
                "actor", UUID.randomUUID(), "target", 10, 60, "world", frames, List.of(),
                List.of(sample), new ManualReplay.Prediction(1, 0.97, 0.97, 0.8));
        var inventory = new CompletableFuture<ManualReplay.InventorySnapshot>();
        var flag = new ManualCaptureService.Flag(replay, inventory);
        var saved = new ArrayList<ManualReplay>();
        flag.save(replay, saved::add);
        inventory.completeExceptionally(new IllegalStateException("retired"));
        inventory.complete(ManualReplay.InventorySnapshot.empty());
        assertEquals(List.of(replay), saved);
        var repository = new ManualReplayRepository(root, new Gson());
        repository.savePending(saved.getFirst());
        var reopened = new ManualReplayRepository(root, new Gson());
        assertEquals(1, reopened.listPending().size());
        assertEquals(0.97, reopened.listPending().getFirst().probability());
        assertEquals(replay, reopened.load(replay.replayId()).orElseThrow());
    }
}
