package dev.florium.anticheat.manual;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import dev.florium.anticheat.network.packets.PacketEntityPackets;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Client-only crystal: never creates an explosive entity in the live world. */
final class ReplayCrystal implements ManualReplayService.ReplayEntity {
    private static final AtomicInteger IDS = new AtomicInteger(1_400_000_000);
    private final int id = IDS.getAndDecrement();
    private final UUID uuid = UUID.randomUUID();
    private final Player viewer;
    private final ClientVersion version;
    private Location location;
    private boolean closed, hidden;
    ReplayCrystal(Player viewer, Location location) {
        this.viewer=viewer;this.location=location.clone();
        version=PacketEvents.getAPI().getPlayerManager().getUser(viewer).getPacketVersion(); spawn();
    }
    private void spawn() {
        PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,new WrapperPlayServerSpawnEntity(id,Optional.of(uuid),EntityTypes.END_CRYSTAL,
                new Vector3d(location.getX(),location.getY(),location.getZ()),0,0,0,0,Optional.empty()));
    }
    private void destroy() { PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,new WrapperPlayServerDestroyEntities(id)); }
    @Override public boolean isValid(){return !closed;}
    @Override public void apply(Location location,ManualReplay.Snapshot snapshot){
        this.location=location.clone();if(!hidden) PacketEvents.getAPI().getPlayerManager().sendPacket(viewer,
                PacketEntityPackets.position(version,id,new Vector3d(location.getX(),location.getY(),location.getZ()),0,0,false));
    }
    @Override public void setInvisible(boolean value){if(hidden==value)return;hidden=value;if(value)destroy();else if(!closed)spawn();}
    @Override public void swingMainHand() { }
    @Override public void hurt() { }
    @Override public Location getLocation(){return location.clone();}
    @Override public double getHeight(){return 2;}
    @Override public Location getEyeLocation(){return location.clone().add(0,1,0);}
    @Override public void close(){if(!closed){closed=true;destroy();}}
}
