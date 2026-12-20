package dev.florium.anticheat.listeners;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.*;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.network.exploits.ExploitCheck;
import dev.florium.anticheat.checks.neural.aim.AimMLCheck;
import dev.florium.anticheat.checks.neural.aim.AimPositionHistory;
import dev.florium.anticheat.compat.common.ServerCompatibility;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.events.AimFrameEvent;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.events.ClientTickEvent;
import dev.florium.anticheat.events.EntityActionEvent;
import dev.florium.anticheat.events.GroundStatusEvent;
import dev.florium.anticheat.events.MoveEvent;
import dev.florium.anticheat.events.NoRotationEvent;
import dev.florium.anticheat.events.RotationEvent;
import dev.florium.anticheat.events.TransactionAck;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.network.EntityCache;
import dev.florium.anticheat.network.NetworkDiagnostics;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.platform.VersionUtil;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.player.rotation.Rotation;
import dev.florium.anticheat.services.MonitorHologramService;
import dev.florium.anticheat.services.PlayerSyncService;
import dev.florium.anticheat.services.PlayerSyncState.CombatSnapshot;
import dev.florium.anticheat.services.PlayerSyncState;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

public final class NetworkPacketListener implements PacketListener {
    private static final List<String> FLORIUM_COMPLETE = List.of("florium", "fac", "floriumac:fac");
    private static final List<String> FAKE_COMPLETE = List.of(
            "nocheatplus",
            "grimac",
            "aac",
            "intave",
            "horizon",
            "vulcan",
            "Vulcan",
            "spartan",
            "kauri",
            "anticheatreloaded",
            "matrix",
            "themis",
            "negativity",
            "polar",
            "sentinel",
            "sloth",
            "shard",
            "cloudac",
            "oceanac",
            "godseye"
    );

    private final int healthIndex = VersionUtil.is1_17orAbove() ? 9 : 8;

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        NetworkDiagnostics.received(event.getChannel(), event.getPacketType());
        if (event.isCancelled() || event.getConnectionState() != ConnectionState.PLAY) return;

