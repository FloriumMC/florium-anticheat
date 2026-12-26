package dev.florium.anticheat.commands;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.impl.*;
import dev.florium.anticheat.commands.impl.crash.CrashCommand;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.logging.Level;

public final class Commands implements TabExecutor {
    private final Map<String, Command> commands = new LinkedHashMap<>();

    public Commands() {
        List<Command> entries = List.of(
                new AlertCommand(),
                new PunishCommand(),
                new ReloadCommand(),
                new MonitorCommand(),
                new DatasetCommand(),
                new TrainCommand(),
                new CrashCommand(),
                new ProfileCommand(),
                new TeamCommand(),
                new ManualCommand(),
                new NpcCommand(),
                new TopCommand(),
                new ClearBufferCommand(),
                new RestoreCommand(),
                new ManageCommand(),
                new ModelsCommand(),
                new SpecCommand()
        );
        for (Command command : entries) {
            String name = command.getName().toLowerCase(Locale.ROOT);
            if (commands.putIfAbsent(name, command) != null) {
                throw new IllegalStateException("Duplicate command " + name);
            }
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull org.bukkit.command.Command root,
                             @NotNull String label, @NotNull String[] args) {
        Command command = args.length == 0 ? null : commands.get(args[0].toLowerCase(Locale.ROOT));
        if (command == null) {
            showHelp(sender);
            return true;
        }
        if (command.onlyPlayerCanUse() && !(sender instanceof Player)) {
            sender.sendMessage(wrapColors(get("command.player-only")));
            return true;
        }
        if (!command.hasPermission(sender)) {
            sender.sendMessage(wrapColors(get("command.no-permission")));
            return true;
        }
        int count = args.length - 1;
        if (count < command.getMinArgs() || count > command.getMaxArgs()) {
            sender.sendMessage(wrapColors(format("command.usage", "usage", command.getUsage())));
            return true;
        }
        try {
            return command.onCommand(sender, Arrays.copyOfRange(args, 1, args.length));
        } catch (RuntimeException exception) {
            FloriumAC.getInstance().getLogger().log(Level.SEVERE,
                    "Unhandled error while executing /" + FloriumAC.command + " " + command.getName(), exception);
            sender.sendMessage(wrapColors(get("command.error")));
            return true;
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull org.bukkit.command.Command root,
                                      @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            return List.of();
        }
        String name = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            List<String> matches = new ArrayList<>();
            for (Command command : commands.values()) {
                if (command.availableTo(sender) && command.getName().startsWith(name)) {
                    matches.add(command.getName());
                }
            }
            return matches;
        }
        Command command = commands.get(name);
        if (command == null || !command.availableTo(sender)) {
            return List.of();
        }
        return command.onTabComplete(sender, Arrays.copyOfRange(args, 1, args.length));
    }

    private void showHelp(CommandSender sender) {
        sender.sendMessage(wrapColors(format("command.help-header", "name", FloriumAC.name)));
        sender.sendMessage("");
        for (Command command : commands.values()) {
            if (!command.availableTo(sender)) {
                continue;
            }
            Component message = wrapColors(format(
                    "command.help-entry",
                    "command", FloriumAC.command,
                    "subcommand", command.getName(),
                    "description", command.getDescription()));
            sender.sendMessage(message);
        }
    }
}
