package dev.florium.anticheat.checks.neural.anchor;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.neural.NeuralRecording;
import dev.florium.anticheat.neural.NeuralWindow;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class AnchorMLCheck extends NeuralCheck {
    private final AnchorHistory history = new AnchorHistory(this::predict);
    private final List<AnchorHistory.Action> actions = new ArrayList<>();
    private boolean attacked, changedSlot;
    private int sincePlacement = 255;
    private long lastTick = -1;
    private float yaw, pitch;

    public AnchorMLCheck(PlayerProfile profile) {
        super(profile, "anchor", "Anchor (ML)", "Anchor AI-powered analysis");
    }

    @Override public Material getGuiMaterial() { return Material.RESPAWN_ANCHOR; }
    @Override protected int maxPendingPredictions() { return 4; }

    @Override public synchronized void onBoundary() {
        super.onBoundary();
        history.clear();
        actions.clear();
        attacked = changedSlot = false;
        sincePlacement = 255;
        lastTick = -1;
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
        } else if (event instanceof ServerTickEvent tick) {
            recordTick(tick.getTick());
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
        queuePrediction(input, this::applyPrediction);
    }

    private void recordTick(long tick) {
        if (tick <= lastTick) return;
        Location eye = profile.getPlayer().getEyeLocation();
        boolean continuous = lastTick >= 0 && tick == lastTick + 1;
        if (!continuous) history.clear();
        boolean placed = false;
        for (AnchorHistory.Action action : actions) {
            if (action.kind() == AnchorHistory.ActionKind.PLACE_ANCHOR) {
                placed = true;
                break;
            }
        }
        sincePlacement = placed ? 0 : continuous ? Math.min(255, sincePlacement + 1) : 255;
        var frame = new AnchorHistory.Tick(eye.toVector(), eye.getYaw(), eye.getPitch(),
                continuous ? MathUtil.wrapDegrees(eye.getYaw() - yaw) : 0,
                continuous ? eye.getPitch() - pitch : 0,
                sincePlacement, attacked, List.copyOf(actions), changedSlot);
        yaw = eye.getYaw();
        pitch = eye.getPitch();
        lastTick = tick;
        attacked = changedSlot = false;
        actions.clear();
        history.add(frame);
    }
}
