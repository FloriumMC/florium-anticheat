package dev.florium.anticheat.saas;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.florium.anticheat.api.config.ServerReport.Settings;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.platform.PlatformScheduler;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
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
    private volatile boolean warned;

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
            connection.disconnect();
            connection = null;
        }
        if (connection != null) {
            connection.report(tps);
            return;
        }

        var next = new Connection();
        current = next;
        client.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key)
                .buildAsync(endpoint, next)
                .whenComplete((socket, error) -> {
                    if (error != null) {
                        next.disconnect();
                    } else if (closed || current != next) {
                        socket.abort();
                    } else {
                        PlatformScheduler.runGlobal(plugin, () -> next.report(tps));
                    }
                });
    }

    @Override
    public void close() {
        closed = true;
        if (task != null) task.cancel();
        Connection connection = current;
        if (connection != null) connection.disconnect();
    }

    private final class Connection implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();
        private volatile WebSocket socket;
        private volatile long lastReply = System.nanoTime();
        private volatile boolean sending;
        private long latestVersion = -1;

        @Override
        public void onOpen(WebSocket opened) {
            socket = opened;
            if (closed || current != this) opened.abort();
            else opened.request(1);
        }

        void report(double tps) {
            if (closed || current != this || sending || socket == null) return;
            var server = plugin.getServer();
            var report = Checks.report(server.getOnlinePlayers().size(), server.getMaxPlayers(), tps);
            sending = true;
            socket.sendText(JSON.toJson(report), true).whenComplete((ignored, error) -> {
                sending = false;
                if (error != null) disconnect();
            });
        }

        @Override
        public CompletionStage<?> onText(WebSocket source, CharSequence data, boolean last) {
            if (closed || current != this || buffer.length() + data.length() > 512 * 1024) {
                disconnect();
                return null;
            }
            buffer.append(data);
            if (last) {
                try {
                    var body = JsonParser.parseString(buffer.toString()).getAsJsonObject();
                    buffer.setLength(0);
                    long version = body.get("version").getAsLong();
                    if (body.has("rules") && version >= latestVersion) {
                        Settings settings = JSON.fromJson(body, Settings.class);
                        latestVersion = version;
                        PlatformScheduler.runGlobal(plugin, () -> {
                            if (!closed && current == this) Checks.applySettings(settings);
                        });
                    }
                    lastReply = System.nanoTime();
                    warned = false;
                } catch (RuntimeException invalid) {
                    disconnect();
                    return null;
                }
            }
            source.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket source, int code, String reason) {
            disconnect();
            return null;
        }

        @Override
        public void onError(WebSocket source, Throwable error) {
            disconnect();
        }

        void disconnect() {
            if (current == this) {
                current = null;
                if (!closed && !warned) {
                    warned = true;
                    plugin.getLogger().warning("Server WebSocket offline. Check saas.url, WebSocket upgrade and token. Retrying.");
                }
            }
            if (socket != null) socket.abort();
        }
    }
}
