package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.get;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public class NpcCommand extends Command {
    public NpcCommand() {
        super("npc");
    }

    @Override
    public String getDescription() {
        return "Spawns npc for player";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return 2;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return true;
    }

    @Override
    public String getPermission() {
        return FloriumAC.permissionStaff;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        Player target = Bukkit.getPlayer(args[0]);
        if (target == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        int ticks = 120;
        if (args.length > 1) {
            try {
                ticks = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                sender.sendMessage(wrapColors(get("command.usage")
                        .replace("%usage%", "/florium npc <player> [ticks]")));
            }
        }
        if (Players.getProfile(target) instanceof PlayerProfile p) {
            p.pendingBot = true;
            p.botTicks = ticks;
            sender.sendMessage(wrapColors(get("npc-spawned")
                    .replace("%player%", target.getName())
                    .replace("%tick%", String.valueOf(ticks))));
        }

        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return null;
        return ImmutableList.of(); // return empty list
    }
}
