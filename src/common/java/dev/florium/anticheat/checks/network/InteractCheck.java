package dev.florium.anticheat.checks.network;

import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.geometry.MathUtil;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.rotation.Rotation;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.RayTraceResult;

public class InteractCheck extends Check {
    public InteractCheck(PlayerProfile profile) {
        super(profile, "interact", Category.NETWORK, "Network (interact)", "Invalid interactions check");
    }

    boolean waitingSwing = false;
    EquipmentSlot waitingHand = null;

    @Override
    public void event(Object event) {
        if (event instanceof PlayerInteractEvent interact) {
            // Nearby interactions also reach this profile for world tracking.
            // Only validate the actor's own line of sight and inventory.
            if (!interact.getPlayer().getUniqueId().equals(profile.getPlayer().getUniqueId())) {
                return;
            }
            if (interact.useInteractedBlock() == Event.Result.ALLOW && interact.getAction() == Action.RIGHT_CLICK_BLOCK) {
                // A block item uses the clicked face as the placement target. The
                // raytrace can hit the block being placed against (or a neighbor)
                // and must not cancel a valid placement before BlockPlaceEvent.
                if (interact.getItem() != null && interact.getItem().getType().isBlock()) return;
                Location point = interact.getClickedBlock().getLocation();
                World w = point.getWorld();
                Location eye = profile.getPlayer().getEyeLocation();
                Rotation toBlock = MathUtil.calculate(eye.toVector().subtract(interact.getInteractionPoint().toVector()));
                RayTraceResult rs = w.rayTraceBlocks(eye, MathUtil.toVec(toBlock.yaw(), toBlock.pitch()), eye.distance(point) + 0.1);
                if (rs != null && rs.getHitBlock() != interact.getClickedBlock()) {
                    interact.setCancelled(true);
                    profile.getPlayer().closeInventory();
                }
            }
        }
    }

    private boolean handEquals(InteractionHand hand, EquipmentSlot slot) {
        int id1 = hand == InteractionHand.MAIN_HAND ? 0 : 1;
        int id2 = slot == EquipmentSlot.HAND ? 0 : 1;
        return id1 == id2;
    }

}
