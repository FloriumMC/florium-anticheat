package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAnimation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.player.PlayerProfile;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

public class FastBreakCheck extends Check {
    private static final boolean SUPPORTS_BREAK_SPEED = supportsBreakSpeed();

    private static boolean supportsBreakSpeed() {
        try {
            return Block.class.getMethod("getBreakSpeed", Player.class).getReturnType() == float.class;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }
    public FastBreakCheck(PlayerProfile profile) {
        super(profile, "fast_break", Category.NETWORK, "Network (fast break)", "Break blocks too fast");
    }

    long start = -1;
    int swings = 0;
    float breakSpeed = 0;
    private Vector3i deniedBreak;
    private java.util.UUID deniedWorld;
    private long deniedUntil;

    @Override
    public void event(Object event) {
        if (event instanceof org.bukkit.event.block.BlockBreakEvent broken) {
            Block block = broken.getBlock();
            if (deniedBreak != null && System.currentTimeMillis() <= deniedUntil
                    && block.getWorld().getUID().equals(deniedWorld)
                    && block.getX() == deniedBreak.x && block.getY() == deniedBreak.y
                    && block.getZ() == deniedBreak.z) {
                broken.setCancelled(true);
                deniedBreak = null;
            }
        } else if (event instanceof PacketReceiveEvent e) {
            // Forks may expose a different API regardless of their version string.
            if (!SUPPORTS_BREAK_SPEED) return;
            if (e.getPacketType() == PacketType.Play.Client.PLAYER_DIGGING) {
                WrapperPlayClientPlayerDigging packet = new WrapperPlayClientPlayerDigging(e);
                if (packet.getAction() == DiggingAction.START_DIGGING) {
                    deniedBreak = null;
                    Vector3i pos = packet.getBlockPosition();
                    World w = profile.getPlayer().getWorld();
                    Block block = w.getBlockAt(pos.x, pos.y, pos.z);
                    breakSpeed = block.getBreakSpeed(profile.getPlayer());
                    start = System.currentTimeMillis();
                    swings = 0;
                } else if (packet.getAction() == DiggingAction.FINISHED_DIGGING) {
                    deniedBreak = null;
                    float f = swings * breakSpeed;
                    if (f < 1) {
                        deniedBreak = packet.getBlockPosition();
                        deniedWorld = profile.getPlayer().getWorld().getUID();
                        deniedUntil = System.currentTimeMillis() + 1000;
                        double p = Math.round(Math.clamp(1.0 - f, 0, 1) * 100.0);
                        if (p > 70) {
                            e.setCancelled(true);
                            alert("p=" + p + "%", 1, false);
                        }
                    }
                }
            } else if (e.getPacketType() == PacketType.Play.Client.ANIMATION) {
                WrapperPlayClientAnimation packet = new WrapperPlayClientAnimation(e);
                if (packet.getHand() == InteractionHand.MAIN_HAND) {
                    swings++;
                }
            }
        }
    }

}
