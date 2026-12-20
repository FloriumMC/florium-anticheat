package dev.florium.anticheat.services;

import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

public class ProxyAlertService implements PluginMessageListener {
    String CHANNEL = "BungeeCord";
    String FLORIUM_CHANNEL = FloriumAC.name + "-proxy";
    public void alertProxy(PlayerProfile profile, String message) {
        try {
            ByteArrayDataOutput out = ByteStreams.newDataOutput();
            out.writeUTF("Forward");
            out.writeUTF("ALL");
            out.writeUTF(FLORIUM_CHANNEL);

            ByteArrayOutputStream msgbytes = new ByteArrayOutputStream();
            DataOutputStream msgout = new DataOutputStream(msgbytes);
            msgout.writeUTF(ConfigCache.SERVER_NAME);
            msgout.writeUTF(message);
            msgout.writeUTF(profile.getPlayer().getName());

            out.writeShort(msgbytes.toByteArray().length);
            out.write(msgbytes.toByteArray());
            profile.getPlayer().sendPluginMessage(FloriumAC.getInstance(), CHANNEL, out.toByteArray());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!channel.equals("BungeeCord")) {
            return;
        }
        try {
            ByteArrayDataInput in = ByteStreams.newDataInput(message);
            String subchannel = in.readUTF();
            if (subchannel.equals(FLORIUM_CHANNEL)) {
                short len = in.readShort();
                byte[] msgbytes = new byte[len];
                in.readFully(msgbytes);

                DataInputStream msgIn = new DataInputStream(new ByteArrayInputStream(msgbytes));
                String server = msgIn.readUTF();
                String info = msgIn.readUTF();
                String name = msgIn.readUTF();
                MessageUtils.sendMessagesToStaff(ConfigCache.PROXY_ALERT
                        .replace("%server%", server)
                        .replace("%info%", info)
                        .replace("%player%", name));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
