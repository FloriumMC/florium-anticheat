package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.player.PlayerProfile;

import java.util.ArrayDeque;

public final class SprintTimingCheck extends Check {
    private static final int WINDOW = 15;
    private final ArrayDeque<Integer> intervals = new ArrayDeque<>(WINDOW + 1);
    private long lastSprintTick;
    private long lastAttackMillis;
    private long lastAlertMillis;

    public SprintTimingCheck(PlayerProfile profile) {
        super(profile, "sprint", Category.NETWORK, "Network (sprint)", "Sprint reset pattern check");
        vlLimit = 100;
        experimental = true;
    }

    @Override
    public void event(Object event) {
        if (event instanceof UseEntityEvent interaction && interaction.isAttack()) {
            recordAttack(System.currentTimeMillis());
        } else if (event instanceof PacketReceiveEvent packet
                && packet.getPacketType() == PacketType.Play.Client.ENTITY_ACTION) {
            switch (new WrapperPlayClientEntityAction(packet).getAction()) {
                case START_SPRINTING, STOP_SPRINTING -> lastSprintTick = profile.tickBase;
                default -> {}
            }
        }
    }

    private void recordAttack(long now) {
        long elapsed = now - lastAttackMillis;
        lastAttackMillis = now;
        if (elapsed <= 300) return;

        intervals.addLast((int) (profile.tickBase - lastSprintTick));
        if (intervals.size() <= WINDOW) return;
        intervals.removeFirst();
        if (now - lastAlertMillis <= 2000) return;

        int distinct = MathUtil.distinctCount(intervals);
        if (distinct < 3) {
            alert("distinct=" + distinct, 25);
            lastAlertMillis = now;
        }
    }
}
