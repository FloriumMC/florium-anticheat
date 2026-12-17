package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.TransactionAck;
import dev.florium.anticheat.player.PlayerProfile;

public class InvalidNetworkCheck extends Check {
    public InvalidNetworkCheck(PlayerProfile profile) {
        super(profile, "blink", Category.NETWORK, "Network (behaviour)", "Invalid network behaviour");
        localCfg.put("setback", true);
    }

    long waitingPos = 5;
    long lastFlag = 0;

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent e) {
            if (WrapperPlayClientPlayerFlying.isFlying(e.getPacketType())) {
                if (waitingPos == 0) {
                    if (System.currentTimeMillis() - lastFlag > 1000) {
                        if ((boolean) localCfg.get("setback")) {
                            profile.getPlayer().teleportAsync(profile.getFrom());
                        }
                        alert("behaviour similar to air-stuck", 1);
                        waitingPos = 5;

                        lastFlag = System.currentTimeMillis();
                    }
                }
                waitingPos = Math.max(0, waitingPos - 1);
            }
        } else if (event instanceof TransactionAck e) {
            waitingPos = Math.min(5, waitingPos + 2 + e.roundTripMillis() / 50);
        }
    }

}
