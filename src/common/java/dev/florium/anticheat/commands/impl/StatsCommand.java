package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class StatsCommand extends Command {
    public StatsCommand() {
        super("stats");
    }

    @Override
    public String getDescription() {
        return "Show statistics";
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
        return false;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        var banned = List.copyOf(FloriumAC.bannedPerMinuteList).stream().mapToInt(Integer::intValue).summaryStatistics();
        var blocked = List.copyOf(FloriumAC.blockedPerMinuteList).stream().mapToInt(Integer::intValue).summaryStatistics();
        sender.sendMessage(wrapColors(format("stats.header", "name", FloriumAC.name)));
        sender.sendMessage(wrapColors(format(
                "stats.banned", "count", String.valueOf(banned.getSum()))));
        sender.sendMessage(wrapColors(format("stats.average-bans", "count",
                String.valueOf((int) banned.getAverage()))));
        sender.sendMessage(wrapColors(format(
                "stats.blocked", "count", String.valueOf(blocked.getSum()))));
        sender.sendMessage(wrapColors(format("stats.average-blocked", "count",
                String.valueOf((int) blocked.getAverage()))));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return ImmutableList.of();
    }
}
