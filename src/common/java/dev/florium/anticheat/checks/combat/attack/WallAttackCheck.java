package dev.florium.anticheat.checks.combat.attack;

import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.services.RecentBlockPlacements;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.util.BoundingBox;

public class WallAttackCheck extends Check {
    public WallAttackCheck(PlayerProfile profile) {
        super(profile, "attack_walls", Category.COMBAT, "Attack (wall)", "Attack through walls");
        vlLimit = 100;
    }
    BoundingBox lastUsed = null;
    @Override
    public void event(Object event) {
        if (event instanceof PlayerInteractEvent e) {
            if (e.getClickedBlock() != null) {
                if (e.getClickedBlock().getBlockData() instanceof Openable) { // чек на люк
                    lastUsed = e.getClickedBlock().getBoundingBox();
                }
            }
        } else if (event instanceof UseEntityEvent e) {
            if (e.isAttack() && !e.isCancelled()) {
                if (e.getTarget() instanceof LivingEntity ent) {
                    Location eye = profile.getPlayer().getEyeLocation();

                    // типа компенс люков и всего такого
                    if (lastUsed != null
                            && lastUsed.rayTrace(eye.toVector(), eye.getDirection(), 6f) != null) {
                        return;
                    }

                    lastUsed = null;
                    Block obstruction = ent.getWorld().equals(profile.getPlayer().getWorld())
                                    ? WallAttackTrace.obstruction(eye, ent.getBoundingBox(),
                                            block -> RecentBlockPlacements.canObstruct(profile, e.getSyncSnapshot(), block))
                                    : null;
                    if (obstruction != null) {
                        alert("tried to attack through " + obstruction.getType() + " (compensate dynamic=" + (lastUsed != null) + ")", 1);
                        e.setCancelled(true);
                        return;
                    }
                }
            }
        }
    }
}
