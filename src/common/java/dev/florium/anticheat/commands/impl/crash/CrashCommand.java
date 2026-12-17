package dev.florium.anticheat.commands.impl.crash;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.commands.arguments.ArgumentParseException;
import dev.florium.anticheat.commands.arguments.ParsedArguments;
import dev.florium.anticheat.commands.impl.crash.impl.*;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import dev.florium.anticheat.platform.PlatformScheduler;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;
import static dev.florium.anticheat.utils.config.Translation.format;
import static dev.florium.anticheat.utils.config.Translation.get;

public final class CrashCommand extends Command {

    private final Map<String, ICrash> crashers = new LinkedHashMap<>();

    public CrashCommand() {
        super("crash");
        register(new FakeSizeCrash());
        register(new FallingCrash());
        register(new BoatCrash());
        register(new RamCrash());
        if (dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
            register(new FuntimeCrash());
            register(new TotemCrash());
            register(new LoadingCrash());
            register(new ParticleCrash());
        }
        register(new VelocityCrash());
    }

    @Override
    public String getDescription() {
        return "Crash";
    }

    @Override
    public String getUsage() {
        return "/" + FloriumAC.command + " " + getName() + " <player> <type> [arguments...]";
    }

    @Override
    public int getMinArgs() {
        return 2;
    }

    @Override
    public int getMaxArgs() {
        return 999;
    }

    @Override
    public boolean onlyPlayerCanUse() {
        return false;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, String[] args) {
        Player player = Bukkit.getPlayerExact(args[0]);
        if (player == null) {
            sender.sendMessage(wrapColors(get("common.player-not-found")));
            return true;
        }

        ICrash crash = crashers.get(args[1].toLowerCase(Locale.ROOT));
        if (crash == null) {
            sender.sendMessage(wrapColors(format(
                    "crash-settings.type-not-found", "type", args[1])));
            sender.sendMessage(wrapColors(format("crash-settings.available-types",
                    "types", String.join(", ", crashers.keySet()))));
            return true;
        }

        ParsedArguments parsed;
        try {
            parsed = crash.arguments().parse(Arrays.copyOfRange(args, 2, args.length));
        } catch (ArgumentParseException exception) {
            sender.sendMessage(wrapColors(format(
                    "crash-settings.argument-error", "error", exception.getMessage())));
            sender.sendMessage(wrapColors(format(
                    "command.usage", "usage", usageFor(crash))));
            return true;
        }

        try {
            PlatformScheduler.runEntity(
                    FloriumAC.getInstance(), player,
                    () -> crash.process(player, parsed));
        } catch (RuntimeException exception) {
            FloriumAC.getInstance().getLogger().log(
                    Level.SEVERE,
                    "Failed to execute crash type " + crash.name() + " for " + player.getName(),
                    exception
            );
            sender.sendMessage(wrapColors(get("crash-settings.error")));
            return true;
        }

        sender.sendMessage(wrapColors(format("crash",
                "crash", crash.name(), "player", player.getName())));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return filter(
                    Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(),
                    args[0]
            );
        }
        if (args.length == 2) {
            return filter(crashers.keySet().stream().toList(), args[1]);
        }
        if (args.length >= 3) {
            ICrash crash = crashers.get(args[1].toLowerCase(Locale.ROOT));
            if (crash != null) {
                return crash.arguments().complete(Arrays.copyOfRange(args, 2, args.length));
            }
        }
        return List.of();
    }

    private void register(ICrash crash) {
        String name = crash.name().toLowerCase(Locale.ROOT);
        if (crashers.putIfAbsent(name, crash) != null) {
            throw new IllegalStateException("Duplicate crash type: " + name);
        }
    }

    private String usageFor(ICrash crash) {
        return "/" + FloriumAC.command + " " + getName() + " <player> " + crash.name()
                + crash.arguments().usageSuffix();
    }

    private static List<String> filter(List<String> values, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }
}
