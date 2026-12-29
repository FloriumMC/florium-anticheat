package dev.florium.anticheat.saas;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.florium.anticheat.api.config.ServerReport;
import dev.florium.anticheat.api.config.ServerRoster;
import dev.florium.anticheat.api.config.ServerReport.Settings;
import dev.florium.anticheat.checks.Checks;
import dev.florium.anticheat.events.CheckEvents;
import dev.florium.anticheat.neural.NeuralCheckRegistry;
import dev.florium.anticheat.player.Players;
import dev.florium.anticheat.society.Society;
import dev.florium.anticheat.platform.PlatformScheduler;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.concurrent.CompletionStage;

final class ServerControlClient implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private final JavaPlugin plugin;
    private final HttpClient client;
    private final URI endpoint;
    private final String key;
    private PlatformScheduler.Task task;
    private volatile Connection current;
    private volatile String session;
    private volatile boolean overLimit;
    private volatile long blockedUntil;
    private boolean checksRunning;
    private volatile long licenseRevision;
    private final RosterSync roster = new RosterSync();

    private record Report(Set<UUID> members, CompletableFuture<JsonObject> body) { }

    void rosterChanged() { roster.changed(); }

    void authorizationLost(String sentSession) {
        if (java.util.Objects.equals(session, sentSession)) roster.invalidate();
    }

    String session() { return session; }
    boolean paused(UUID player) {
        return closed || blockedUntil > System.currentTimeMillis() || !roster.ready(player, System.nanoTime());
    }
    void backoff(long seconds) {
        long now = System.currentTimeMillis();
        if (now >= blockedUntil && !closed) plugin.getLogger().warning(
                "Daily cloud inference limit reached. Retrying in " + seconds + " seconds.");
        blockedUntil = now + Math.clamp(seconds, 1, 86_400) * 1_000L;
    }
    private volatile boolean closed;
    private final long[] tickTimes = new long[20];
    private int tickIndex;
    private int tickSamples;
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
        dev.florium.anticheat.api.config.SaasEndpoint.require(base);
        String scheme = "https".equalsIgnoreCase(base.getScheme()) ? "wss" : "ws";
        String prefix = base.getRawPath().replaceFirst("/+$", "");
        return URI.create(scheme + "://" + base.getRawAuthority() + prefix + "/v1/server/ws");
    }

    void start() {
        CheckEvents.bindLicense(roster);
        task = PlatformScheduler.repeatGlobal(plugin, this::tick, 1, 10);
    }

    private void tick() {
        if (closed) return;
        boolean active = roster.licensed();
        if (checksRunning != active) {
            checksRunning = active;
            if (active) {
                plugin.getLogger().info("Florium server session confirmed. Checks authorized.");
            } else {
                plugin.getLogger().warning("Florium checks paused. Waiting for an active server session within the player limit.");
                for (var profile : Players.all()) {
                    if (!profile.isOnline()) continue;
                    var player = profile.getPlayer();
                    PlatformScheduler.runEntity(plugin, player, () -> {
                        if (!profile.isOnline() || profile.getPlayer() != player) return;
                        profile.getMovementCheckRunner().reset();
                        profile.getUseEntityCancellation().clear();
                        NeuralCheckRegistry.boundary(player.getUniqueId());
                    });
                }
            }
        }
        long now = System.nanoTime();
        // Preserve the ten-second TPS average independently of roster refresh frequency.
        long elapsed = now - tickTimes[tickSamples < tickTimes.length ? 0 : tickIndex];
        double tps = tickSamples == 0 ? 20 : Math.min(20, tickSamples * 10_000_000_000.0 / Math.max(1, elapsed));
        tickTimes[tickIndex] = now;
        tickIndex = (tickIndex + 1) % tickTimes.length;
        tickSamples = Math.min(tickSamples + 1, tickTimes.length);
        Connection connection = current;
        if (connection != null && now - connection.lastReply > Duration.ofSeconds(35).toNanos()) {
            connection.disconnect("no reply for 35 seconds");
            connection = null;
        }
        if (connection != null) {
            if (roster.due(now)) connection.report(tps);
            return;
        }
        // Never race an HTTP renewal with a WebSocket rebind of the same lease.
        if (polling) return;
        if (httpFallback && now - retryAt < 0) {
            if (roster.due(now)) poll(tps);
            return;
        }
        var next = new Connection();
        current = next;
        var builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key);
        var lease = session;
        if (lease != null) builder.header("X-Florium-Session", lease);
        builder.buildAsync(endpoint, next)
                .whenComplete((socket, error) -> {
                    if (error != null) {
                        if (current == next && error instanceof WebSocketHandshakeException response &&
                                response.getResponse().statusCode() == 401) authorizationLost(lease);
                        next.disconnect(diagnostic(error));
                    } else if (closed || current != next) {
                        socket.abort();
                    } else {
                        PlatformScheduler.runGlobal(plugin, () -> next.report(tps));
                    }
                });
    }

    private Report snapshot(double tps) {
        roster.capturing(System.nanoTime());
        var server = plugin.getServer();
        var players = server.getOnlinePlayers().stream().map(org.bukkit.entity.Player::getUniqueId)
                .collect(Collectors.toUnmodifiableSet());
        ServerReport report = Checks.report(players.size(), server.getMaxPlayers(), tps);
        return new Report(players, CompletableFuture.supplyAsync(() -> {
            var body = JSON.toJsonTree(report).getAsJsonObject();
            var roster = new com.google.gson.JsonArray(players.size());
            for (var player : players) roster.add(ServerRoster.member(player, key));
            body.add("roster", roster);
            return body;
        }, Thread::startVirtualThread));
    }

    private void poll(double tps) {
        var report = snapshot(tps);
        polling = true;
        report.body().thenCompose(SaasClient::reportServer).thenAccept(body -> {
            if (!closed && httpFallback) receive(body, null, report.members());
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

    private synchronized void receive(JsonObject body, Connection source, Set<UUID> reported) {
        if (closed || (source == null ? !httpFallback : current != source)) return;
        long version = body.get("version").getAsLong();
        if (reported != null && !body.has("reported") && !body.has("license"))
            throw new IllegalArgumentException("Expected a server report acknowledgement");
        if (reported != null && session != null && !body.has("license"))
            throw new IllegalArgumentException("Expected a server license confirmation");
        if (body.has("license")) {
            var license = body.getAsJsonObject("license");
            session = license.get("session").getAsString();
            long revision = license.get("revision").getAsLong();
            if (licenseRevision != revision) {
                licenseRevision = revision;
                blockedUntil = 0;
            }
            boolean over = license.get("overLimit").getAsBoolean();
            if (over != overLimit) {
                overLimit = over;
                if (over) plugin.getLogger().warning("Florium checks paused. Online limit is "
                        + license.get("playerLimit").getAsInt() + " players.");
            }
        }
        if (reported != null && roster.acknowledged(reported, session != null, overLimit, System.nanoTime())) {
            SaasClient.controlReady(this, plugin);
        }
        if (body.has("society") && body.get("society").getAsBoolean()) {
            PlatformScheduler.runGlobal(plugin, this::uploadGraph);
        }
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
    public synchronized void close() {
        closed = true;
        roster.invalidate();
        if (task != null) task.cancel();
        Connection connection = current;
        if (connection != null) connection.disconnect("shutdown");
    }

    private final class Connection implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();
        private volatile WebSocket socket;
        private volatile long lastReply = System.nanoTime();
        private volatile Set<UUID> pending;

        @Override
        public void onOpen(WebSocket opened) {
            socket = opened;
            if (closed || current != this) opened.abort();
            else opened.request(1);
        }

        void report(double tps) {
            if (closed || current != this || pending != null || socket == null) return;
            var report = snapshot(tps);
            pending = report.members();
            report.body().thenCompose(value -> socket.sendText(JSON.toJson(value), true)).whenComplete((ignored, error) -> {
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
                    boolean acknowledged = pending != null && (body.has("reported") || body.has("license"));
                    receive(body, this, acknowledged ? pending : null);
                    if (acknowledged) {
                        pending = null;
                        if (httpFallback) plugin.getLogger().info("Server WebSocket restored. Settings HTTP polling stopped.");
                        httpWarned = false;
                        lastReply = System.nanoTime();
                        httpFallback = false;
                    }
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
            if (current == this && code == 1008) roster.invalidate();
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
                roster.changed();
                current = null;
            }
            if (socket != null) socket.abort();
        }
    }
}
