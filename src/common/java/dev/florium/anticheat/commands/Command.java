package dev.florium.anticheat.commands;

import dev.florium.anticheat.FloriumAC;
import lombok.Getter;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

@Getter
public abstract class Command {

    protected final String name;

    protected Command(String name) {
        this.name = name;
    }

    public abstract String getDescription();

    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName();
    }

    public String getPermission() {
        return FloriumAC.permission;
    }

    public boolean hasPermission(CommandSender sender) {
        String permission = getPermission();
        return permission == null || permission.isEmpty() || sender.hasPermission(permission);
    }

    public final boolean availableTo(CommandSender sender) {
        return (!onlyPlayerCanUse() || sender instanceof Player) && hasPermission(sender);
    }

    public abstract int getMinArgs();

    public abstract int getMaxArgs();

    public abstract boolean onlyPlayerCanUse();

    public abstract boolean onCommand(@NotNull CommandSender sender, String[] args);

    public abstract List<String> onTabComplete(CommandSender sender, String[] args);
}
