package dev.florium.anticheat.checks.neural;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.neural.NeuralFlagBuffer;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.neural.TrainingPreview;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.neural.PassiveProfileArchive;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.saas.SaasClient;
import lombok.Getter;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/** Отправка окон и обработка результатов для нейросетевых проверок. */
public abstract class NeuralCheck extends Check {
    private static final double DEFAULT_FLAG_BUFFER_LIMIT = NeuralFlagBuffer.DEFAULT_LIMIT;
    protected volatile double FLAG_BUFFER_LIMIT = DEFAULT_FLAG_BUFFER_LIMIT;
    public final NeuralFlagBuffer flagBuffer = new NeuralFlagBuffer();

    private final String detector;
    private volatile String model = "default";
    private String scoringModel;
    private record PredictionWindow(NeuralWindow input, String model,
                                    BiConsumer<String, SaasClient.InferenceResponse> onResult) { }
    private final PredictionQueue<PredictionWindow> predictions = new PredictionQueue<>();
    private final AtomicLong nextPassiveCapture = new AtomicLong();
    public final NeuralRestoreBuffer restoreBuffer = new NeuralRestoreBuffer();

    @Getter
    private final ArrayList<Float> probs = new ArrayList<>();

    protected NeuralCheck(PlayerProfile profile, String detector,
                          String name, String description) {
        super(profile, detector + "_ml", Category.NEURAL, name, description);
        this.detector = detector;
        localCfg.put("buffer_limit", FLAG_BUFFER_LIMIT);
    }

    public final String detector() {
        return detector;
    }

    public final String model() { return model; }

    public final double flagBufferLimit() {
        return FLAG_BUFFER_LIMIT;
    }

    public Material getGuiMaterial() {
        return Material.PAPER;
    }

    /** Сбрасывает незавершённую последовательность на границе записи или телепорте. */
    public synchronized void onBoundary() {
        invalidatePrediction();
    }

    protected final synchronized void invalidatePrediction() {
        predictions.reset();
    }

    protected final synchronized boolean isPredictionRunning() { return predictions.running(); }

    public void onRecordingBoundary() {
        onBoundary();
    }

    /** Default path for a collector that needs no custom replay or scoring logic. */
    protected final synchronized void submitWindow(NeuralWindow input) {
        if (!detector.equals(input.detector())) throw new IllegalArgumentException("Wrong detector");
        var player = profile.getPlayer().getUniqueId();
        if (NeuralRecording.recording(player, detector)) {
            NeuralRecording.capture(player, input, null);
            return;
        }
        rememberWindow(input);
        queuePrediction(input, this::applyPrediction);
    }

    protected final void queuePrediction(NeuralWindow input,
            BiConsumer<String, SaasClient.InferenceResponse> onResult) {
        queuePrediction(input, System.currentTimeMillis(), onResult);
    }

    protected final synchronized void queuePrediction(NeuralWindow input, long capturedAt,
            BiConsumer<String, SaasClient.InferenceResponse> onResult) {
        if (!detector.equals(input.detector())) throw new IllegalArgumentException("Wrong detector");
        if (!mayRequest()) {
            predictions.reset();
            return;
        }
        predictions.add(new PredictionWindow(input, model(), onResult), capturedAt, maxPendingPredictions());
        predictPending();
    }

    protected int maxPendingPredictions() { return 1; }

    /** Override only if inference results require additional collector-specific validity checks. */
    protected boolean canApplyPrediction(Player player) { return true; }

    private boolean mayRequest() {
        if (!enabled || !profile.isOnline() || !CheckEvents.isRemoteEnabled()) return false;
        var id = profile.getPlayer().getUniqueId();
        return !SaasClient.inferencePaused(id) && !NeuralRecording.recording(id, detector);
    }

    private void predictPending() {
        var ticket = predictions.start(System.currentTimeMillis());
        if (ticket == null) return;
        var prediction = ticket.value();
        Player player = profile.getPlayer();
        if (!prediction.model().equals(model()) || !mayRequest()) {
            predictions.reset();
            return;
        }
        long teleport = profile.getLastTeleport();
        var id = player.getUniqueId();
        try {
            SaasClient.inferNeural(prediction.input(), prediction.model(), id, TrainingPreview.watching(detector, id))
                    .whenComplete((result, failure) -> {
                        boolean scheduled = false;
                        try {
                            var plugin = FloriumAC.getInstance();
                            if (plugin != null && plugin.isEnabled()) {
                                scheduled = PlatformScheduler.runEntity(plugin, player,
                                        () -> completePrediction(ticket, player, teleport, result, failure),
                                        () -> discardPendingPrediction(ticket));
                            }
                        } finally {
                            if (!scheduled) discardPendingPrediction(ticket);
                        }
                    });
        } catch (RuntimeException failure) {
            discardPendingPrediction(ticket);
            throw failure;
        }
    }

    private synchronized void completePrediction(PredictionQueue.Window<PredictionWindow> ticket, Player player,
                                                long teleport, SaasClient.InferenceResponse result, Throwable failure) {
        if (!predictions.finish(ticket)) return;
        var prediction = ticket.value();
        boolean online = profile.isOnline() && profile.getPlayer() == player && player.isOnline();
        try {
            if (!online || !enabled || !CheckEvents.isRemoteEnabled() || !prediction.model().equals(model())
                    || !ticket.fresh(System.currentTimeMillis()) || teleport != profile.getLastTeleport()
                    || NeuralRecording.recording(player.getUniqueId(), detector) || !canApplyPrediction(player)) return;
            if (failure == null && result != null) {
                TrainingPreview.show(detector, player, result.preview());
                if (result.ready()) {
                    prediction.onResult().accept(result.modelIdOr(prediction.model()), result);
                    return;
                }
            }
            profile.debug("&7" + detector + " ML: " + (failure == null
                    ? "model is not ready" : SaasClient.readableMessage(failure)));
        } finally {
            if (enabled && online) predictPending();
            else predictions.reset();
        }
    }

