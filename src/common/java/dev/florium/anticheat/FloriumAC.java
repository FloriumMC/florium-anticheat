package dev.florium.anticheat;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import dev.florium.anticheat.api.Bootstraper;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.commands.Commands;
import dev.florium.anticheat.commands.impl.TrainCommand;
import dev.florium.anticheat.compat.grimac.GrimCompat;
import dev.florium.anticheat.compat.viaversion.ViaVersionCompat;
import dev.florium.anticheat.config.ConfigCache;
import dev.florium.anticheat.config.ConfigUpdater;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.listeners.*;
import dev.florium.anticheat.manual.ManualReviewService;
import dev.florium.anticheat.network.EntityCache;
import dev.florium.anticheat.platform.AsyncScheduler;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.platform.Ticks;
import dev.florium.anticheat.player.PlayerProfile;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.player.RecentHistory;
import dev.florium.anticheat.saas.SaasClient;
import dev.florium.anticheat.services.AnimatedPunishService;
import dev.florium.anticheat.services.ProxyAlertService;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.utils.MessageUtils;
import dev.florium.anticheat.utils.config.Translation;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import dev.florium.anticheat.network.PlayerChannels;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

public class FloriumAC implements Bootstraper {

    public static final String
            command = "floriumac",
            name = "FloriumAC",
            permissionHead = "florium.",
            permission = permissionHead + "admin",
            permissionStaff = permissionHead + "personal",
            version = "2.0";
    public static final AtomicInteger bannedPerMinuteCount = new AtomicInteger();
    public static final List<Integer> bannedPerMinuteList =
            Collections.synchronizedList(new RecentHistory<>(60));
    public static final AtomicInteger blockedPerMinuteCount = new AtomicInteger();
    public static final List<Integer> blockedPerMinuteList =
            Collections.synchronizedList(new RecentHistory<>(60));
    private static JavaPlugin instance;
    private static FloriumAC current;
    private boolean packetEventsLoaded;
    private boolean shuttingDown;
    private PacketListenerCommon packetListener;

    private ProxyAlertService proxyAlert = new ProxyAlertService();

    @Override
    public void loaded(JavaPlugin plugin) {
        plugin.getLogger().info("Compatibility adapter: "
                + dev.florium.anticheat.compat.common.ServerCompatibility.get().name());
        if (!dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
            plugin.getLogger().warning("Your server using legacy version 1.16.5. Please, update to 1.21.11+");
        }
        instance = plugin;
        current = this;
        try {
            PacketEventScheduler.start();
            dev.florium.anticheat.network.packets.PacketEventsLifecycle.start();
            PacketEvents.setAPI(SpigotPacketEventsBuilder.build(plugin));
            PacketEvents.getAPI().getSettings().checkForUpdates(false);
            PacketEvents.getAPI().getSettings().reEncodeByDefault(false).fullStackTrace(true);
            PacketEvents.getAPI().getSettings().timeStampMode(
                    com.github.retrooper.packetevents.util.TimeStampMode.NANO);
            packetEventsLoaded = true;
            PacketEvents.getAPI().load();
            registerPacketListener();
        } catch (Throwable throwable) {
            cleanup("PacketEvents listeners", this::unregisterPacketListener);
            terminatePacketEvents();
            instance = null;
            current = null;
            throw throwable;
        }
    }

