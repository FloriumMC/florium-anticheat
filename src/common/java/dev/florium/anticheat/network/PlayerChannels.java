package dev.florium.anticheat.network;

import com.github.retrooper.packetevents.PacketEvents;
import io.netty.channel.Channel;
import java.util.UUID;

/** PacketEvents exposes channels as Object across platforms. */
public final class PlayerChannels {
    private PlayerChannels() {}

    public static Channel active(Object candidate) {
        return candidate instanceof Channel channel && channel.isActive() ? channel : null;
    }

    public static Channel current(UUID id) {
        var api = PacketEvents.getAPI();
        return api == null ? null : active(api.getProtocolManager().getChannel(id));
    }
}
