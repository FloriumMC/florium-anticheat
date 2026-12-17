package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.neural.NeuralCheck;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.Players;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

public final class ClearBufferCommand extends Command {
    public ClearBufferCommand() {
        super("clearbuffer");
    }

    @Override
    public String getDescription() {
        return "Clears a player's current ML buffers";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " clearbuffer <player>";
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
        return false;
    }

    @Override
    public String getPermission() {
        return FloriumAC.permission;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        var profile = Players.getProfileByName(args[0]);
        if (profile == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        for (var check : profile.getChecks()) {
            if (check instanceof NeuralCheck neural) {
                neural.clearBuffer();
            }
        }
        sender.sendMessage(wrapColors("%prefix% &aML buffers cleared for " + profile.getPlayer().getName() + "."));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length != 1) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
