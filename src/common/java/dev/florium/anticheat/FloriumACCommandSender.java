package dev.florium.anticheat;

import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;

public final class FloriumACCommandSender implements CommandSender {

    private final CommandSender delegate;
    private final String name;

    public FloriumACCommandSender(
            CommandSender delegate,
            String name
    ) {
        this.delegate = delegate;
        this.name = name;
    }

    @Override
    public @NotNull String getName() {
        return name;
    }

    @Override
    public @NotNull Spigot spigot() {
        return delegate.spigot();
    }

    @Override
    public @NotNull Component name() {
        return Component.text(getName());
    }

    @Override
    public @NotNull Server getServer() {
        return delegate.getServer();
    }

    @Override
    public void sendMessage(@NotNull String message) {
        delegate.sendMessage(message);
    }

    @Override
    public void sendMessage(
            @NotNull String... messages
    ) {
        delegate.sendMessage(messages);
    }

    @Override
    public void sendMessage(
            @Nullable UUID sender,
            @NotNull String message
    ) {
        delegate.sendMessage(sender, message);
    }

    @Override
    public void sendMessage(
            @Nullable UUID sender,
            @NotNull String... messages
    ) {
        delegate.sendMessage(sender, messages);
    }

    @Override
    public void sendMessage(@NotNull Component message) {
        delegate.sendMessage(message);
    }

    @Override
    public boolean isPermissionSet(
            @NotNull String name
    ) {
        return delegate.isPermissionSet(name);
    }

    @Override
    public boolean isPermissionSet(
            @NotNull Permission permission
    ) {
        return delegate.isPermissionSet(permission);
    }

    @Override
    public boolean hasPermission(
            @NotNull String name
    ) {
        return delegate.hasPermission(name);
    }

    @Override
    public boolean hasPermission(
            @NotNull Permission permission
    ) {
        return delegate.hasPermission(permission);
    }

    @Override
    public @NotNull PermissionAttachment addAttachment(
            @NotNull Plugin plugin,
            @NotNull String name,
            boolean value
    ) {
        return delegate.addAttachment(plugin, name, value);
    }

    @Override
    public @NotNull PermissionAttachment addAttachment(
            @NotNull Plugin plugin
    ) {
        return delegate.addAttachment(plugin);
    }

    @Override
    public @Nullable PermissionAttachment addAttachment(
            @NotNull Plugin plugin,
            @NotNull String name,
            boolean value,
            int ticks
    ) {
        return delegate.addAttachment(
                plugin,
                name,
                value,
                ticks
        );
    }

    @Override
    public @Nullable PermissionAttachment addAttachment(
            @NotNull Plugin plugin,
            int ticks
    ) {
        return delegate.addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(
            @NotNull PermissionAttachment attachment
    ) {
        delegate.removeAttachment(attachment);
    }

    @Override
    public void recalculatePermissions() {
        delegate.recalculatePermissions();
    }

    @Override
    public @NotNull Set<PermissionAttachmentInfo>
    getEffectivePermissions() {
        return delegate.getEffectivePermissions();
    }

    @Override
    public boolean isOp() {
        return delegate.isOp();
    }

    @Override
    public void setOp(boolean value) {
        delegate.setOp(value);
    }
}
