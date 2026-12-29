package dev.florium.anticheat.checks.neural.anchor;

import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.neural.NeuralRecording;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** One 32-packet window per action burst; further actions mark ticks inside the open window. */
final class AnchorHistory {
    static final int WINDOW = 32;
    static final int PRE_ROLL = WINDOW / 2;

    enum ActionKind { PLACE_ANCHOR, PLACE_CHARGE, DETONATE_ANCHOR }

    record Action(ActionKind kind, Vector center, Consumer<NeuralWindow> capture) { }

    record Tick(Vector eye, float yaw, float pitch, double deltaYaw, double deltaPitch,
                int sincePlacement, boolean attacked, List<Action> actions, boolean changedSlot) { }

    private final Consumer<NeuralWindow> predictor;
    private final ArrayDeque<Tick> history = new ArrayDeque<>(PRE_ROLL);
    private final List<Tick> pending = new ArrayList<>(WINDOW);
    private Consumer<NeuralWindow> capture;

    AnchorHistory(Consumer<NeuralWindow> predictor) {
        this.predictor = predictor;
    }

    void clear() {
        NeuralRecording.discard(capture);
        history.clear();
        pending.clear();
        capture = null;
    }

    void add(Tick tick) {
        if (pending.isEmpty()) {
            if (!tick.actions().isEmpty()) {
                pending.addAll(history);
                pending.add(tick);
                selectCapture(tick);
            }
        } else {
            selectCapture(tick);
            pending.add(tick);
        }
        remember(tick);
        if (pending.size() >= WINDOW) emit();
    }

    private void emit() {
        List<Tick> window = List.copyOf(pending);
        pending.clear();
        Consumer<NeuralWindow> destination = capture != null ? capture : predictor;
        capture = null;
        try {
            destination.accept(AnchorInputFrame.window(frames(window)));
        } finally {
            NeuralRecording.discard(destination);
        }
    }

    private void selectCapture(Tick tick) {
        for (Action action : tick.actions()) {
            if (capture == null) capture = action.capture();
            else if (capture != action.capture()) NeuralRecording.discard(action.capture());
        }
    }

    private void remember(Tick tick) {
        history.addLast(tick);
        while (history.size() > PRE_ROLL) history.removeFirst();
    }

    private static List<AnchorInputFrame> frames(List<Tick> ticks) {
        Vector target = null;
        for (Tick tick : ticks) {
            if (!tick.actions().isEmpty()) {
                target = tick.actions().getFirst().center();
                break;
            }
        }
        var frames = new ArrayList<AnchorInputFrame>(WINDOW);
        for (Tick tick : ticks) {
            List<Action> actions = tick.actions();
            if (!actions.isEmpty()) target = actions.getLast().center();
            Vector center = target != null ? target : tick.eye();
            var bearing = MathUtil.calculate(center.clone().subtract(tick.eye()));
            boolean placedAnchor = false, placedCharge = false, explodedAnchor = false;
            for (Action action : actions) {
                switch (action.kind()) {
                    case PLACE_ANCHOR -> placedAnchor = true;
                    case PLACE_CHARGE -> placedCharge = true;
                    case DETONATE_ANCHOR -> explodedAnchor = true;
                }
            }
            frames.add(new AnchorInputFrame(tick.deltaYaw(), tick.deltaPitch(),
                    MathUtil.wrapDegrees(bearing.yaw() - tick.yaw()), bearing.pitch() - tick.pitch(),
                    placedAnchor, placedCharge, explodedAnchor,
                    tick.sincePlacement(), tick.attacked(), tick.changedSlot()));
        }
        return frames;
    }
}
