package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.impl.TopFlagsGui;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class TopCommand extends Command {
    public TopCommand() {
        super("top");
    }

    @Override
    public String getDescription() {
        return "Shows the top players by accumulated ML buffer";
    }

    @Override
    public int getMinArgs() {
        return 0;
    }

    @Override
    public int getMaxArgs() {
        return 0;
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
        if (sender instanceof Player plr) {
            plr.openInventory(new TopFlagsGui(plr).getInventory());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return List.of();
    }
}
