package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public class SpecCommand extends Command {
    public SpecCommand() {
        super("spec");
    }

    @Override
    public String getDescription() {
        return "Spectate to player";
    }

    @Override
    public int getMinArgs() {
        return 0;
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
    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName() + " <player>";
    }

    @Override
    public String getPermission() {
        return FloriumAC.permissionStaff;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        if (sender instanceof Player player) {
            PlayerProfile moder = Players.getProfile(player);
            if (moder == null) {
                player.sendMessage(wrapColors(get("command.error")));
                return true;
            }
            if (args.length == 0) {
                if (moder.isSpectating()) {
                    moder.stopSpec();
                    player.sendMessage(wrapColors(format("spec.stop")));
                } else {
                    player.sendMessage(wrapColors(format("command.usage", "usage", getUsage())));
                }
                return true;
            }
            PlayerProfile target = Players.getProfileByName(args[0]);
            if (target == null || !target.isOnline() || target.isSpectating()) {
                sender.sendMessage(wrapColors(get("common.player-not-found")));
                return true;
            }
            if (moder == target) {
                sender.sendMessage(wrapColors(get("spec.self-spec")));
                return true;
            }
            if (moder.isSpectating()) {
                moder.stopSpec();
            }
            moder.startSpec(target);
            player.sendMessage(wrapColors(format("spec.start",
                    "player", target.getPlayer().getName())
            ));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return null;
    }
}
