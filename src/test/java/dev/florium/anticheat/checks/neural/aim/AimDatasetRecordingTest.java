package dev.florium.anticheat.checks.neural.aim;

import com.google.gson.JsonParser;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.saas.SaasClient;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class AimDatasetRecordingTest {
    @Test
    void uploadsOnceAfterLastReservedHitAndRetriesSameFile() throws Exception {
        var requests = new ArrayList<Path>();
        var response = new CompletableFuture<SaasClient.DatasetSubmission>();
        var player = UUID.randomUUID();
        var actor = new SaasClient.DatasetActor("console", "Admin");
        var session = new AimDatasetRecording.Session(player, "Player", true, "aim_test", actor, file -> {
            requests.add(file);
            return requests.size() == 1 ? CompletableFuture.failedFuture(new IllegalStateException("offline")) : response;
        });
        for (int i = 0; i < 60; i++) {
            session.reserve();
            session.finish(new NeuralWindow("aim", Map.of("yaw", List.of((double) i))));
        }
        assertTrue(requests.isEmpty());
        session.reserve();
        session.close();
        var first = session.flushWhenReady();
        assertFalse(first.isDone());
        assertTrue(requests.isEmpty());
        session.finish(new NeuralWindow("aim", Map.of("yaw", List.of(60.0))));
        assertTrue(first.isCompletedExceptionally());
        assertEquals(1, requests.size());
        Path file = requests.getFirst();
        var body = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(player.toString(), body.get("playerId").getAsString());
        assertEquals("Admin", body.get("adminName").getAsString());
        assertTrue(body.get("cheat").getAsBoolean());
        assertEquals("aim_test", body.get("context").getAsString());
        var samples = body.getAsJsonArray("samples");
        assertEquals(61, samples.size());
        for (int i = 0; i < samples.size(); i++) {
            assertEquals(i, samples.get(i).getAsJsonObject().getAsJsonArray("yaw").get(0).getAsInt());
        }
        var retry = session.flushWhenReady();
        assertSame(retry, session.flushWhenReady());
        assertEquals(List.of(file, file), requests);
        var saved = new SaasClient.DatasetSubmission();
        saved.saved = true;
        saved.samples = 61;
        response.complete(saved);
        assertEquals(61, retry.join().submitted());
        assertFalse(Files.exists(file));
    }

    @Test
    void streamsFullPartsInOrderAndFlushesOnlyTheRemainder() throws Exception {
        var requests = new ArrayList<Path>();
        var replies = new ArrayList<CompletableFuture<SaasClient.DatasetSubmission>>();
        var session = new AimDatasetRecording.Session(UUID.randomUUID(), "Player", false, "legit", null, file -> {
            requests.add(file);
            var reply = new CompletableFuture<SaasClient.DatasetSubmission>();
            replies.add(reply);
            return reply;
        });
        for (int i = 0; i < 300; i++) {
            session.reserve();
            session.finish(new NeuralWindow("aim", Map.of("yaw", List.of((double) i))));
            assertEquals(i < 127 ? 0 : 1, requests.size());
        }
        session.close();
        var completion = session.flushWhenReady();
        var ids = new java.util.HashSet<String>();
        for (int i = 0; i < 3; i++) {
            assertFalse(completion.isDone());
            assertEquals(i + 1, requests.size());
            var file = requests.get(i);
            var body = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            assertTrue(ids.add(body.get("sessionId").getAsString()));
            var samples = body.getAsJsonArray("samples");
            assertEquals(i == 2 ? 44 : 128, samples.size());
            assertEquals(i * 128, samples.get(0).getAsJsonObject().getAsJsonArray("yaw").get(0).getAsInt());
            var saved = new SaasClient.DatasetSubmission();
            saved.saved = true;
            saved.samples = samples.size();
            replies.get(i).complete(saved);
            assertFalse(Files.exists(file));
        }
        assertEquals(300, completion.join().accepted());
        assertEquals(3, requests.size());
    }
}
