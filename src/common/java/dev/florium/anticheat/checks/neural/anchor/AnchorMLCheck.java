package dev.florium.anticheat.checks.neural.anchor;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.events.MovementFrameEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.manual.ManualReplay;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class AnchorMLCheck extends NeuralCheck {
    private final AnchorHistory history = new AnchorHistory(this::predict);
    private record PlaybackFrame(long at, ManualReplay.Snapshot actor, ManualReplay.Snapshot target) { }
    private final ArrayDeque<PlaybackFrame> playback = new ArrayDeque<>(AnchorHistory.WINDOW);
    private final List<AnchorHistory.Action> actions = new ArrayList<>();
    private boolean attacked, changedSlot;
    private int sincePlacement = 255;

    public AnchorMLCheck(PlayerProfile profile) {
        super(profile, "anchor", "Anchor (ML)", "Anchor AI-powered analysis");
    }

    @Override public Material getGuiMaterial() { return Material.RESPAWN_ANCHOR; }
    @Override protected int maxPendingPredictions() { return 4; }

    @Override public synchronized void onBoundary() {
        super.onBoundary();
        history.clear();
        playback.clear();
        actions.forEach(action -> NeuralRecording.discard(action.capture()));
        actions.clear();
        attacked = changedSlot = false;
        sincePlacement = 255;
    }

    @Override public synchronized void onRecordingBoundary() {
        // The open window already owns its recording destination. Keep the pre-action history.
        invalidatePrediction();
    }

    @Override public synchronized void event(Object event) {
        if (event instanceof BlockPlaceEvent e && !e.isCancelled() && e.canBuild()
                && e.getBlockPlaced().getType() == Material.RESPAWN_ANCHOR) {
            recordAction(AnchorHistory.ActionKind.PLACE_ANCHOR,
                    e.getBlockPlaced().getLocation().add(.5, .5, .5).toVector(),
                    e.getPlayer().getUniqueId());
        } else if (event instanceof PlayerInteractEvent e && !e.isCancelled()
                && e.getAction() == Action.RIGHT_CLICK_BLOCK
                && e.useInteractedBlock() != Event.Result.DENY && e.useItemInHand() != Event.Result.DENY
                && e.getClickedBlock() != null
                && e.getClickedBlock().getBlockData() instanceof RespawnAnchor anchor) {
            boolean glowstone = e.getItem() != null && e.getItem().getType() == Material.GLOWSTONE;
            AnchorHistory.ActionKind kind = null;
            if (glowstone && anchor.getCharges() < anchor.getMaximumCharges()) {
                kind = AnchorHistory.ActionKind.PLACE_CHARGE;
            } else if (anchor.getCharges() > 0
                    && e.getClickedBlock().getWorld().getEnvironment() != World.Environment.NETHER) {
                kind = AnchorHistory.ActionKind.DETONATE_ANCHOR;
            }
            if (kind != null) {
                recordAction(kind, e.getClickedBlock().getLocation().add(.5, .5, .5).toVector(),
                        e.getPlayer().getUniqueId());
            }
        } else if (event instanceof UseEntityEvent use && use.isAttack() && !use.isCancelled()) {
            attacked = true;
        } else if (event instanceof MovementFrameEvent frame) {
            recordMovement(frame);
        } else if (event instanceof PacketReceiveEvent e) {
            if (e.getPacketType() == PacketType.Play.Client.HELD_ITEM_CHANGE) {
                changedSlot = true;
            }
        }
    }

    private void recordAction(AnchorHistory.ActionKind kind, Vector center, UUID playerId) {
        actions.add(new AnchorHistory.Action(kind, center,
                NeuralRecording.delayedCapture(playerId, detector())));
    }

    private void predict(NeuralWindow input) {
        rememberWindow(input);
        var player = profile.getPlayer();
        long start = playback.getFirst().at();
        long previous = start;
        long offset = 0;
        var frames = new ArrayList<ManualReplay.Frame>(playback.size());
        var swings = new ArrayList<ManualReplay.Action>();
        UUID id = UUID.randomUUID();
        for (var frame : playback) {
            offset += Math.clamp(frame.at() - previous, 0L, 650L);
            previous = frame.at();
            frames.add(new ManualReplay.Frame(offset, frame.actor(), frame.target()));
            if (frame.target() != null) swings.add(new ManualReplay.Action(offset,
                    ManualReplay.ActionType.SWING, ManualReplay.ActionOutcome.NONE, id));
        }
        queueReplayPrediction(input, new ManualReplay(ManualReplay.CURRENT_SCHEMA_VERSION, id, player.getUniqueId(),
                player.getName(), id, "Anchor", start, start + offset, player.getWorld().getName(), frames, swings,
                List.of(input.archivedChannels(AnchorInputFrame.REPLAY)), ManualReplay.Prediction.empty(),
                ManualReplay.InventorySnapshot.empty(), detector(), AnchorInputFrame.REPLAY.version()));
    }

    private void recordMovement(MovementFrameEvent movement) {
        var eye = movement.eye(profile.getPlayer().getEyeHeight());
        boolean placed = false;
        for (AnchorHistory.Action action : actions) {
            if (action.kind() == AnchorHistory.ActionKind.PLACE_ANCHOR) {
                placed = true;
                break;
            }
        }
        sincePlacement = placed ? 0 : Math.min(255, sincePlacement + 1);
        var frame = new AnchorHistory.Tick(eye.toVector(), eye.getYaw(), eye.getPitch(),
                movement.delta().yaw(), movement.delta().pitch(),
                sincePlacement, attacked, List.copyOf(actions), changedSlot);
        var loc = movement.location();
        var actor = new ManualReplay.Snapshot(loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(),
                profile.isGround(), profile.isSprinting(), profile.isSneaking());
        var center = actions.isEmpty() ? null : actions.getLast().center();
        var block = center == null ? null : new ManualReplay.Snapshot(center.getX(), center.getY(), center.getZ(),
                0, 0, false, false, false);
        if (playback.size() == AnchorHistory.WINDOW) playback.removeFirst();
        playback.addLast(new PlaybackFrame(movement.capturedAt(), actor, block));
        attacked = changedSlot = false;
        actions.clear();
        history.add(frame);
    }
}