        Player player = event.getPlayer();
        if (player == null) return;
        long receivedAt = System.currentTimeMillis();
        int readerIndex = ByteBufHelper.readerIndex(event.getByteBuf());
        try {
            handleReceive(event, player, receivedAt, readerIndex);
        } catch (RuntimeException failure) {
            // Any exception escaping a wrapper read on the Netty thread is treated by
            // PacketEvents as a protocol error and kicks the player ("Invalid packet").
            // Drop our inspection of this packet and let the original buffer through.
            ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
            NetworkDiagnostics.failure(player, "receive " + event.getPacketType() + " failed", failure);
        }
    }

    private void handleReceive(PacketReceiveEvent event, Player player, long receivedAt, int readerIndex) {
        if (cancelSos(event)) {
            event.setCancelled(true);
            PlatformScheduler.runEntity(FloriumAC.getInstance(), player, () -> sosAlert(player));
            return;
        }

        PlayerProfile profile = Players.getProfile(player);
        if (profile == null) return;
        var type = event.getPacketType();
        if (type == PacketType.Play.Client.PLAYER_DIGGING && CheckEvents.isRemoteEnabled()) {
            for (var check : profile.getChecks()) {
                if (check.enabled && check instanceof ExploitCheck exploit && exploit.cancelAtReceipt(event)) {
                    event.setCancelled(true);
                    return;
                }
            }
        }

        CapturedUse use = null;
        if (type == PacketType.Play.Client.INTERACT_ENTITY || type == PacketType.Play.Client.ATTACK) {
            use = captureUse(event, profile);
            if (event.isCancelled()) return;
        }

        ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
        dispatchIncoming(event, player, profile, receivedAt, use);
        if (!event.isCancelled()) {
            ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
            acknowledge(event, player, profile);
        }
    }

    private void dispatchIncoming(PacketReceiveEvent event, Player player, PlayerProfile profile,
                                  long receivedAt, CapturedUse use) {
        if (PlatformScheduler.isOwned(player)) {
            processIncoming(event, profile, receivedAt, use);
            return;
        }
        PacketReceiveEvent copy = event.clone();
        PacketEventScheduler.runEntity(FloriumAC.getInstance(), player, copy, () -> {
            if (profile.isOnline() && profile.getPlayer() == player) {
                processIncoming(copy, profile, receivedAt, use);
            }
        });
    }

    private void processIncoming(PacketReceiveEvent event, PlayerProfile profile, long receivedAt, CapturedUse use) {
        int readerIndex = ByteBufHelper.readerIndex(event.getByteBuf());
        var type = event.getPacketType();
        try {
            if (use != null) {
                dispatchUse(event, profile, use);
            } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
                handleAction(event, profile);
            } else if (type == PacketType.Play.Client.USE_ITEM || type == PacketType.Play.Client.PLAYER_DIGGING
                    || type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
                if (profile.getMovementCheckRunner().active()) trackItemUse(event, profile);
            } else if (type == PacketType.Play.Client.CLIENT_TICK_END) {
                if (profile.getMovementCheckRunner().active() && hasTickEnd(event)) {
                    profile.getMovementCheckRunner().tickEnd(event.getUser().getClientVersion());
                }
            } else if (type == PacketType.Play.Client.PLAYER_INPUT) {
                var input = new WrapperPlayClientPlayerInput(event);
                profile.getMovementInputState().updateInput(input.isForward(), input.isBackward(), input.isLeft(),
                        input.isRight(), input.isJump(), input.isShift(), input.isSprint());
                profile.setSneaking(input.isShift());
            } else if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
                profile.getMovementInputState().updateClientFlying(new WrapperPlayClientPlayerAbilities(event).isFlying());
            } else if (WrapperPlayClientPlayerFlying.isFlying(type)) {
                handleMovement(event, profile, receivedAt);
            }
            if (!event.isCancelled()) {
                ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
                profile.run(event);
            }
        } catch (RuntimeException failure) {
            ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
            NetworkDiagnostics.failure(profile.getPlayer(), "process " + type + " failed", failure);
        }
    }

    private static void trackItemUse(PacketReceiveEvent event, PlayerProfile profile) {
        var type = event.getPacketType();
        var runner = profile.getMovementCheckRunner();
        Player player = profile.getPlayer();
        if (type == PacketType.Play.Client.USE_ITEM) {
            boolean offHand = new WrapperPlayClientUseItem(event).getHand() == InteractionHand.OFF_HAND;
            var client = event.getUser().getClientVersion();
            double factor = client != null && client != ClientVersion.UNKNOWN
                    && client.isNewerThanOrEquals(ClientVersion.V_1_21_11)
                    ? ServerCompatibility.get().heldItemUseSpeed(player, offHand) : 0.2F;
            runner.itemUse(factor);
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            if (player.isHandRaised() && player.getActiveItemHand() == EquipmentSlot.HAND
                    && new WrapperPlayClientHeldItemChange(event).getSlot() != player.getInventory().getHeldItemSlot()) {
                runner.itemUse(1);
            }
        } else {
            switch (new WrapperPlayClientPlayerDigging(event).getAction()) {
                case RELEASE_USE_ITEM, SWAP_ITEM_WITH_OFFHAND -> runner.itemUse(1);
                default -> {}
            }
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) return;
        NetworkDiagnostics.sent(event.getChannel(), event.getPacketType());
        if (event.getConnectionState() != ConnectionState.PLAY) return;

        int readerIndex = ByteBufHelper.readerIndex(event.getByteBuf());
        Player player = event.getPlayer();
        try {
            maskOutgoing(event);
            if (player == null) return;
            PlayerProfile profile = Players.getProfile(player);
            if (profile == null) return;
            if (requiresPlayerThread(event.getPacketType())) {
                if (PlatformScheduler.isOwned(player)) {
                    processOutgoing(event, profile);
                } else {
                    PacketSendEvent copy = event.clone();
                    PacketEventScheduler.runEntity(FloriumAC.getInstance(), player, copy, () -> {
                        if (profile.isOnline() && profile.getPlayer() == player) {
                            processOutgoing(copy, profile);
                        }
                    });
                }
            }
            if (!event.isCancelled()) {
                ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
                trackOutgoing(event, player, profile);
            }
        } catch (RuntimeException failure) {
            // Same rule as inbound: never let our wrapper inspection escape into
            // PacketEvents' encoder, which would disconnect the player as "Invalid packet".
            ByteBufHelper.readerIndex(event.getByteBuf(), readerIndex);
            NetworkDiagnostics.failure(player, "send " + event.getPacketType() + " failed", failure);
        }
    }

    static boolean requiresPlayerThread(PacketTypeCommon type) {
        return type == PacketType.Play.Server.PLAYER_ABILITIES
                || type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK
                || type == PacketType.Play.Server.OPEN_WINDOW
                || type == PacketType.Play.Server.CLOSE_WINDOW
                || type == PacketType.Play.Server.DESTROY_ENTITIES
                || type == PacketType.Play.Server.SPAWN_ENTITY
                || type == PacketType.Play.Server.SPAWN_PLAYER
                || type == PacketType.Play.Server.SPAWN_LIVING_ENTITY
                || type == PacketType.Play.Server.SPAWN_EXPERIENCE_ORB
                || type == PacketType.Play.Server.SPAWN_PAINTING
                || type == PacketType.Play.Server.SPAWN_WEATHER_ENTITY;
    }

    private void processOutgoing(PacketSendEvent event, PlayerProfile profile) {
        var type = event.getPacketType();
        if (type == PacketType.Play.Server.PLAYER_ABILITIES) {
            var packet = new WrapperPlayServerPlayerAbilities(event);
            profile.getMovementInputState().updateAbilities(packet.isFlying(), packet.isFlightAllowed(), packet.getFlySpeed());
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            markTeleport(profile);
        } else {
            profile.run(event);
        }
    }

    private void markTeleport(PlayerProfile profile) {
        profile.getMovementCheckRunner().reset();
        profile.setLastTeleport(System.currentTimeMillis());
        profile.setIgnoreFirstTick(true);
    }

    private void handleAction(PacketReceiveEvent event, PlayerProfile profile) {
        var packet = new WrapperPlayClientEntityAction(event);
        switch (packet.getAction()) {
            case START_SNEAKING -> profile.sneaking = true;
            case STOP_SNEAKING -> profile.sneaking = false;
            case START_SPRINTING -> profile.sprinting = true;
            case STOP_SPRINTING -> profile.sprinting = false;
            case START_FLYING_WITH_ELYTRA -> {
                if (profile.getMovementCheckRunner().active()) profile.getMovementCheckRunner().requestGlide();
                return;
            }
            default -> { return; }
        }
        profile.run(new EntityActionEvent(packet.getAction()));
    }

    private void handleMovement(PacketReceiveEvent event, PlayerProfile profile, long receivedAt) {
        Player player = profile.getPlayer();
        var packet = new WrapperPlayClientPlayerFlying(event);
        var position = packet.getLocation();
        boolean hasPosition = packet.hasPositionChanged();
        boolean hasRotation = packet.hasRotationChanged();
        if (hasPosition && (!validCoordinate(position.getX()) || !validCoordinate(position.getY())
                || !validCoordinate(position.getZ()))) return;
        if (hasRotation && (!validCoordinate(position.getYaw()) || !validCoordinate(position.getPitch()))) return;

        profile.setFrom(profile.getTo().clone());
        Location next = profile.getTo().clone();
        next.setWorld(player.getWorld());
        if (hasPosition) {
            next.setX(position.getX());
            next.setY(position.getY());
            next.setZ(position.getZ());
        }
        if (hasRotation) {
            next.setYaw(position.getYaw());
            next.setPitch(position.getPitch());
        }
        profile.setTo(next);
        var runner = profile.getMovementCheckRunner();
        // A previous async result never verifies the current packet.
        Boolean contact = runner.movement(hasPosition, packet.isOnGround(), event.getUser().getClientVersion());
        boolean verified = contact != null;
        profile.setGround(verified ? contact : player.isOnGround());
        profile.setAirTicks(profile.isGround() ? 0 : profile.getAirTicks() + 1);
        boolean isTeleporting =
                receivedAt - profile.getLastTeleport() < 500L
                        || profile.isIgnoreFirstTick();
        Rotation frameFrom = new Rotation(
                profile.getFrom().getYaw(),
                profile.getFrom().getPitch());
        Rotation frameTo = new Rotation(
                profile.getTo().getYaw(),
                profile.getTo().getPitch());
        RotationEvent rotation = hasRotation ? new RotationEvent(profile, frameFrom, frameTo) : null;
        Rotation aimDelta = rotation == null ? Rotation.ZERO : rotation.getDelta();
        AimPositionHistory.record(
                player.getUniqueId(),
                profile.getTo(),
                receivedAt,
                profile.isSneaking()
        );
        if (rotation != null) {
            profile.packetRotation = frameTo;

            if (!isTeleporting) {
                profile.run(rotation);
            }
            profile.setIgnoreFirstTick(false);
        } else {
            if (!profile.isIgnoreFirstTick() && profile.getLastTeleport() + 1000 < System.currentTimeMillis()) {
                if (profile.getTo().toVector().distance(profile.getFrom().toVector()) > 1e-4) {
                    profile.run(new NoRotationEvent(profile));
                }
            }
        }
        if (isTeleporting) {
            AimMLCheck.invalidateFrame(profile);
        } else {
            AimMLCheck.acceptFrame(profile, new AimFrameEvent(
                    profile,
                    aimDelta,
                    hasRotation,
                    hasPosition,
                    receivedAt,
                    profile.getTo(),
                    profile.getMovementInputState().snapshot()
            ));
        }

        profile.run(new GroundStatusEvent(
                profile,
                profile.getFrom(),
                profile.getTo(),
                packet.isOnGround(),
                profile.isGround(),
                verified,
                hasPosition
        ));
        profile.getPastLoc().add(profile.getTo());
        profile.lastPosition = System.currentTimeMillis();
        profile.run(new MoveEvent(
                profile,
                profile.getFrom(),
                profile.getTo(),
                hasPosition
        ));

        if (profile.transactionBoot) PlayerSyncService.startChecking(profile);
    }

    private static boolean validCoordinate(double value) {
        return Double.isFinite(value) && Math.abs(value) <= 3.0E8;
    }

    private CapturedUse captureUse(PacketReceiveEvent event, PlayerProfile profile) {
        boolean attack = event.getPacketType() == PacketType.Play.Client.ATTACK;
        int entityId;
        if (attack) {
            entityId = new WrapperPlayClientAttack(event).getEntityId();
        } else {
            WrapperPlayClientInteractEntity packet = new WrapperPlayClientInteractEntity(event);
            attack = packet.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK;
            entityId = packet.getEntityId();
        }
        if (attack && CheckEvents.isRemoteEnabled()
                && profile.getAttackBlockToTime() > System.currentTimeMillis()) {
            event.setCancelled(true);
            return null;
        }
        CombatSnapshot snapshot = attack
                ? profile.getCWorld().capture(entityId) : null;
        Entity targetAtReceipt = EntityCache.get(entityId);
        return new CapturedUse(entityId, attack, snapshot, targetAtReceipt);
    }

    private void dispatchUse(PacketReceiveEvent event, PlayerProfile profile, CapturedUse use) {
        if (event.isCancelled()) return;

        Entity entity = use.target() == null ? EntityCache.get(use.entityId()) : use.target();
        long replayAttackId = 0;
        if (use.attack() && entity != null) {
            replayAttackId = ManualReviewService.captureAttack(profile, entity);
        }
        if (use.attack()) {
            profile.setTarget(use.target());
        }
        UseEntityEvent e = new UseEntityEvent(
                entity, use.attack(), use.entityId(), event.isCancelled(), use.snapshot(), replayAttackId);
        profile.run(e);
        if (use.attack() && CheckEvents.isRemoteEnabled()
                && profile.getAttackBlockToTime() > System.currentTimeMillis())
            e.setCancelled(true);
        profile.getUseEntityCancellation().record(System.currentTimeMillis(), e);
        if (e.isCancelled()) {
            event.setCancelled(true);
        } else if (use.attack() && profile.isSprinting() && profile.getMovementCheckRunner().active()) {
            profile.getMovementCheckRunner().attack();
        }
    }

    private record CapturedUse(int entityId, boolean attack, CombatSnapshot snapshot, Entity target) { }

    private boolean cancelSos(PacketReceiveEvent event) {
        if (!ConfigCache.SOS_ENABLED) return false;
        if (event.getPacketType() == PacketType.Play.Client.CHAT_MESSAGE) {
            String message = new WrapperPlayClientChatMessage(event).getMessage();
            return ConfigCache.SOS_TRIGGERS.contains(
                    message.toLowerCase(Locale.ROOT).replaceAll("[^A-Za-zА-Яа-я]", ""));
        }
        if (!ConfigCache.SOS_COMMAND) return false;
        if (event.getPacketType() == PacketType.Play.Client.CHAT_COMMAND)
            return new WrapperPlayClientChatCommand(event).getCommand().equalsIgnoreCase("sos");
        if (event.getPacketType() == PacketType.Play.Client.CHAT_COMMAND_UNSIGNED)
            return new WrapperPlayClientChatCommandUnsigned(event).getCommand().equalsIgnoreCase("sos");
        return false;
    }

    private void sosAlert(Player player) {
        MessageUtils.sendAsAlert(Translation.format("sos.alert",
                "player", player.getName()
        ));
        MessageUtils.sendPlayer(player, Translation.get("sos.player"));
    }

    private void acknowledge(PacketReceiveEvent event, Player player, PlayerProfile profile) {
        var type = event.getPacketType();
        if (type == PacketType.Play.Client.CLIENT_TICK_END) {
            if (hasTickEnd(event)) onPlayerThread(player, profile, () -> advanceTickBase(profile));
            return;
        }
        PlayerSyncState state = profile.getSyncState();
        long now = PlayerSyncService.now();
        long id;
        if (VersionUtil.is1_17orAbove() && type == PacketType.Play.Client.PONG) {
            id = new WrapperPlayClientPong(event).getId();
        } else if (!VersionUtil.is1_17orAbove() && VersionUtil.is1_12orAbove()
                && type == PacketType.Play.Client.WINDOW_CONFIRMATION) {
            var response = new WrapperPlayClientWindowConfirmation(event);
            if (response.getWindowId() != 0) return;
            id = response.getActionId();
        } else if (!VersionUtil.is1_12orAbove() && type == PacketType.Play.Client.KEEP_ALIVE) {
            id = new WrapperPlayClientKeepAlive(event).getId();
        } else return;
        if (id < Integer.MIN_VALUE || id > Integer.MAX_VALUE || !state.owns((int) id)) return;
        event.setCancelled(true);
        PlayerSyncState.Ack ack = state.acknowledge((int) id, now);
        if (ack == null) return;
        profile.transactionPing = ack.rttMillis();
        profile.transactionLastTime = System.currentTimeMillis();
        profile.getLatencyTracker().record(ack.rttMillis(), profile.transactionLastTime);
        TransactionAck transaction = new TransactionAck(profile, profile.transactionLastTime, ack.rttMillis());
        boolean transactionIsTickBoundary = !hasTickEnd(event);
        onPlayerThread(player, profile, () -> {
            if (state.generation() != ack.generation()) return;
            profile.getMovementCheckRunner().confirm(ack.sequence());
            profile.getPing().add(ack.rttMillis());
            if (transactionIsTickBoundary) advanceTickBase(profile);
            profile.run(transaction);
        });
    }

    private static boolean hasTickEnd(PacketReceiveEvent event) {
        return usesClientTickEnd(event.getUser().getClientVersion(),
                PacketEvents.getAPI().getServerManager().getVersion());
    }

    static boolean usesClientTickEnd(ClientVersion client, ServerVersion server) {
        return client != null && client != ClientVersion.UNKNOWN
                && client.isNewerThanOrEquals(ClientVersion.V_1_21_2)
                && server.isNewerThanOrEquals(ServerVersion.V_1_21_2);
    }

    private static void advanceTickBase(PlayerProfile profile) {
        profile.tickBase++;
        profile.run(ClientTickEvent.INSTANCE);
    }

    private static void onPlayerThread(Player player, PlayerProfile profile, Runnable action) {
        if (PlatformScheduler.isOwned(player)) {
            PacketEventScheduler.beforeServerAction(player);
            if (profile.getPlayer() == player && profile.isOnline()) action.run();
            return;
        }
        PacketEventScheduler.enqueue(FloriumAC.getInstance(), player, () -> {
            if (profile.getPlayer() == player && profile.isOnline()) action.run();
        }, () -> {});
    }

    private void trackOutgoing(PacketSendEvent event, Player player, PlayerProfile profile) {
        PlayerSyncState state = profile.getSyncState();
        var type = event.getPacketType();
        if (type == PacketType.Play.Server.SET_PASSENGERS) {
            var packet = new WrapperPlayServerSetPassengers(event);
            int[] passengers = packet.getPassengers();
            int[] trackedPassengers = passengers.clone();
            int vehicleId = packet.getEntityId();
            event.getTasksAfterSend().add(() -> {
                if (!event.isCancelled()) state.passengers(vehicleId, trackedPassengers);
            });
            int[] combined = MonitorHologramService.withHologramPassenger(player, packet.getEntityId(), passengers);
            if (combined != passengers) {
                packet.setPassengers(combined);
                event.markForReEncode(true);
            }
        }
        if (type == PacketType.Play.Server.BUNDLE
                || type == PacketType.Play.Server.RESPAWN
                || type == PacketType.Play.Server.CONFIGURATION_START) {
            event.getPostTasks().add(() -> {
                if (event.isCancelled()) return;
                if (type == PacketType.Play.Server.BUNDLE) state.bundleBoundary();
                else {
                    profile.transactionBoot = true;
                    state.reset();
                }
            });
        }
        Long marker = null;
        if (type == PacketType.Play.Server.PING) marker = (long) new WrapperPlayServerPing(event).getId();
        else if (type == PacketType.Play.Server.WINDOW_CONFIRMATION) {
            var request = new WrapperPlayServerWindowConfirmation(event);
            if (request.getWindowId() == 0) marker = (long) request.getActionId();
        } else if (type == PacketType.Play.Server.KEEP_ALIVE) marker = new WrapperPlayServerKeepAlive(event).getId();
        if (marker != null && marker >= Integer.MIN_VALUE && marker <= Integer.MAX_VALUE
                && state.isReserved(marker.intValue())) {
            int id = marker.intValue();
            event.getTasksAfterSend().add(() -> {
                if (!event.isCancelled()) state.sent(id, PlayerSyncService.now());
            });
            return;
        }
        if (profile.getMovementCheckRunner().active()
                && (type == PacketType.Play.Server.ENTITY_VELOCITY || type == PacketType.Play.Server.EXPLOSION)) {
            boolean additive = type == PacketType.Play.Server.EXPLOSION;
            Vector3d motion;
            if (additive) motion = new WrapperPlayServerExplosion(event).getKnockback();
            else {
                var velocity = new WrapperPlayServerEntityVelocity(event);
                if (velocity.getEntityId() != player.getEntityId()) return;
                motion = velocity.getVelocity();
            }
            if (motion == null) return;
            Vector impulse = new Vector(motion.x, motion.y, motion.z);
            event.getTasksAfterSend().add(() -> {
                if (event.isCancelled()) return;
                long sequence = state.velocitySent();
                onPlayerThread(player, profile, () -> profile.getMovementCheckRunner().impulse(sequence, impulse, additive));
            });
            return;
        }
        trackWorld(event, player, profile);
    }

    private void trackWorld(PacketSendEvent event, Player player, PlayerProfile profile) {
        var type = event.getPacketType();
        PlayerSyncState state = profile.getSyncState();
        Runnable update = null;
        Integer movedEntity = null;
        Vector3d movementDelta = null;
        if (type == PacketType.Play.Server.CHANGE_GAME_STATE) {
            var packet = new WrapperPlayServerChangeGameState(event);
            if (packet.getReason() != WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) return;
            boolean creative = packet.getValue() == 1.0f;
            update = () -> state.creative(creative);
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            update = state::observerTeleport;
        } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            var p = new WrapperPlayServerSpawnPlayer(event);
            int id = p.getEntityId();
            Vector3d pos = p.getPosition();
            PlayerMetadata metadata = playerMetadata(p.getEntityMetadata(), event.getUser().getClientVersion());
            update = () -> {
                long sentAt = PlayerSyncService.now();
                state.spawn(id, pos.x, pos.y, pos.z, sentAt);
                state.metadata(id, metadata.pose(), metadata.sprinting(), sentAt);
                MonitorHologramService.resetTarget(player, id);
            };
        } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            var p = new WrapperPlayServerSpawnEntity(event);
            if (p.getEntityType() != EntityTypes.PLAYER) return;
            int id = p.getEntityId();
            Vector3d pos = p.getPosition();
            update = () -> {
                state.spawn(id, pos.x, pos.y, pos.z, PlayerSyncService.now());
                MonitorHologramService.resetTarget(player, id);
            };
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
            var p = new WrapperPlayServerEntityRelativeMove(event);
            int id = p.getEntityId();
            double x = p.getDeltaX(), y = p.getDeltaY(), z = p.getDeltaZ();
            movedEntity = id;
            movementDelta = new Vector3d(x, y, z);
            update = () -> state.position(id, x, y, z, true, PlayerSyncService.now());
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            var p = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            int id = p.getEntityId();
            double x = p.getDeltaX(), y = p.getDeltaY(), z = p.getDeltaZ();
            movedEntity = id;
            movementDelta = new Vector3d(x, y, z);
            update = () -> state.position(id, x, y, z, true, PlayerSyncService.now());
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            var p = new WrapperPlayServerEntityTeleport(event);
            int id = p.getEntityId();
            Vector3d pos = p.getPosition();
            movedEntity = id;
            RelativeFlag flags = p.getRelativeFlags();
            boolean relative = flags != null
                    && (flags.has(RelativeFlag.X) || flags.has(RelativeFlag.Y) || flags.has(RelativeFlag.Z));
            update = () -> state.teleport(id, pos.x, pos.y, pos.z, relative, PlayerSyncService.now());
        } else if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
            var p = new WrapperPlayServerEntityPositionSync(event);
            int id = p.getId();
            Vector3d pos = p.getValues().getPosition();
            movedEntity = id;
            update = () -> state.position(id, pos.x, pos.y, pos.z, false, PlayerSyncService.now());
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            var packet = new WrapperPlayServerEntityMetadata(event);
            int id = packet.getEntityId();
            if (!state.tracksPlayer(id)) return;
            PlayerMetadata metadata = playerMetadata(packet.getEntityMetadata(), event.getUser().getClientVersion());
            if (metadata.pose() != null || metadata.sprinting() != null) {
                update = () -> state.metadata(id, metadata.pose(), metadata.sprinting(), PlayerSyncService.now());
            }
        } else if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            var packet = new WrapperPlayServerUpdateAttributes(event);
            int id = packet.getEntityId();
            if (!state.tracksPlayer(id)) return;
            ClientVersion client = event.getUser().getClientVersion();
            if (client != null && client.isOlderThan(ClientVersion.V_1_20_5)) return;
            for (var property : packet.getProperties()) {
                if (property.getAttribute() == Attributes.SCALE) {
                    double scale = property.calcValue();
                    update = () -> state.scale(id, scale, PlayerSyncService.now());
                    break;
                }
            }
        } else if (type == PacketType.Play.Server.BLOCK_CHANGE) {
            var position = new WrapperPlayServerBlockChange(event).getBlockPosition();
            update = () -> state.blockUpdate(position.getX(), position.getY(), position.getZ(), System.nanoTime());
        } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
            var blocks = new WrapperPlayServerMultiBlockChange(event).getBlocks();
            var positions = new Vector3i[blocks.length];
            for (int i = 0; i < blocks.length; i++) {
                var block = blocks[i];
                positions[i] = new Vector3i(block.getX(), block.getY(), block.getZ());
            }
            update = () -> state.blockUpdates(positions, System.nanoTime());
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            int[] ids = new WrapperPlayServerDestroyEntities(event).getEntityIds().clone();
            update = () -> {
                for (int id : ids) {
                    state.destroy(id);
                    MonitorHologramService.resetTarget(player, id);
                }
            };
        } else if (type == PacketType.Play.Server.RESPAWN) {
            boolean creative = new WrapperPlayServerRespawn(event).getGameMode()
                    == com.github.retrooper.packetevents.protocol.player.GameMode.CREATIVE;
            update = () -> {
                state.resetView();
                state.creative(creative);
            };
        }
        if (update != null) {
            Runnable applied = update;
            event.getTasksAfterSend().add(() -> {
                if (!event.isCancelled()) applied.run();
            });
        }
        if (movedEntity != null) {
            int id = movedEntity;
            Vector3d delta = movementDelta;
            event.getTasksAfterSend().add(() -> {
                if (!event.isCancelled()) MonitorHologramService.follow(player, id, state, delta);
            });
        }
    }

    private static PlayerMetadata playerMetadata(List<EntityData<?>> metadata, ClientVersion client) {
        if (metadata == null) return new PlayerMetadata(null, null);
        EntityPose explicitPose = null;
        EntityPose legacyPose = null;
        Boolean sprinting = null;
        for (var entry : metadata) {
            if (entry.getValue() instanceof EntityPose pose) explicitPose = pose;
            if (entry.getIndex() == 0 && entry.getValue() instanceof Byte flags) {
                sprinting = (flags & 0x08) != 0;
                if (client == null || !client.isOlderThan(ClientVersion.V_1_14)) continue;
                if ((flags & 0x80) != 0 && client.isNewerThanOrEquals(ClientVersion.V_1_9)) {
                    legacyPose = EntityPose.FALL_FLYING;
                } else if ((flags & 0x10) != 0 && client.isNewerThanOrEquals(ClientVersion.V_1_13)) {
                    legacyPose = EntityPose.SWIMMING;
                } else {
                    legacyPose = (flags & 0x02) != 0 ? EntityPose.CROUCHING : EntityPose.STANDING;
                }
            }
        }
        return new PlayerMetadata(explicitPose == null ? legacyPose : explicitPose, sprinting);
    }

    private record PlayerMetadata(EntityPose pose, Boolean sprinting) {}

    private void maskOutgoing(PacketSendEvent event) {
        var type = event.getPacketType();
        if (type == PacketType.Play.Server.ENTITY_METADATA) {
            maskMetadata(event);
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            maskEquipment(event);
        } else if (type == PacketType.Play.Server.TAB_COMPLETE) {
            maskSuggestions(event);
        }
    }

    private void maskMetadata(PacketSendEvent event) {
        int healthMode = ConfigCache.PACKET_FLOW_HEALTH_TYPE;
        int itemMode = ConfigCache.PACKET_FLOW_DROPPED_ITEM_TYPE;
        if (healthMode == -1 && itemMode == -1) return;
        if (!(event.getPlayer() instanceof Player viewer)) return;

        var packet = new WrapperPlayServerEntityMetadata(event);
        if (viewer.getEntityId() == packet.getEntityId()) return;
        // Lock-free entity lookup: this runs on Netty threads, where SpigotConversionUtil
        // walks Bukkit worlds and reflects into CraftWorld/Level.
        Entity entity = EntityCache.get(packet.getEntityId());
        boolean hideHealth = entity instanceof Player && healthMode >= 0;
        boolean hideItem = entity instanceof org.bukkit.entity.Item && (itemMode == 0 || itemMode == 1);
        if (!hideHealth && !hideItem) return;

        for (EntityData<?> data : packet.getEntityMetadata()) {
            if (hideHealth && data.getIndex() == healthIndex && data.getValue() instanceof Float) {
                Float health = hiddenHealth(healthMode);
                if (health == null) continue;
                @SuppressWarnings("unchecked")
                EntityData<Float> value = (EntityData<Float>) data;
                value.setValue(health);
                event.markForReEncode(true);
            } else if (hideItem && data.getValue() instanceof ItemStack stack) {
                @SuppressWarnings("unchecked")
                EntityData<ItemStack> value = (EntityData<ItemStack>) data;
                value.setValue(maskItem(stack, false));
                event.markForReEncode(true);
            }
        }
    }

    private void maskEquipment(PacketSendEvent event) {
        if (ConfigCache.PACKET_FLOW_INVENTORY_TYPE == -1) return;
        var packet = new WrapperPlayServerEntityEquipment(event);
        if (event.getPlayer() instanceof Player viewer && viewer.getEntityId() == packet.getEntityId()) return;

        List<Equipment> slots = packet.getEquipment();
        boolean changed = false;
        for (Equipment slot : slots) {
            ItemStack origin = slot.getItem();
            ItemStack masked = maskItem(origin, true);
            if (masked != origin) {
                slot.setItem(masked);
                changed = true;
            }
        }
        if (!changed) return;
        packet.setEquipment(slots);
        event.markForReEncode(true);
    }

    private void maskSuggestions(PacketSendEvent event) {
        int mode = ConfigCache.PACKET_FLOW_TAB_COMPLETE_TYPE;
        if (mode == -1 || event.getPlayer() == null) return;
        var packet = new WrapperPlayServerTabComplete(event);
        if (packet.getCommandRange().isPresent() && packet.getCommandRange().get().getEnd() > 1) return;

        var matches = new ArrayList<>(packet.getCommandMatches());
        if (ConfigCache.PACKET_FLOW_TAB_COMPLETE_HIDE_FLORIUM) {
            matches.removeIf(match -> FLORIUM_COMPLETE.contains(match.getText()));
        }
        if (mode == 0) {
            for (String name : ConfigCache.PACKET_FLOW_TAB_COMPLETE_LIST) {
                matches.add(new WrapperPlayServerTabComplete.CommandMatch(name));
            }
        } else if (mode == 1) {
            for (String name : FAKE_COMPLETE) {
                matches.add(new WrapperPlayServerTabComplete.CommandMatch(name + ":" + name));
            }
        }
        packet.setCommandMatches(matches);
        event.markForReEncode(true);
    }

    private static ItemStack maskItem(ItemStack origin, boolean hideDurability) {
        if (origin == null || origin.isEmpty()) {
            return origin;
        }

        ItemStack stack = origin.copy();
        stack.setComponent(ComponentTypes.CUSTOM_NAME, Component.empty());
        stack.setComponent(ComponentTypes.LORE, ItemLore.EMPTY);
        if (hideDurability && stack.getMaxDamage() > 0) {
            stack.setComponent(ComponentTypes.DAMAGE,
                    ThreadLocalRandom.current().nextInt(Math.max(1, stack.getMaxDamage() - 1)));
        }
        return stack;
    }

    private static Float hiddenHealth(int mode) {
        return switch (mode) {
            case 0 -> ConfigCache.PACKET_FLOW_HEALTH_VALUE;
            case 1 -> ThreadLocalRandom.current().nextFloat(0.1F, 20.0F);
            default -> null;
        };
    }

}
