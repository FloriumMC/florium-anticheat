package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.services.AnimatedPunishService.Reason;
import dev.florium.anticheat.services.AnimatedPunishService;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public final class PunishCommand extends Command {

    public PunishCommand() {
        super("punish");
    }

    @Override
    public String getDescription() {
        return "Punish a player";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName() + " <player> [animation] [--animonly]";
    }

    @Override
    public int getMinArgs() {
        return 1;
    }

    @Override
    public int getMaxArgs() {
        return 3;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        PlayerProfile playerProfile = Players.getProfileByName(args[0]);
        if (playerProfile == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }
        playerProfile.setPendingPunishCheck(null);
        boolean animationOnly = args.length == 3 && args[2].equalsIgnoreCase("--animonly");
        Reason reason = animationOnly ? null : new Reason("Manual punishment", "Punished by " + sender.getName());
        AnimatedPunishService.punish(playerProfile, reason, args.length > 1 ? args[1] : null);
        sender.sendMessage(wrapColors(format("punish.success", "player",
                playerProfile.getPlayer().getName())));
        return true;
    }

    final static ArrayList<String> animatorsCache = new ArrayList<>();
    static {
        animatorsCache.addAll(AnimatedPunishService.ANIMATORS.stream().map(a -> a.get().name()).toList());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return null;
        if (args.length == 2) {
            return animatorsCache;
        }
        if (args.length == 3) {
            return List.of("--animonly");
        }
        return ImmutableList.of(); // return empty list
    }
}
