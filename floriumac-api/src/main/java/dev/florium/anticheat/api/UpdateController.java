package dev.florium.anticheat.api;

import org.bukkit.command.CommandSender;

/** Parent-owned contract: an update must outlive the core being replaced. */
public interface UpdateController {
    void requestUpdate(CommandSender sender, boolean install);
}