    protected final void queueReplayPrediction(NeuralWindow input, ManualReplay replay) {
        queuePrediction(input, (model, result) -> applyPrediction(model, result, replay));
    }

    protected final boolean applyPrediction(String modelId, SaasClient.InferenceResponse result) {
        return applyPrediction(modelId, result, null);
    }

    private boolean applyPrediction(String modelId, SaasClient.InferenceResponse result, ManualReplay replay) {
        if (score(modelId, result.probability(), result.threshold(), true)) {
            if (replay != null) {
                var prediction = new ManualReplay.Prediction(1, result.probability(), result.probability(), result.threshold());
                ManualReviewService.captureDetectorReplay(replay.withPrediction(prediction));
            }
            alert("probability=" + Math.round(result.probability() * 100) + "%", 1);
            return true;
        } else {
            profile.debug("&7" + detector + " ML [" + modelId + "]: probability=" + result.probability()
                    + ", threshold=" + result.threshold()
                    + ", buffer=" + flagBuffer.getValue() + "/" + flagBufferLimit());
        }
        return false;
    }

    private synchronized void discardPendingPrediction(PredictionQueue.Window<PredictionWindow> ticket) {
        if (predictions.finish(ticket)) predictions.reset();
    }

    public record RestoreResult(int submitted, int accepted, int rejected, boolean pendingReview) { }

    protected final void rememberWindow(NeuralWindow window) {
        restoreBuffer.add(window);
        if (profile == null || !profile.isOnline()) return;
        long now = System.currentTimeMillis();
        long next = nextPassiveCapture.get();
        if (now >= next && nextPassiveCapture.compareAndSet(next, now + TimeUnit.MINUTES.toMillis(5))) {
            PassiveProfileArchive.capture(profile, window, now);
        }
    }

    public CompletableFuture<RestoreResult> restore(boolean cheat) {
        if (profile == null || profile.getPlayer() == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Player profile is not initialized"));
        }
        var player = profile.getPlayer();
        return NeuralRecording.track(detector, restoreBuffer.upload(cheat, batch ->
                SaasClient.saveWindows(batch.samples(), batch.cheat(), player.getUniqueId(), player.getName(),
                        batch.sessionId(), batch.cheat() ? "cheat" : "legit", null, null).thenApply(submission -> {
                if (submission == null || !submission.saved) {
                    throw new IllegalStateException(
                            "SaaS did not acknowledge the restore; retry with the same label");
                }
                return new RestoreResult(batch.samples().size(), submission.samples,
                        submission.rejectedSamples, submission.pendingReview);
            })));
    }

    protected final boolean score(String modelId, double probability, double threshold, boolean enforce) {
        updateScoringModel(modelId);
        double previousBuffer = flagBuffer.getValue();
        boolean flagged = enforce && flagBuffer.feed(probability, threshold, FLAG_BUFFER_LIMIT);
        recordPrediction(modelId, probability, threshold, flagged, previousBuffer);
        return flagged;
    }

    protected final void recordPrediction(double probability, double threshold, boolean flagged, double previousBuffer) {
        recordPrediction(model(), probability, threshold, flagged, previousBuffer);
    }

    protected final void recordPrediction(String modelId, double probability, double threshold, boolean flagged,
                                          double previousBuffer) {
        double bufferDelta = flagBuffer.getValue() - previousBuffer;
        if (flagged) {
            flagBuffer.afterFlag(FLAG_BUFFER_LIMIT);
        }
        profile.getNeural().record(detector, modelId, probability, threshold, flagged,
                flagBuffer.getValue(), bufferDelta);

        this.probs.add((float) probability);
        if (this.probs.size() > 20) this.probs.removeFirst();

        synchronized (profile.probabilities) {
            profile.probabilities.add((float) probability);
            while (profile.probabilities.size() > 20) profile.probabilities.removeFirst();
        }
    }

    public synchronized void clearBuffer() {
        resetPredictionBuffer();
    }

    protected final void updateScoringModel(String modelId) {
        if (scoringModel != null && !scoringModel.equals(modelId)) resetPredictionBuffer();
        scoringModel = modelId;
    }

    protected final void resetPredictionBuffer() {
        flagBuffer.reset();
        if (profile != null) {
            profile.getNeural().resetBuffer(detector);
        }
    }

    @Override
    public synchronized void applyConfig(Map<String, Object> params) {
        super.applyConfig(params);
        Object configuredModel = params.get("model");
        String nextModel = configuredModel instanceof String name && !name.isBlank() ? name.strip() : "default";
        if (!nextModel.equals(model)) {
            invalidatePrediction();
            model = nextModel;
            resetPredictionBuffer();
        }
        Object configured = params.get("buffer_limit");
        double limit = configured instanceof Number number ? number.doubleValue() : DEFAULT_FLAG_BUFFER_LIMIT;
        FLAG_BUFFER_LIMIT = Double.isFinite(limit) && limit > 0.0D ? limit : DEFAULT_FLAG_BUFFER_LIMIT;
    }

}
