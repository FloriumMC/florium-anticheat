package dev.florium.anticheat.saas.socket;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.platform.PlatformScheduler;
import dev.florium.anticheat.player.Players;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ServerPresenceClient implements AutoCloseable {

    private static final int CONNECTION_LOST_TIMEOUT_SECONDS = 45;
    private static final int INITIAL_RECONNECT_DELAY_SECONDS = 2;
    private static final int MAX_RECONNECT_DELAY_SECONDS = 60;
    private static final long PRESENCE_INTERVAL_SECONDS = 10;
    private static final long MAX_ICON_BYTES = 256_000;

    private static final Gson GSON = new Gson();
    private final JavaPlugin plugin;
    private final URI endpoint;
    private final String apiKey;
    private final ScheduledExecutorService reconnectScheduler =
            Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "presense_reconncet");
                thread.setDaemon(true);
                return thread;
            });
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean();
    private final AtomicBoolean outageWarningLogged = new AtomicBoolean();
    private final AtomicBoolean connectedBefore = new AtomicBoolean();
    private final AtomicInteger reconnectDelaySeconds =
            new AtomicInteger(INITIAL_RECONNECT_DELAY_SECONDS);

    private volatile WSClient connection;
    private volatile ScheduledFuture<?> telemetryTask;

    public ServerPresenceClient(
            JavaPlugin plugin,
            URI endpoint,
            String apiKey
    ) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin must not be null");
        }
        if (endpoint == null
                || (!"ws".equalsIgnoreCase(endpoint.getScheme()) && !"wss".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("Presence endpoint must use wss://");
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("API key must not be empty");
        }
        this.plugin = plugin;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
    }

    public void start() {
        if (closed.get()) {
            throw new IllegalStateException(
                    "Presence client has already been closed");
        }
        if (started.compareAndSet(false, true)) {
            connect();
        }
    }

    private synchronized void connect() {
        if (closed.get() || !started.get()) {
            return;
        }

        stopTelemetry();
        WSClient previous = connection;
        connection = null;
        if (previous != null && !previous.isClosed()) {
            previous.close(1000, "Reconnecting");
        }

        if (closed.get()) {
            return;
        }

        WSClient next = new WSClient(
                endpoint,
                apiKey,
                this::handleOpen,
                this::handleMessage,
                this::handleError,
                this::handleClose);
        next.setConnectionLostTimeout(CONNECTION_LOST_TIMEOUT_SECONDS);
        connection = next;
        try {
            next.connect();
        } catch (RuntimeException failure) {
            handleError(next, failure);
        }
    }

    private void handleOpen(WSClient source) {
        if (closed.get() || connection != source) {
            source.close(1000, "Plugin disabled");
            return;
        }

        reconnectDelaySeconds.set(INITIAL_RECONNECT_DELAY_SECONDS);
        boolean wasUnavailable = outageWarningLogged.getAndSet(false);
        if (connectedBefore.compareAndSet(false, true)) {
            plugin.getLogger().info(
                    "Florium server presence connected to the panel!");
        } else if (wasUnavailable) {
            plugin.getLogger().info(
                    "Florium server presence connection restored.");
        }
        startTelemetry();
    }

    private void handleMessage(String message) { // on get websocket message
        if (closed.get()) {
            return;
        }

        JsonObject data;

        try {
            data = JsonParser.parseString(message).getAsJsonObject();
        } catch (RuntimeException e) {
            plugin.getLogger().warning("Could not read a server setting");
            return;
        }

        JsonElement type = data.get("type");
        if (type == null || !type.isJsonPrimitive()) {
            return;
        }

        String messageType = type.getAsString();

        if ("test_broadcast".equals(messageType)) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (closed.get() || !plugin.isEnabled()) {
                    return;
                }

                Bukkit.broadcastMessage("Florium is work");
            });
            return;
        }

        if (!"settings".equals(messageType)) {
            return;
        }

        JsonElement setting = data.get("anticheat_enabled");
        if (setting == null || !setting.isJsonPrimitive()
                || !setting.getAsJsonPrimitive().isBoolean()) {
            return;
        }

        boolean enabled = setting.getAsBoolean();

        PlatformScheduler.runGlobal(plugin, () -> {
            if (closed.get() || !plugin.isEnabled()) {
                return;
            }

            if (CheckEvents.isRemoteEnabled() == enabled) {
                return;
            }

            CheckEvents.setRemoteEnabled(enabled);
            if (!enabled) {
                for (var profile : Players.all()) {
                    PlatformScheduler.runEntity(plugin, profile.getPlayer(),
                            profile.getMovementCheckRunner()::reset);
                }
            }
            plugin.getLogger().info("Anti-cheat was " + (enabled ? "enabled" : "disabled") + " from the panel");
        });
    }

    private void startTelemetry() {
        stopTelemetry();
        try {
            telemetryTask = reconnectScheduler.scheduleWithFixedDelay(
                    this::sendTelemetry,
                    0,
                    PRESENCE_INTERVAL_SECONDS,
                    TimeUnit.SECONDS);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void stopTelemetry() {
        ScheduledFuture<?> task = telemetryTask;
        telemetryTask = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void sendTelemetry() {
        WSClient source = connection;
        if (closed.get() || source == null || !source.isOpen()
                || !plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (closed.get() || !plugin.isEnabled()
                        || connection != source || !source.isOpen()) {
                    return;
                }

                JsonObject presence = new JsonObject(); // 123
                presence.addProperty("type", "presence");
                presence.addProperty("motd", plugin.getServer().getMotd());
                presence.addProperty(
                        "online_players",
                        plugin.getServer().getOnlinePlayers().size());
                presence.addProperty(
                        "max_players",
                        plugin.getServer().getMaxPlayers());
                String icon = readServerIcon();
                if (icon != null) {
                    presence.addProperty("icon", icon);
                }
                source.sendMessage(GSON.toJson(presence));
            });
        } catch (IllegalStateException ignored) {
        }
    }

    private String readServerIcon() {
        Path iconPath = plugin.getServer()
                .getWorldContainer()
                .toPath()
                .resolve("server-icon.png");
        try {
            if (!Files.isRegularFile(iconPath)
                    || Files.size(iconPath) > MAX_ICON_BYTES) {
                return null;
            }
            byte[] iconBytes = Files.readAllBytes(iconPath);
            if (iconBytes.length > MAX_ICON_BYTES
                    || iconBytes.length < 8
                    || iconBytes[0] != (byte) 0x89
                    || iconBytes[1] != 'P'
                    || iconBytes[2] != 'N'
                    || iconBytes[3] != 'G') {
                return null;
            }
            return "data:image/png;base64,"
                    + Base64.getEncoder().encodeToString(iconBytes);
        } catch (IOException | SecurityException ignored) {
            return null;
        }
    }

    private void handleError(WSClient source, Exception failure) {
        if (closed.get() || connection != source) {
            return;
        }

        if (outageWarningLogged.compareAndSet(false, true)) {
            plugin.getLogger().warning("Florium server presence is unavailable; reconnecting " + "(" + failure.getClass().getSimpleName() + ").");
        }
        scheduleReconnect();
    }

    private void handleClose(WSClient source) {
        if (connection != source) {
            return;
        }
        connection = null;
        stopTelemetry();
        if (closed.get()) {
            return;
        }

        if (outageWarningLogged.compareAndSet(false, true)) {
            plugin.getLogger().warning("Florium server presence connection closed; reconnecting.");
        }
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        if (closed.get()
                || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }

        int delay = reconnectDelaySeconds.getAndUpdate(
                current -> Math.min(
                        current * 2, MAX_RECONNECT_DELAY_SECONDS));
        try {
            reconnectScheduler.schedule(() -> {
                reconnectScheduled.set(false);
                if (closed.get()) {
                    return;
                }

                WSClient current = connection;
                if (current != null && current.isOpen()) {
                    return;
                }
                if (current != null) {
                    connection = null;
                    if (!current.isClosed()) {
                        current.close(1000, "Reconnecting");
                    }
                }
                connect();
            }, delay, TimeUnit.SECONDS);
        } catch (RejectedExecutionException ignored) {
        }
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }

        stopTelemetry();
        reconnectScheduler.shutdownNow();
        WSClient current = connection;
        connection = null;
        if (current != null) current.shutdown();
    }
}
