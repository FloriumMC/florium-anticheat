package dev.florium.anticheat.commands.impl;

import dev.florium.anticheat.FloriumAC;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

final class SaasCommandSupport {

    private SaasCommandSupport() {
    }

    static void send(CommandSender sender, String message) {
        JavaPlugin plugin = FloriumAC.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        PlatformScheduler.runForSender(
                plugin, sender,
                () -> sender.sendMessage(MessageUtils.wrapColors(message)));
    }

    static void sendFailure(CommandSender sender, Throwable failure) {
        send(sender, Translation.format("saas.error", "error",
                SaasClient.readableMessage(failure)));
    }
}
