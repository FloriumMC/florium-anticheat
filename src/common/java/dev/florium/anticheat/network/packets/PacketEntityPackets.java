package dev.florium.anticheat.network.packets;

import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemSwingAnimation;
import com.github.retrooper.packetevents.protocol.entity.EntityPositionData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import net.kyori.adventure.text.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Select packets for the protocol being encoded, before any ViaVersion translation. */
public final class PacketEntityPackets {
    private PacketEntityPackets() {}

    public static PacketType.Play.Server playerInfoType(ClientVersion version) {
        return version.isOlderThan(ClientVersion.V_1_19_3)
                ? PacketType.Play.Server.PLAYER_INFO : PacketType.Play.Server.PLAYER_INFO_UPDATE;
    }
    public static PacketType.Play.Server playerSpawnType(ClientVersion version) {
        return version.isOlderThan(ClientVersion.V_1_20_2)
                ? PacketType.Play.Server.SPAWN_PLAYER : PacketType.Play.Server.SPAWN_ENTITY;
    }
    public static PacketType.Play.Server livingSpawnType(ClientVersion version) {
        return version.isOlderThan(ClientVersion.V_1_19)
                ? PacketType.Play.Server.SPAWN_LIVING_ENTITY : PacketType.Play.Server.SPAWN_ENTITY;
    }
    public static PacketType.Play.Server positionType(ClientVersion version) {
        return version.isOlderThan(ClientVersion.V_1_21_2)
                ? PacketType.Play.Server.ENTITY_TELEPORT : PacketType.Play.Server.ENTITY_POSITION_SYNC;
    }
    public static PacketWrapper<?> playerInfo(ClientVersion version, UserProfile profile, int ping,
                                               boolean remove, boolean latencyOnly) {
        if (playerInfoType(version) == PacketType.Play.Server.PLAYER_INFO) {
            var action = remove ? WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER
                    : latencyOnly ? WrapperPlayServerPlayerInfo.Action.UPDATE_LATENCY
                    : WrapperPlayServerPlayerInfo.Action.ADD_PLAYER;
            return new WrapperPlayServerPlayerInfo(action, new WrapperPlayServerPlayerInfo.PlayerData(
                    Component.text(profile.getName()), profile, GameMode.SURVIVAL, ping));
        }
        if (remove) return new WrapperPlayServerPlayerInfoRemove(profile.getUUID());
        var data = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(profile, true, ping,
                GameMode.SURVIVAL, Component.text(profile.getName()), null);
        return new WrapperPlayServerPlayerInfoUpdate(latencyOnly
                ? EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY)
                : EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME), data);
    }
    public static PacketWrapper<?> spawnPlayer(ClientVersion version, int id, UUID uuid,
                                                Vector3d position, float yaw, float pitch) {
        if (playerSpawnType(version) == PacketType.Play.Server.SPAWN_PLAYER) {
            return new WrapperPlayServerSpawnPlayer(id, uuid, position, yaw, pitch, List.of());
        }
        return new WrapperPlayServerSpawnEntity(id, Optional.of(uuid), EntityTypes.PLAYER,
                position, pitch, yaw, yaw, 0, Optional.empty());
    }
    public static PacketWrapper<?> spawnArmorStand(ClientVersion version, int id, UUID uuid, Vector3d position) {
        if (livingSpawnType(version) == PacketType.Play.Server.SPAWN_LIVING_ENTITY) {
            return new WrapperPlayServerSpawnLivingEntity(id, uuid, EntityTypes.ARMOR_STAND,
                    position, 0, 0, 0, new Vector3d(), List.of());
        }
        return new WrapperPlayServerSpawnEntity(id, Optional.of(uuid), EntityTypes.ARMOR_STAND,
                position, 0, 0, 0, 0, Optional.empty());
    }
    public static PacketWrapper<?> spawnTextDisplay(ClientVersion version, int id, UUID uuid, Vector3d position) {
        if (livingSpawnType(version) == PacketType.Play.Server.SPAWN_LIVING_ENTITY) {
            return new WrapperPlayServerSpawnLivingEntity(id, uuid, EntityTypes.TEXT_DISPLAY,
                    position, 0, 0, 0, new Vector3d(), List.of());
        }
        return new WrapperPlayServerSpawnEntity(id, Optional.of(uuid), EntityTypes.TEXT_DISPLAY,
                position, 0, 0, 0, 0, Optional.empty());
    }
    public static PacketWrapper<?> position(ClientVersion version, int id, Vector3d position,
                                             float yaw, float pitch, boolean ground) {
        if (positionType(version) == PacketType.Play.Server.ENTITY_TELEPORT) {
            return new WrapperPlayServerEntityTeleport(id, position, yaw, pitch, ground);
        }
        return new WrapperPlayServerEntityPositionSync(id,
                new EntityPositionData(position, new Vector3d(), yaw, pitch), ground);
    }

    public static PacketWrapper<?> swingMainHand(ClientVersion version, int id) {
        if (version.isNewerThanOrEquals(ClientVersion.V_26_3)) {
            return new WrapperPlayServerSwingAnimation(id, InteractionHand.MAIN_HAND,
                    new ItemSwingAnimation(ItemSwingAnimation.Type.WHACK, 6));
        }
        return new WrapperPlayServerEntityAnimation(id,
                WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM);
    }
}
