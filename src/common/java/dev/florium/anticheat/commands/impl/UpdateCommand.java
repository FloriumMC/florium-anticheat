package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.api.UpdateController;
import dev.florium.anticheat.checks.Check;
import dev.florium.anticheat.commands.Command;
import dev.florium.anticheat.utils.MessageUtils;
import org.bukkit.command.CommandSender;

import java.util.List;

public final class UpdateCommand extends Command {
    private final boolean install;

    public UpdateCommand(boolean install) {
        super(install ? "update" : "checkupdate");
        this.install = install;
    }

    @Override
    public String getDescription() {
        return install ? "Download and activate the latest core" : "Check for a core update";
    }
    @Override
    public String getPermission() { return "florium.admin"; }
    @Override
    public int getMinArgs() { return 0; }
    @Override
    public int getMaxArgs() { return 0; }
    @Override
    public boolean onlyPlayerCanUse() { return false; }

    @Override
    public boolean onCommand(CommandSender sender, String[] args) {
        if (FloriumAC.getInstance() instanceof UpdateController updater) {
            updater.requestUpdate(sender, install);
        } else {
            sender.sendMessage(MessageUtils.wrapColors(
                    "%prefix% &cОбновление ядра доступно только при использовании загрузчика FloriumAC."));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, String[] args) {
        return List.of();
    }
}
