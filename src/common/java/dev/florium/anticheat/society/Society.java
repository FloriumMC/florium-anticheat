package dev.florium.anticheat.society;

import dev.florium.anticheat.events.TickEvent;
import dev.florium.anticheat.events.UseEntityEvent;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAttemptPickupItemEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class Society {
    PlayerProfile profile;
    HashMap<UUID, ArrayList<SocietyRecord>> records = new HashMap<>();
    public Society(final PlayerProfile profile) {
        this.profile = profile;
    }

    private ArrayList<SocietyRecord> getRecords(Player player) {
        return getRecords(player.getUniqueId());
    }
    private ArrayList<SocietyRecord> getRecords(UUID uuid) {
        records.computeIfAbsent(uuid, k -> new ArrayList<>());
        ArrayList<SocietyRecord> list = records.get(uuid);
        return list;
    }
    private void shareRecord(SocietyRecord record, Player other) {
        if (Players.getProfile(other) instanceof PlayerProfile pr) {
            if (pr == null || pr.getSociety() == null) return;
            pr.getSociety().getRecords(profile.getPlayer().getUniqueId()).add(record);
        }
    }

    long lastAttack = 0;

    private void update() {
        StringBuilder debug = new StringBuilder();
        for (Map.Entry<UUID, ArrayList<SocietyRecord>> entry : records.entrySet()) {
            UUID possibleTeam = entry.getKey();
            ArrayList<SocietyRecord> records = entry.getValue();
            double score = 0;
            for (SocietyRecord record : records) {
                if (record.killedBy) score -= 15;
                if (record.sharedItems) score += 5;
                if (record.nearby) score += record.sneaking ? 0.1 : 0.5;
                if (record.attackBy) score -= 5;
            }
            score = Math.max(0, score);
            if (Bukkit.getPlayer(possibleTeam) instanceof Player team) {
                debug.append(team.getName()).append(": ").append(score).append(" | ");
            }
        }
        profile.getPlayer().sendActionBar(MessageUtils.wrapColors(debug.toString()));
    }

    public void event(Object event) {
        if (event instanceof TickEvent p) {
            if (p.tick % 5 == 0) {
                if (!profile.isOnline()) return;
                for (Entity ent : profile.getPlayer().getNearbyEntities(25, 25, 25)) {
                    if (ent instanceof Player player) {
                        if (player == profile.getPlayer()) continue;
//                        PlayerProfile playerProfile = Players.getProfile(player);
//                        Society playerSociety = playerProfile.getSociety();
                        SocietyRecord rec = new SocietyRecord(player.getUniqueId(), player.getName());
                        rec.nearby = true;
                        rec.sneaking = player.isSneaking();
                        getRecords(player).add(rec);
                    }
                }
                update();
            }
        } else if (event instanceof UseEntityEvent e) {
            if (e.isAttack() && e.getTarget() instanceof Player target && System.currentTimeMillis() - lastAttack > 400) {
                if (target == profile.getPlayer()) return;
                SocietyRecord rec = new SocietyRecord(target.getUniqueId(), target.getName());
                rec.nearby = true;
                rec.attackBy = true;
                getRecords(target).add(rec);
                shareRecord(rec, target);
                lastAttack = System.currentTimeMillis();
            }
        } else if (event instanceof PlayerAttemptPickupItemEvent p) {
            Item item = p.getItem();
            UUID owner = item.getOwner();
            if (owner == null || owner == profile.getPlayer().getUniqueId()) return; // свой же предмет
            if (item.getTicksLived() < 20 * 30) { // 30 сек, игрок может подобрать чужие ресурсы на ртп
                if (Bukkit.getPlayer(owner) instanceof Player pl) {
                    SocietyRecord rec = new SocietyRecord(owner, pl.getName());
                    rec.sharedItems = true;
                    getRecords(owner).add(rec);
                    shareRecord(rec, pl);

                }
            }
        } else if (event instanceof PlayerDeathEvent e) {
            if (e.getPlayer().getKiller() instanceof Player pl) {
                SocietyRecord rec = new SocietyRecord(pl.getUniqueId(), pl.getName());
                rec.killedBy = true;
                getRecords(e.getPlayer().getKiller()).add(rec);
                shareRecord(rec, e.getPlayer());
            }
        }
    }
}
