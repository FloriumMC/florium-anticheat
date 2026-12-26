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
import dev.florium.anticheat.config.ConfigCache;
import org.bukkit.Bukkit;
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
        String target = args[0];
        boolean animationOnly = args.length > 1 && "--animonly".equalsIgnoreCase(args[args.length - 1]);
        int count = args.length - (animationOnly ? 1 : 0);
        if (!validTarget(target) || count > 2 || count == 2 && animatorsCache.stream().noneMatch(args[1]::equalsIgnoreCase)) {
            sender.sendMessage(wrapColors(format("command.usage", "usage", getUsage())));
            return true;
        }

        var online = Bukkit.getPlayerExact(target);
        PlayerProfile profile = online == null ? Players.getProfileByName(target) : Players.getProfile(online);
        if (online == null && animationOnly) {
            sender.sendMessage(wrapColors("&eДля анимации игрок должен быть онлайн."));
            return true;
        }
        if (!animationOnly && ((profile != null && profile.isPunishmentExempt())
                || (online != null && online.hasPermission("florium.admin"))
                || Bukkit.getOperators().stream().anyMatch(op -> target.equalsIgnoreCase(op.getName())))) {
            sender.sendMessage(wrapColors("&cИгрок освобождён от наказаний."));
            return true;
        }
        if (!animationOnly && ConfigCache.BAN_COMMAND.isBlank()) {
            sender.sendMessage(wrapColors("&cВ config.yml не задан banCommand."));
            return true;
        }

        Reason reason = animationOnly ? null : new Reason("Manual punishment", "Punished by " + sender.getName());
        if (online == null) {
            AnimatedPunishService.punishByName(target, reason, profile);
            sender.sendMessage(wrapColors("&eИгрок офлайн. Команда наказания поставлена в очередь для &f" + target));
        } else if (profile == null) {
            sender.sendMessage(wrapColors(get("common.profile-not-initialized")));
        } else if (!AnimatedPunishService.punish(profile, reason, count == 2 ? args[1] : null)) {
            sender.sendMessage(wrapColors("&eАнимация уже запущена."));
        } else {
            sender.sendMessage(wrapColors(animationOnly ? "&aАнимация запущена."
                    : format("punish.success", "player", online.getName())));
        }
        return true;
    }

    static boolean validTarget(String name) {
        return name.matches("[a-zA-Z0-9_.-]{1,32}") && !name.startsWith("-") && !name.matches("[.]+");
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
