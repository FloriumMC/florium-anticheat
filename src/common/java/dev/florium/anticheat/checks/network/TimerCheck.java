package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.player.PlayerProfile;

public class TimerCheck extends Check {
    public TimerCheck(PlayerProfile profile) {
        super(profile, "timer", Category.NETWORK, "Network (timer)", "Packet balance check");
    }

    private final TimerBalance timing = new TimerBalance();

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent e) {
            if (!WrapperPlayClientPlayerFlying.isFlying(e.getPacketType())) {
                return;
            }
            long now = System.nanoTime();
            // PacketEvents uses NANO timestamps; clones are created before scheduling.
            long arrival = e.getTimestamp();
            if (arrival == 0) arrival = now;
            timing.movement(arrival, now);
        } else if (event instanceof ServerTickEvent e) {
            double debt = timing.poll(System.nanoTime(), profile.isIgnoreFirstTick()
                    || System.currentTimeMillis() - profile.getLastTeleport() <= 1000);
            if (debt > 0) {
                alert("network-balance=" + debt, 0);
            }
        }
    }
}
