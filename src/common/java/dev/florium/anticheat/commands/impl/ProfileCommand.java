package dev.florium.anticheat.commands.impl;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.impl.PassiveProfileGui;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public class ProfileCommand extends Command {
    public ProfileCommand() {
        super("profile");
    }

    @Override
    public String getDescription() {
        return "Shows the profile of player";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return 1;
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
        if (sender instanceof Player player) {
            PassiveProfileGui.openProfile(player, args[0]);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return null;
        return ImmutableList.of(); // return empty list
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName() + " <player>";
    }
}
