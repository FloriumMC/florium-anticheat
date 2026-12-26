package dev.florium.anticheat.saas;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.florium.anticheat.api.config.ServerReport;
import dev.florium.anticheat.api.config.ServerReport.Settings;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.platform.PlatformScheduler;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.concurrent.CompletionStage;

final class ServerControlClient implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private final JavaPlugin plugin;
    private final HttpClient client;
    private final URI endpoint;
    private final String key;
    private PlatformScheduler.Task task;
    private volatile Connection current;
    private volatile boolean closed;
    private long previousTick;
    private volatile boolean httpFallback;
    private volatile boolean polling;
    private volatile boolean httpWarned;
    private volatile long retryAt;
    private long latestVersion = -1;
    private volatile boolean uploadingGraph;
    private long lastGraph;

    ServerControlClient(JavaPlugin plugin, HttpClient client, URI endpoint, String key) {
        this.plugin = plugin;
        this.client = client;
        this.endpoint = endpoint;
        this.key = key;
    }

    static URI endpoint(URI base) {
        String scheme = switch (base.getScheme().toLowerCase(java.util.Locale.ROOT)) {
            case "http" -> "ws";
            case "https" -> "wss";
            default -> throw new IllegalArgumentException("Expected HTTP or HTTPS");
        };
        if (base.getHost() == null || base.getUserInfo() != null
                || base.getFragment() != null || base.getQuery() != null) {
            throw new IllegalArgumentException("Invalid SaaS URL");
        }
        String prefix = base.getRawPath().replaceFirst("/+$", "");
        return URI.create(scheme + "://" + base.getRawAuthority() + prefix + "/v1/server/ws");
    }

    void start() {
        task = PlatformScheduler.repeatGlobal(plugin, this::tick, 1, 200);
    }

    private void tick() {
        if (closed) return;
        long now = System.nanoTime();
        double tps = previousTick == 0 ? 20 : Math.min(20, 200_000_000_000.0 / Math.max(1, now - previousTick));
        previousTick = now;
        Connection connection = current;
        if (connection != null && now - connection.lastReply > Duration.ofSeconds(35).toNanos()) {
            connection.disconnect("no reply for 35 seconds");
            connection = null;
        }
        if (httpFallback && !polling) poll(tps);
        if (connection != null) {
            connection.report(tps);
            return;
        }

        if (httpFallback && now - retryAt < 0) return;
        var next = new Connection();
        current = next;
        client.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key)
                .buildAsync(endpoint, next)
                .whenComplete((socket, error) -> {
                    if (error != null) {
                        next.disconnect(diagnostic(error));
                    } else if (closed || current != next) {
                        socket.abort();
                    } else {
                        PlatformScheduler.runGlobal(plugin, () -> next.report(tps));
                    }
                });
    }

    private ServerReport snapshot(double tps) {
        var server = plugin.getServer();
        return Checks.report(server.getOnlinePlayers().size(), server.getMaxPlayers(), tps);
    }

    private void poll(double tps) {
        var report = snapshot(tps);
        polling = true;
        SaasClient.reportServer(report).thenAccept(body -> {
            if (!closed && httpFallback) receive(body, null);
        }).whenComplete((ignored, error) -> {
            polling = false;
            if (closed || !httpFallback) return;
            if (error == null) {
                httpWarned = false;
            } else if (!httpWarned) {
                httpWarned = true;
                plugin.getLogger().warning("Settings HTTP fallback failed (" + diagnostic(error) + "). Retrying.");
            }
        });
    }

    private void uploadGraph() {
        long now = System.nanoTime();
        if (closed || uploadingGraph || lastGraph != 0 && now - lastGraph < Duration.ofSeconds(5).toNanos()) return;
        lastGraph = now;
        var snapshot = Society.graph(plugin);
        uploadingGraph = true;
        snapshot.thenComposeAsync(graph -> closed
                ? java.util.concurrent.CompletableFuture.completedFuture(null) : SaasClient.reportSociety(graph))
                .whenComplete((ignored, failure) -> {
                    uploadingGraph = false;
                    if (!closed && failure != null) plugin.getLogger().warning(
                            "Could not send Society graph (" + diagnostic(failure) + ")");
                });
    }

    private void receive(JsonObject body, Connection source) {
        if (body.has("society") && body.get("society").getAsBoolean()) {
            PlatformScheduler.runGlobal(plugin, this::uploadGraph);
        }
        long version = body.get("version").getAsLong();
        if (!body.has("rules")) return;
        Settings settings = JSON.fromJson(body, Settings.class);
        PlatformScheduler.runGlobal(plugin, () -> {
            if (closed || version < latestVersion) return;
            if (source == null ? !httpFallback : current != source) return;
            Checks.applySettings(settings);
            latestVersion = version;
        });
    }

    private static String diagnostic(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof WebSocketHandshakeException handshake) return "HTTP " + handshake.getResponse().statusCode();
        if (error instanceof SaasClient.HttpFailure response) return "HTTP " + response.status;
        return error.getClass().getSimpleName();
    }

    @Override
    public void close() {
        closed = true;
        if (task != null) task.cancel();
        Connection connection = current;
        if (connection != null) connection.disconnect("shutdown");
    }

    private final class Connection implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();
        private volatile WebSocket socket;
        private volatile long lastReply = System.nanoTime();
        private volatile boolean sending;

        @Override
        public void onOpen(WebSocket opened) {
            socket = opened;
            if (closed || current != this) opened.abort();
            else opened.request(1);
        }

        void report(double tps) {
            if (closed || current != this || sending || socket == null) return;
            var report = snapshot(tps);
            sending = true;
            socket.sendText(JSON.toJson(report), true).whenComplete((ignored, error) -> {
                sending = false;
                if (error != null) disconnect(diagnostic(error));
            });
        }

        @Override
        public CompletionStage<?> onText(WebSocket source, CharSequence data, boolean last) {
            if (closed || current != this || buffer.length() + data.length() > 512 * 1024) {
                disconnect("stale connection or oversized settings");
                return null;
            }
            buffer.append(data);
            if (last) {
                try {
                    var body = JsonParser.parseString(buffer.toString()).getAsJsonObject();
                    buffer.setLength(0);
                    receive(body, this);
                    if (httpFallback) plugin.getLogger().info("Server WebSocket restored. Settings HTTP polling stopped.");
                    httpWarned = false;
                    lastReply = System.nanoTime();
                    httpFallback = false;
                } catch (RuntimeException invalid) {
                    disconnect("invalid settings: " + diagnostic(invalid));
                    return null;
                }
            }
            source.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket source, int code, String reason) {
            disconnect("close code " + code);
            return null;
        }

        @Override
        public void onError(WebSocket source, Throwable error) {
            disconnect(diagnostic(error));
        }

        void disconnect(String cause) {
            if (current == this) {
                retryAt = System.nanoTime() + Duration.ofMinutes(1).toNanos();
                if (!closed && !httpFallback) {
                    httpFallback = true;
                    plugin.getLogger().warning("Server WebSocket offline (" + cause
                            + "). Switching to HTTP settings sync. Retrying WebSocket in 60 seconds.");
                }
                current = null;
            }
            if (socket != null) socket.abort();
        }
    }
}
