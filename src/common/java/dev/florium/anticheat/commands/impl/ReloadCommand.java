package dev.florium.anticheat.commands.impl;

import static dev.florium.anticheat.utils.MessageUtils.wrapColors;

import com.google.common.collect.ImmutableList;
import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.config.ConfigUpdater;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class ReloadCommand extends Command {
    public ReloadCommand() {
        super("reload");
    }

    @Override
    public String getDescription() {
        return "Reload config";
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
        FloriumAC.getInstance().reloadConfig();
        ConfigUpdater.update(FloriumAC.getInstance());
        ConfigUpdater.update(
                FloriumAC.getInstance(), "messages.yml", "messages-version");
        ConfigCache.loadConfig();
        dev.florium.anticheat.society.SocietyAreas.reload(FloriumAC.getInstance());
        Translation.loadConfig();
        SaasClient.stop();
        SaasClient.start(FloriumAC.getInstance());
        Checks.init();
        sender.sendMessage(wrapColors(Translation.get("config-reload")));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return ImmutableList.of();
    }
}
