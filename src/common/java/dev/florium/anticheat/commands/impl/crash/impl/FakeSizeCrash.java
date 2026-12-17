package dev.florium.anticheat.commands.impl.crash.impl;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;

public final class FakeSizeCrash implements ICrash {

    @Override
    public ArgumentSchema arguments() {
        return ArgumentSchema.empty();
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        WrapperPlayServerUpdateAttributes attributes = new WrapperPlayServerUpdateAttributes(
                target.getEntityId(),
                List.of(new WrapperPlayServerUpdateAttributes.Property(
                        Attributes.SCALE,
                        0.25,
                        List.of(new WrapperPlayServerUpdateAttributes.PropertyModifier(
                                UUID.randomUUID(),
                                0.25,
                                WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_BASE
                        ))
                ))
        );
        PacketEvents.getAPI().getPlayerManager().sendPacketSilently(target, attributes);
    }

    @Override
    public String name() {
        return "fake_size";
    }
}
