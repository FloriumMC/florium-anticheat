package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.gui.impl.PassiveProfileGui;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class ManualCommand extends Command {

    public ManualCommand() {
        super("manual");
    }

    @Override
    public String getDescription() {
        return "Open the manual dataset review queue";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command
                + " manual [page|all|<player>|player <name>|delete-server <server> [confirm]]";
    }

    @Override
    public String getPermission() {
        return "florium.manual";
    }

    @Override
    public int getMinArgs() {
        return 0;
    }

    @Override
    public int getMaxArgs() {
        return 3;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return true;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            String[] args
    ) {
        if (!(sender instanceof Player player)) {
            return true;
        }
        if (args.length == 2 && "player".equalsIgnoreCase(args[0])) {
            PassiveProfileGui.openManual(player, args[1]);
            return true;
        }
        if (args.length > 0 && "delete-server".equalsIgnoreCase(args[0])) {
            if (args.length < 2) {
                player.sendMessage(MessageUtils.wrapColors(Translation.format(
                        "manual.delete-server-usage",
                        "command", FloriumAC.command)));
                return true;
            }
            boolean confirm = args.length >= 3
                    && "confirm".equalsIgnoreCase(args[2]);
            ManualReviewService.get().removeServerDatasets(
                    player, args[1], confirm);
            return true;
        }
        boolean remote = args.length > 0 && "all".equalsIgnoreCase(args[0]);
        int pageArgument = remote ? 1 : 0;
        int page = 0;
        if (args.length > pageArgument) {
            try {
                page = Integer.parseInt(args[pageArgument]) - 1;
            } catch (NumberFormatException exception) {
                if (!remote && args.length == 1) {
                    PassiveProfileGui.openManual(player, args[0]);
                } else {
                    player.sendMessage(MessageUtils.wrapColors(Translation.get("manual.invalid-page")));
                }
                return true;
            }
            if (page < 0) {
                player.sendMessage(MessageUtils.wrapColors(
                        Translation.get("manual.invalid-page")));
                return true;
            }
        }
        if (remote) {
            ManualReviewService.get().openRemoteRoot(player);
        } else {
            ManualReviewService.get().openQueue(player, page);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            String[] args
    ) {
        if (args.length == 1) {
            return List.of("all", "player", "delete-server", "1");
        }
        if (args.length == 3
                && "delete-server".equalsIgnoreCase(args[0])) {
            return List.of("confirm");
        }
        return List.of();
    }
}
