package dev.florium.anticheat.checks.combat.crystal;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.player.PlayerProfile;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;

import java.util.ArrayList;

public class CrystalAuraCheck extends Check {
    public CrystalAuraCheck(PlayerProfile profile) {
        super(profile, "auto_crystal", Category.COMBAT, "Crystal (analysis)", "Automatically places and explodes end crystals");
    }

    ArrayList<Long> delays = new ArrayList<>();
    long last = -1;

    @Override
    public void event(Object event) {
        if (event instanceof PacketReceiveEvent recv) {
            if (recv.getPacketType() == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
                WrapperPlayClientPlayerBlockPlacement use = new WrapperPlayClientPlayerBlockPlacement(recv);
                Vector3i pos = use.getBlockPosition();
                Player plr = profile.getPlayer();
                World w = profile.getPlayer().getWorld();
                Block b = w.getBlockAt(pos.x, pos.y, pos.z);
                if (b.getType() == Material.OBSIDIAN || b.getType() == Material.BEDROCK) {
                    if (plr.getEquipment().getItem(use.getHand() == InteractionHand.MAIN_HAND ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND).getType() == Material.END_CRYSTAL) {
                        last = System.currentTimeMillis();
                    }
                }
            }
        } else if (event instanceof UseEntityEvent e) {
            if (e.isAttack() && SpigotConversionUtil.getEntityById(profile.getPlayer().getWorld(), e.getEntityId()) instanceof EnderCrystal) {
                long diff = System.currentTimeMillis() - last;
                delays.add(diff);
                if (delays.size() > 25) {
                    delays.removeFirst();
                }
                float tick = 0;
                for (long delay : delays) {
                    if (delay <= 51) {
                        tick += 1;
                    }
                }
                tick /= delays.size();
                if (tick > 0.5) {
                    alert("ideal placement prob=" + (Math.round(tick * 100.0)) + "%", 1);
                    delays.clear();
                }
            }
        }
    }

}
