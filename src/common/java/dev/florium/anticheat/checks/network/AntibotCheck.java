package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.events.FloriumFlagEvent;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.api.config.ServerReport.Parameter;
import dev.florium.anticheat.checks.neural.aim.AimDatasetRecording;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.events.ServerTickEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.network.packets.FakeEntityIdAllocator;
import dev.florium.anticheat.network.packets.PacketEntityPackets;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.utils.DecoyName;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class AntibotCheck extends Check {
    public AntibotCheck(PlayerProfile profile) {
        super(profile, "fake_player", Category.NETWORK, "Network (antibot)", "Detects attacks against a simulated player");
        localCfg.put("timeout_ms", 5000);
        settingDetails.put("timeout_ms", new Parameter("Время ожидания, мс", Parameter.Kind.INTEGER, 0d, null));
        settingDetails.put("trigger_checks", new Parameter("ID проверок для запуска", Parameter.Kind.STRINGS, null, null));
        localCfg.put("trigger_checks", List.of(
                "sprint", "attack", "reach", "aim_ml"
        ));
    }

    public static final ArrayList<String> SKINS = new ArrayList<>(List.of(
            "e3RleHR1cmVzOntTS0lOOnt1cmw6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNjVjNzFlNDljZTFmM2U3N2I3Y2IwNDM4ZWU1MGM4ZjcxYzFlNjdjMDUzNmE2ODZkZDI0MWRhMGZmMTJhMGNkOCJ9fX0=",
            "e3RleHR1cmVzOntTS0lOOnt1cmw6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNWFiZDdkZjA5NmQyYzEzYjU0OTcwZDA0MTU3YWVkNTFkMDlmOWE5NmJkMjJkYjFiMjhkY2EyMzA4ZmYxZmUyNyJ9fX0=",
            "e3RleHR1cmVzOntTS0lOOnt1cmw6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvN2UyZTFmMjE4OTAxZTQ2ZWVjNTZmZDllM2EzYWIzNTIxOWM3ZTA4MTg2NGE4ZDAxOWRkNjJhNTUzYzhiOWU4NSJ9fX0=",
            "e3RleHR1cmVzOntTS0lOOnt1cmw6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvM2I1OTllZjk5NjQ4NGY2YjAyMmI5NWVjYjE1NDgxNGMwNTRhYzI5NTY5MzUwYWNlNzgxOTc1MTc5ZGQ5ZjAxZiJ9fX0="
    ));

    int fakeId = -1;
    Entity lastTarget = null;
    Vector3d prevPos = null;
    long timeout = -1;
    int hidden = 0;
    UserProfile fakeProfile;
    int fakePing;

    private com.github.retrooper.packetevents.protocol.player.ClientVersion packetVersion() {
        return com.github.retrooper.packetevents.PacketEvents.getAPI().getPlayerManager()
                .getUser(profile.getPlayer()).getPacketVersion();
    }

    @Override
    public void event(Object event) {
        if (event instanceof UseEntityEvent e) {
            if (e.getEntityId() == fakeId) {
                hidden = 2;
                timeout = System.currentTimeMillis();
                alert("attack fake player", 1);
            }
            lastTarget = e.getTarget();
        } else if (event instanceof FloriumFlagEvent e) {
            if (e.isExperimental()) return;
            if (ConfigCache.TEST || AimDatasetRecording.recordingCheat(profile.getPlayer().getUniqueId())) return;
            List<String> triggers = ((List<?>) localCfg.getOrDefault(
                    "trigger_checks",
                    List.of()
            )).stream()
                    .map(String::valueOf)
                    .map(String::toLowerCase)
                    .toList();

            String check = String.valueOf(e.getCheck()).toLowerCase();

            if (triggers.contains(check)) {
                profile.pendingBot = true;
            }
        } else if (event instanceof PacketSendEvent e) {
            PacketTypeCommon type = e.getPacketType();
            if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                WrapperPlayServerDestroyEntities packet = new WrapperPlayServerDestroyEntities(e);
                for (int id : packet.getEntityIds()) {
                    FakeEntityIdAllocator.release(id);
                    if (id == fakeId) fakeId = -1;
                }
            } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnEntity(e).getEntityId()
                );
            } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnPlayer(e).getEntityId()
                );
            } else if (type == PacketType.Play.Server.SPAWN_LIVING_ENTITY) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnLivingEntity(e).getEntityId()
                );
            } else if (type == PacketType.Play.Server.SPAWN_EXPERIENCE_ORB) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnExperienceOrb(e).getEntityId()
                );
            } else if (type == PacketType.Play.Server.SPAWN_PAINTING) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnPainting(e).getEntityId()
                );
            } else if (type == PacketType.Play.Server.SPAWN_WEATHER_ENTITY) {
                FakeEntityIdAllocator.add(
                        new WrapperPlayServerSpawnWeatherEntity(e).getEntityId()
                );
            }
        } else if (event instanceof ServerTickEvent e) {
            Player local = profile.getPlayer();

            if (fakeId == -1 && profile.pendingBot) {
                if (lastTarget != null
                        && lastTarget.isValid()
                        && !lastTarget.equals(local)) {
                    hidden = 2;
                    if (dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
                        local.hideEntity(FloriumAC.getInstance(), lastTarget);
                    } else if (lastTarget instanceof Player target) {
                        local.hidePlayer(FloriumAC.getInstance(), target);
                    }
                }

                timeout = System.currentTimeMillis();
                profile.pendingBot = false;

                fakeId = FakeEntityIdAllocator.allocate();
                if (fakeId < 0) {
                    restoreHiddenTarget(local);
                    return;
                }
                spawnBot();
            }

            boolean shouldRemove = System.currentTimeMillis() - timeout > ((Number) localCfg.get("timeout_ms")).longValue() && profile.botTicks-- < 0;
            if (fakeId != -1 && shouldRemove) {
                sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.playerInfo(
                        packetVersion(), fakeProfile, fakePing, true, false));
                sendSilent(new WrapperPlayServerDestroyEntities(fakeId));

                FakeEntityIdAllocator.release(fakeId);

                fakeId = -1;
                prevPos = null;
                timeout = -1;

                restoreHiddenTarget(local);
            }

            if (fakeId != -1) {
                if (e.tick % ThreadLocalRandom.current().nextInt(1, 8) == 0) {
                    fakePing = ThreadLocalRandom.current().nextInt(20, 100);
                    sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.playerInfo(
                            packetVersion(), fakeProfile, fakePing, false, true));
                }
                if (e.tick % ThreadLocalRandom.current().nextInt(5, 15) == 0) {
                    sendSilent(PacketEntityPackets.swingMainHand(packetVersion(), fakeId));
                }
            }

            if (hidden > 0) {
                hidden--;

                if (hidden == 0) {
                    restoreHiddenTarget(local);
                }
            }
        } else if (event instanceof PacketReceiveEvent e) {
            if (!WrapperPlayClientPlayerFlying.isFlying(e.getPacketType())) {
                return;
            }

            if (fakeId < 0) {
                prevPos = null;
                return;
            }

            Player local = profile.getPlayer();

            WrapperPlayClientPlayerFlying packet =
                    new WrapperPlayClientPlayerFlying(e);

            Location loc = packet.getLocation();

            if (!packet.hasPositionChanged()) {
                org.bukkit.Location position = local.getLocation();
                loc.setPosition(new Vector3d(
                        position.getX(),
                        position.getY(),
                        position.getZ()
                ));
            }

            if (!packet.hasRotationChanged()) {
                loc.setYaw(profile.packetRotation.yaw());
                loc.setPitch(profile.packetRotation.pitch());
            }

            float yaw = loc.getYaw();
            float pitch = loc.getPitch();

            double yawRad = Math.toRadians(yaw);
            double pitchRad = Math.toRadians(pitch);

            double cosPitch = Math.cos(pitchRad);

            double dirX = Math.sin(yawRad) * cosPitch;
            double dirY = Math.sin(pitchRad);
            double dirZ = -Math.cos(yawRad) * cosPitch;

            final double DIST = 3.0D;

            Vector3d actual = new Vector3d(
                    loc.getX() + dirX * DIST,
                    loc.getY() + dirY * DIST * 1.2D + ThreadLocalRandom.current().nextFloat(0, 0.5f),
                    loc.getZ() + dirZ * DIST
            );

            if (prevPos == null) {
                sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.position(
                        packetVersion(), fakeId, actual, yaw, pitch, packet.isOnGround()));
                sendSilent(new WrapperPlayServerEntityHeadLook(fakeId, yaw));

                prevPos = actual;
                return;
            }

            Vector3d delta = actual.subtract(prevPos);

            double distance = prevPos.distance(actual);

            if (distance >= 16D) {
                sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.position(
                        packetVersion(), fakeId, actual, yaw, pitch,
                        ThreadLocalRandom.current().nextBoolean()));

                sendSilent(new WrapperPlayServerEntityHeadLook(fakeId, yaw));

                prevPos = actual;
                return;
            }

            if (delta.x != 0.0D
                    || delta.y != 0.0D
                    || delta.z != 0.0D
                    || packet.hasRotationChanged()) {

                WrapperPlayServerEntityRelativeMoveAndRotation move =
                        new WrapperPlayServerEntityRelativeMoveAndRotation(
                                fakeId,
                                delta.x,
                                delta.y,
                                delta.z,
                                yaw,
                                pitch,
                                ThreadLocalRandom.current().nextBoolean()
                        );

                sendSilent(move);

                sendSilent(new WrapperPlayServerEntityHeadLook(fakeId, yaw));

                prevPos = actual;
            }
        }
    }

    private void spawnBot() {
        Player local = profile.getPlayer();
        String name = DecoyName.next();

        UUID uuid = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + name)
                        .getBytes(StandardCharsets.UTF_8)
        );
        String skin = SKINS.get(
                ThreadLocalRandom.current().nextInt(SKINS.size())
        );

        TextureProperty property = new TextureProperty(
                "textures",
                skin,
                null
        );

        UserProfile userProfile = new UserProfile(
                uuid,
                name,
                List.of(property)
        );
        fakeProfile = userProfile;
        fakePing = ThreadLocalRandom.current().nextInt(20, 100);
        sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.playerInfo(
                packetVersion(), fakeProfile, fakePing, false, false));
        org.bukkit.Location location = local.getLocation().subtract(local.getLocation().getDirection().multiply(2));
        sendSilent(dev.florium.anticheat.network.packets.PacketEntityPackets.spawnPlayer(
                packetVersion(), fakeId, uuid,
                new Vector3d(location.getX(), location.getY(), location.getZ()),
                ThreadLocalRandom.current().nextFloat(0, 180), 0));
    }

    private void restoreHiddenTarget(Player viewer) {
        if (lastTarget != null
                && lastTarget.isValid()
                && !lastTarget.equals(viewer)) {
            if (dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
                viewer.showEntity(FloriumAC.getInstance(), lastTarget);
            } else if (lastTarget instanceof Player target) {
                viewer.showPlayer(FloriumAC.getInstance(), target);
            }
        }

        hidden = 0;
    }
}