    @Override
    public void enabled(JavaPlugin plugin) {
        instance = plugin;
        dev.florium.anticheat.api.discord.DiscordWebhook.start();
        GrimCompat.check();
        ViaVersionCompat.check();
        if (!new java.io.File(plugin.getDataFolder(), "saas.yml").exists()) {
            plugin.saveResource("saas.yml", false);
        }
        PacketEvents.getAPI().init();
        restoreOnlinePacketUsers();
        dev.florium.anticheat.network.NetworkDiagnostics.start(plugin);
        AsyncScheduler.init();
        resetRuntimeStatistics();
        ConfigUpdater.update(plugin);
        Checks.init();
        Society.start(plugin);
        Ticks.init();
        ConfigUpdater.update(plugin, "messages.yml", "messages-version");
        ConfigCache.loadConfig();
        Translation.loadConfig();
        SaasClient.start(plugin);
        dev.florium.anticheat.neural.PassiveProfileArchive.start(plugin);
        ManualReviewService.initialize(plugin);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, "BungeeCord");
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, "BungeeCord", proxyAlert);

        MessageUtils.log("Booting listeners", NamedTextColor.GREEN);
        loadListeners();
        MessageUtils.log("Booting timers", NamedTextColor.GREEN);
        punishTimer();
        dev.florium.anticheat.services.PlayerSyncService.start(plugin);
        MessageUtils.log("Registering commands", NamedTextColor.GREEN);
        PluginCommand pCommand = plugin.getCommand(command);
        if (pCommand != null) {
            Commands handler = new Commands();
            pCommand.setExecutor(handler);
            pCommand.setTabCompleter(handler);
        }

        var alreadyOnline = List.copyOf(Bukkit.getOnlinePlayers());
        for (Player player : alreadyOnline) {
            PlatformScheduler.runEntity(instance, player, () -> Players.init(player));
        }
        dev.florium.anticheat.services.PlayerSyncService.restoreOnlineViews(plugin, alreadyOnline);
        MessageUtils.log("FloriumAC Loaded and initialized.", NamedTextColor.GREEN);
    }

    private void resetRuntimeStatistics() {
        bannedPerMinuteCount.set(0);
        blockedPerMinuteCount.set(0);
        bannedPerMinuteList.clear();
        blockedPerMinuteList.clear();
    }

    private void punishTimer() {
        AnimatedPunishService.init();

        PlatformScheduler.repeatAsync(instance, () -> {
            float r = ConfigCache.VL_RESET;
            bannedPerMinuteList.add(bannedPerMinuteCount.getAndSet(0));
            blockedPerMinuteList.add(blockedPerMinuteCount.getAndSet(0));
            for (PlayerProfile profile : Players.all()) {
                profile.fade(r);
                profile.setFlagCount(0);
            }
        }, 20L, 1200L);
    }

    private void loadListeners() {
        Bukkit.getPluginManager().registerEvents(
                new BukkitEventListener(), instance);
        if (dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()) {
            Bukkit.getPluginManager().registerEvents(new BukkitEventListener.PaperAttackListener(), instance);
        }
        EntityTrackerListener.register();
    }

    private void registerPacketListener() {
        packetListener = PacketEvents.getAPI().getEventManager().registerListener(
                new NetworkPacketListener(), PacketListenerPriority.HIGHEST);
    }

    @Override
    public void disabled() {
        if (shuttingDown) {
            return;
        }
        shuttingDown = true;
        JavaPlugin plugin = instance;
        cleanup("queued packet handlers", PacketEventScheduler::shutdown);
        cleanup("PacketEvents listeners", this::unregisterPacketListener);
        cleanup("Bukkit listeners", () -> HandlerList.unregisterAll(plugin));
        cleanup("plugin messaging channels", () -> {
            plugin.getServer().getMessenger().unregisterIncomingPluginChannel(
                    plugin, "BungeeCord", proxyAlert);
            plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(
                    plugin, "BungeeCord");
        });
        cleanup("manual review", ManualReviewService::shutdown);
        cleanup("open menus", () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                org.bukkit.inventory.Inventory top = inventoryTop(player);
                if (top.getHolder()
                        instanceof dev.florium.anticheat.gui.AbstractGui) {
                    player.closeInventory();
                }
            }
        });
        cleanup("scheduled tasks", () -> PlatformScheduler.cancelAll(plugin));
        cleanup("transaction synchronization", dev.florium.anticheat.services.PlayerSyncService::shutdown);
        cleanup("runtime training", TrainCommand::shutdown);
        cleanup("commands", this::unregisterCommandHandlers);
        cleanup("monitor holograms", dev.florium.anticheat.services.MonitorHologramService::shutdown);
        cleanup("society database", Society::stop);
        cleanup("player profiles", Players::shutdown);
        cleanup("passive profile archive", dev.florium.anticheat.neural.PassiveProfileArchive::stop);
        cleanup("animated punishments", AnimatedPunishService::shutdown);
        cleanup("packet check registry", CheckEvents::clear);
        cleanup("entity cache", EntityCache::clear);
        cleanup("check manager", Checks::shutdown);
        cleanup("SaaS client", SaasClient::stop);
        cleanup("Discord HTTP client", dev.florium.anticheat.api.discord.DiscordWebhook::shutdown);
        cleanup("asynchronous scheduler", AsyncScheduler::shutdown);
        cleanup("network diagnostics", dev.florium.anticheat.network.NetworkDiagnostics::shutdown);
        terminatePacketEvents();
        cleanup("runtime statistics", this::resetRuntimeStatistics);
        MessageUtils.log("Florium successfully unloaded.", NamedTextColor.GREEN);
        instance = null;
        current = null;
    }

    private void unregisterCommandHandlers() {
        JavaPlugin plugin = instance;
        PluginCommand pluginCommand = plugin == null
                ? null : plugin.getCommand(command);
        if (pluginCommand != null) {
            pluginCommand.setExecutor(null);
            pluginCommand.setTabCompleter(null);
        }
    }

    public static org.bukkit.inventory.Inventory inventoryTop(Player player) {
        try {
            return (org.bukkit.inventory.Inventory) org.bukkit.inventory.InventoryView.class.getMethod("getTopInventory")
                    .invoke(player.getOpenInventory());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect open Florium menu", failure);
        }
    }

    private void unregisterPacketListener() {
        if (packetListener != null && PacketEvents.getAPI() != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(packetListener);
        }
        packetListener = null;
    }

    private void restoreOnlinePacketUsers() {
        var protocol = PacketEvents.getAPI().getProtocolManager();
        for (Player player : Bukkit.getOnlinePlayers()) {
            Object raw;
            try {
                raw = SpigotReflectionUtil.getChannel(player);
            } catch (RuntimeException failure) {
                instance.getLogger().log(java.util.logging.Level.WARNING,
                        "Could not resolve PacketEvents channel for " + player.getName(), failure);
                continue;
            }
            var channel = PlayerChannels.active(raw);
            if (channel == null) {
                instance.getLogger().warning("Could not restore PacketEvents channel for " + player.getName());
                continue;
            }
            ClientVersion clientVersion = ClientVersion.getById(
                    dev.florium.anticheat.compat.common.ServerCompatibility.get().supportsSimulation()
                            ? player.getProtocolVersion()
                            : PacketEvents.getAPI().getServerManager().getVersion().getProtocolVersion());
            Runnable restore = () -> restoreOnlinePacketUser(protocol, player, channel, clientVersion);
            if (channel.eventLoop().inEventLoop()) restore.run();
            else channel.eventLoop().execute(restore);
        }
    }

    /**
     * Runs after PacketEvents injected the channel (queued behind its own event-loop task),
     * so the stock late-injection user (null UUID) or a stale user from a previous load is
     * replaced without skipping handler injection.
     */
    private void restoreOnlinePacketUser(
            com.github.retrooper.packetevents.manager.protocol.ProtocolManager protocol,
            Player player,
            io.netty.channel.Channel channel,
            ClientVersion clientVersion) {
        if (!channel.isActive()) return;
        User existing = protocol.getUser(channel);
        if (existing != null
                && player.getUniqueId().equals(existing.getUUID())
                && existing.getChannel() == channel) {
            existing.setClientVersion(clientVersion);
            existing.setEntityId(player.getEntityId());
            protocol.setUser(channel, existing);
            protocol.setChannel(player.getUniqueId(), channel);
            return;
        }
        if (existing == null) {
            // PacketEvents skipped handler injection for this channel (it is no longer in the
            // network-manager list). A user without encoder/decoder handlers cannot track packets.
            instance.getLogger().warning("PacketEvents user missing for online player "
                    + player.getName() + "; packet tracking skipped");
            return;
        }
        User user = new User(
                channel,
                ConnectionState.PLAY,
                clientVersion,
                new UserProfile(player.getUniqueId(), player.getName()));
        user.setEntityId(player.getEntityId());
        protocol.setUser(channel, user);
        protocol.setChannel(player.getUniqueId(), channel);
    }

    private void terminatePacketEvents() {
        if (!packetEventsLoaded) {
            return;
        }
        try {
            cleanup("PacketEvents external callbacks and metrics", dev.florium.anticheat.network.packets.PacketEventsLifecycle::shutdown);
            PacketEvents.getAPI().terminate();
            if (!PacketEvents.getAPI().isTerminated()) {
                PacketEvents.getAPI().getInjector().uninject();
            }
        } catch (Throwable throwable) {
            instance.getLogger().log(Level.WARNING,
                    "Could not completely terminate PacketEvents during unload", throwable);
        } finally {
            packetEventsLoaded = false;
            packetListener = null;
            SpigotPacketEventsBuilder.clearBuildCache();
        }
    }

    private void cleanup(String component, Runnable action) {
        try {
            action.run();
        } catch (Throwable throwable) {
            JavaPlugin plugin = instance;
            if (plugin != null) {
                plugin.getLogger().log(Level.WARNING,
                    "Could not clean up " + component + " during unload", throwable);
            }
        }
    }

    public static JavaPlugin getInstance() {
        return instance;
    }

    public static ProxyAlertService getProxyAlert() {
        FloriumAC core = current;
        return core == null ? null : core.proxyAlert;
    }

}
