package dev.florium.anticheat.checks.movement;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import dev.florium.anticheat.checks.Check;
import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import dev.florium.anticheat.player.PlayerProfile;

public class NoDelayCheck extends Check {
    public NoDelayCheck(PlayerProfile profile) {
        super(profile, "no_delay", Category.MOVEMENT, "Move (no-delay)", "Processing actions without vanilla's delay");
    }

    private final JumpDelay delay = new JumpDelay();
    private long lastTeleport;

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent packet && packet.getPacketType() == PacketType.Play.Client.PLAYER_INPUT) {
            if (!profile.getMovementInputState().snapshot().jump()) delay.release();
            return;
        }
        if (!(event instanceof PlayerJumpEvent jump) || jump.isCancelled()) return;

        var input = profile.getMovementInputState().snapshot();
        if (lastTeleport != profile.getLastTeleport()) {
            lastTeleport = profile.getLastTeleport();
            delay.release();
        }
        if (!input.inputKnown() || !input.jump() || input.flying()) {
            delay.release();
            return;
        }

        long elapsed = delay.jump(profile.tickBase);
        if (elapsed < JumpDelay.TICKS) {
            profile.getPlayer().teleportAsync(jump.getFrom());
            alert("dt=" + elapsed, 1);
        }
    }

    static final class JumpDelay {
        static final int TICKS = 10;
        private long lastJump = -1;

        void release() {
            lastJump = -1;
        }

        long jump(long tick) {
            long elapsed = lastJump < 0 ? Long.MAX_VALUE : tick - lastJump;
            lastJump = tick;
            return elapsed;
        }
    }
}
