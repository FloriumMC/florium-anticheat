package dev.florium.anticheat.commands.impl.crash.impl;

import com.github.retrooper.packetevents.protocol.world.dimension.DimensionType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;

public class LoadingCrash implements ICrash {
    @Override
    public ArgumentSchema arguments() {
        return ArgumentSchema.empty();
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        ServerPlayer player = ((CraftPlayer)target).getHandle();
        CommonPlayerSpawnInfo spawnInfo = spawnInfo(player);

        ClientboundRespawnPacket respawnPacket = new ClientboundRespawnPacket(
                spawnInfo,
                ClientboundRespawnPacket.KEEP_ALL_DATA
        );

        player.connection.send(respawnPacket);
    }

    private static CommonPlayerSpawnInfo spawnInfo(ServerPlayer player) {
        // The parameter changed from ServerLevel to Level within the 1.21 family.
        for (java.lang.reflect.Method method : ServerPlayer.class.getMethods()) {
            if (method.getName().equals("createCommonSpawnInfo") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isInstance(player.level())) {
                try {
                    return (CommonPlayerSpawnInfo) method.invoke(player, player.level());
                } catch (ReflectiveOperationException exception) {
                    throw new IllegalStateException("Cannot read player spawn info", exception);
                }
            }
        }
        throw new IllegalStateException("Unsupported player spawn info API");
    }

    @Override
    public String name() {
        return "loading";
    }
}
