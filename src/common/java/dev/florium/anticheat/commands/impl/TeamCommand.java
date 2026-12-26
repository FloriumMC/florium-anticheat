package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.impl.TeamGui;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class TeamCommand extends Command {
    public TeamCommand() { super("team"); }

    @Override public String getDescription() { return Translation.get("team.description"); }
    @Override public String getUsage() { return "/" + FloriumAC.command + " team <player>"; }
    @Override public String getPermission() { return FloriumAC.permissionStaff; }
    @Override public int getMinArgs() { return 1; }
    @Override public int getMaxArgs() { return 1; }
    @Override public boolean onlyPlayerCanUse() { return true; }

    @Override public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        if (sender instanceof Player viewer) TeamGui.open(viewer, args[0]);
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (!(sender instanceof Player viewer) || args.length != 1) return List.of();
        return Bukkit.getOnlinePlayers().stream().filter(p -> viewer.canSee(p) && Society.participating(p))
                .map(Player::getName).filter(name -> name.regionMatches(true, 0, args[0], 0, args[0].length()))
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }
}
