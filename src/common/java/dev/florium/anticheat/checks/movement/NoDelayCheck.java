package dev.florium.anticheat.checks.movement;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.GroundStatusEvent;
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
        if (!(event instanceof GroundStatusEvent move)) return;

        var input = profile.getMovementInputState().snapshot();
        boolean grounded = move.isVerificationKnown() ? move.isVerifiedOnGround() : move.isClaimedOnGround();
        if (lastTeleport != profile.getLastTeleport() || !input.inputKnown() || input.flying()) {
            lastTeleport = profile.getLastTeleport();
            delay.move(profile.tickBase, grounded, false, false);
            return;
        }

        boolean rising = move.isPositionChanged() && move.getTo().getY() > move.getFrom().getY();
        long elapsed = delay.move(profile.tickBase, grounded, rising, input.jump());
        if (elapsed < JumpDelay.TICKS) {
            profile.getPlayer().teleportAsync(move.getFrom());
            alert("dt=" + elapsed, 1);
        }
    }

    static final class JumpDelay {
        static final int TICKS = 10;
        private boolean wasGrounded;
        private long lastJump = -1;

        void release() {
            lastJump = -1;
        }

        long move(long tick, boolean grounded, boolean rising, boolean held) {
            boolean takeoff = wasGrounded && !grounded && rising;
            wasGrounded = grounded;
            if (!held) release();
            if (!held || !takeoff) return Long.MAX_VALUE;

            long elapsed = lastJump < 0 ? Long.MAX_VALUE : tick - lastJump;
            lastJump = tick;
            return elapsed;
        }
    }
}
