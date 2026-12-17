package dev.florium.anticheat.commands.impl.crash.impl;

import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;

public class FuntimeCrash implements ICrash {
    @Override
    public ArgumentSchema arguments() {
        return ArgumentSchema.empty();
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        ServerPlayer player = ((CraftPlayer)target).getHandle();

        ClientboundTransferPacket govno = new ClientboundTransferPacket("funtime.su", 25565);
        player.connection.send(govno);
    }

    @Override
    public String name() {
        return "funtime";
    }
}
