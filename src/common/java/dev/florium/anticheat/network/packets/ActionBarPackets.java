package dev.florium.anticheat.network.packets;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.chat.ChatTypes;
import com.github.retrooper.packetevents.protocol.chat.message.ChatMessageLegacy;
import com.github.retrooper.packetevents.protocol.chat.message.ChatMessage_v1_16;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChatMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.UUID;

public final class ActionBarPackets {
    private ActionBarPackets() {}

    public static PacketWrapper<?> create(ClientVersion version, Component message) {
        if (version.isNewerThanOrEquals(ClientVersion.V_1_17)) {
            return new WrapperPlayServerActionBar(message);
        }
        // 1.16 added a sender UUID. The encoder casts to ChatMessage_v1_16.
        return new WrapperPlayServerChatMessage(version.isNewerThanOrEquals(ClientVersion.V_1_16)
                ? new ChatMessage_v1_16(message, ChatTypes.GAME_INFO, new UUID(0L, 0L))
                : new ChatMessageLegacy(message, ChatTypes.GAME_INFO));
    }

    public static void send(Player player, Component message) {
        var user = PacketEvents.getAPI().getPlayerManager().getUser(player);
        if (user != null) user.sendPacket(create(user.getPacketVersion(), message));
    }
}
