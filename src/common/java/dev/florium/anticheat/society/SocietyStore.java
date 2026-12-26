package dev.florium.anticheat.society;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.florium.anticheat.society.Society.Profile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One SQLite connection, owned exclusively by the IO worker. Game threads submit snapshots, never JDBC operations. */
final class SocietyStore implements AutoCloseable {
    enum Signal { NEAR, MOVING, TRANSFER, ASSIST, HIT, KILL }
    private record Identity(String name, String texture, long seen) { }
    private record Pair(UUID a, UUID b) {
        static Pair of(UUID a, UUID b) { return a.compareTo(b) < 0 ? new Pair(a, b) : new Pair(b, a); }
    }

    private static final class Delta {
        final long[] counts = new long[6];
        long lastSeen;
        void merge(Delta other) {
            for (int i = 0; i < counts.length; i++) counts[i] += other.counts[i];
            lastSeen = Math.max(lastSeen, other.lastSeen);
        }
    }

    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("Florium-Society-IO").factory());
    final NeighbourIndex neighbours = new NeighbourIndex();
    private final Logger log;
    private final Path path;
    private Connection db;
    private Map<UUID, Identity> players = new HashMap<>();
    private Map<Pair, Delta> changes = new HashMap<>();
    private boolean closed;

    SocietyStore(Path path, Logger log) {
        this.path = path.toAbsolutePath();
        this.log = log;
        io.scheduleWithFixedDelay(this::save, 0, 10, TimeUnit.SECONDS);
    }

    synchronized void enqueue(Runnable action) {
        if (!closed) io.execute(() -> {
            try { action.run(); }
            catch (RuntimeException failure) { log.log(Level.WARNING, "Society sample failed", failure); }
        });
    }

    synchronized void remember(UUID id, String name, String texture) {
        if (!closed) players.put(id, new Identity(name, texture, System.currentTimeMillis()));
    }

    synchronized void record(UUID first, UUID second, Signal signal, long now) {
        if (first.equals(second)) return;
        Delta delta = changes.computeIfAbsent(Pair.of(first, second), ignored -> new Delta());
        if (signal == Signal.NEAR || signal == Signal.MOVING) {
            delta.counts[Signal.NEAR.ordinal()] += Society.SAMPLE_SECONDS;
            if (signal == Signal.MOVING) delta.counts[signal.ordinal()] += Society.SAMPLE_SECONDS;
        } else {
            delta.counts[signal.ordinal()]++;
        }
        delta.lastSeen = Math.max(delta.lastSeen, now);
    }

    synchronized CompletableFuture<Profile> lookup(UUID id, String name) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Society is closed"));
        return CompletableFuture.supplyAsync(() -> {
            try {
                flush();
                return read(id, name);
            } catch (Exception failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, io);
    }

    // Expose only the texture key, never the signed property, URL, or profile UUID.
    private static final Pattern SKIN = Pattern.compile("https?://textures[.]minecraft[.]net/texture/([a-f0-9]{40,64})");

    static String skinKey(String texture) {
        if (texture == null || texture.length() > 16384) return null;
        try {
            var json = JsonParser.parseString(new String(Base64.getDecoder().decode(texture), StandardCharsets.UTF_8));
            var url = json.getAsJsonObject().getAsJsonObject("textures").getAsJsonObject("SKIN").get("url");
            var match = SKIN.matcher(url.getAsString());
            return match.matches() ? match.group(1) : null;
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private record Node(long id, UUID uuid, String name, String skin) { }
    private record Edge(Node a, Node b, long score) { }

    record Graph(List<Node> nodes, List<Edge> edges) {
        static final Graph TOO_LARGE = new Graph(List.of(), List.of());

        static JsonObject limitNotice() {
            var result = new JsonObject();
            result.addProperty("tooLarge", true);
            return result;
        }

        Map<UUID, List<UUID>> peers(Set<UUID> online) {
            Map<UUID, List<UUID>> peers = new HashMap<>();
            for (var edge : edges) {
                UUID a = edge.a.uuid, b = edge.b.uuid;
                if (!online.contains(a) || !online.contains(b)) continue;
                peers.computeIfAbsent(a, ignored -> new ArrayList<>()).add(b);
                peers.computeIfAbsent(b, ignored -> new ArrayList<>()).add(a);
            }
            return peers;
        }

        JsonObject export(Set<UUID> excluded, Map<UUID, Set<UUID>> hidden) {
            var result = new JsonObject();
            var players = new JsonArray();
            var links = new JsonArray();
            result.add("players", players);
            result.add("links", links);
            for (var n : nodes) {
                if (excluded.contains(n.uuid)) continue;
                var row = new JsonArray(3);
                row.add(n.id);
                row.add(n.name);
                if (n.skin != null) row.add(n.skin);
                players.add(row);
            }
            for (var edge : edges) {
                UUID left = edge.a.uuid, right = edge.b.uuid;
                if (excluded.contains(left) || excluded.contains(right)
                        || hidden.getOrDefault(left, Set.of()).contains(right)
                        || hidden.getOrDefault(right, Set.of()).contains(left)) continue;
                var row = new JsonArray(3);
                row.add(edge.a.id);
                row.add(edge.b.id);
                row.add(edge.score);
                links.add(row);
            }
            return result;
        }
    }

    synchronized CompletableFuture<Graph> graph() {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Society is closed"));
        return CompletableFuture.supplyAsync(() -> {
            try {
                flush();
                // Do not materialise an unbounded history when the panel cannot accept it.
                try (var sql = db.createStatement();
                     var rows = sql.executeQuery("SELECT (SELECT count(*) FROM players), (SELECT count(*) FROM links)")) {
                    if (rows.next() && (rows.getLong(1) > 50_000 || rows.getLong(2) > 150_000)) return Graph.TOO_LARGE;
                }
                Map<Long, Node> ids = new java.util.LinkedHashMap<>();
                try (var sql = db.createStatement();
                     var rows = sql.executeQuery("SELECT id,uuid,name,skin FROM players ORDER BY id")) {
                    while (rows.next()) {
                        long key = rows.getLong(1);
                        ids.put(key, new Node(key, UUID.fromString(rows.getString(2)), rows.getString(3), rows.getString(4)));
                    }
                }
                var edges = new ArrayList<Edge>();
                long now = System.currentTimeMillis();
                try (var sql = db.createStatement();
                     var rows = sql.executeQuery("SELECT a,b,strength,last_seen FROM links")) {
                    while (rows.next()) {
                        double probability = SocietyRecord.fade(rows.getDouble(3), rows.getLong(4), now);
                        edges.add(new Edge(ids.get(rows.getLong(1)), ids.get(rows.getLong(2)), Math.round(probability * 1000)));
                    }
                }
                return new Graph(List.copyOf(ids.values()), edges);
            } catch (Exception failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, io);
    }

    private void connect() throws Exception {
        if (db != null) return;
        Files.createDirectories(path.getParent());
        // Paper supplies sqlite-jdbc. Keep native binaries out of the plugin JAR.
        Class.forName("org.sqlite.JDBC");
        var connection = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (var sql = connection.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA synchronous=NORMAL");
            sql.execute("PRAGMA foreign_keys=ON");
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS players(
                        id INTEGER PRIMARY KEY, uuid TEXT NOT NULL UNIQUE,
                        name TEXT NOT NULL COLLATE NOCASE, texture TEXT, skin TEXT, seen INTEGER NOT NULL)
                    """);
            sql.execute("CREATE INDEX IF NOT EXISTS by_name ON players(name, seen DESC)");
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS links(
                        a INTEGER NOT NULL REFERENCES players(id), b INTEGER NOT NULL REFERENCES players(id),
                        nearby INTEGER NOT NULL, moving INTEGER NOT NULL, transfers INTEGER NOT NULL,
                        assists INTEGER NOT NULL, hits INTEGER NOT NULL, kills INTEGER NOT NULL,
                        last_seen INTEGER NOT NULL, strength REAL NOT NULL, PRIMARY KEY(a,b)) WITHOUT ROWID
                    """);
            sql.execute("CREATE INDEX IF NOT EXISTS reverse_links ON links(b,a)");
        } catch (Exception failure) {
            connection.close();
            throw failure;
        }
        db = connection;
    }

    private void save() {
        try {
            flush();
        } catch (Exception | LinkageError failure) {
            log.log(Level.SEVERE, "Could not save local Society profiles", failure);
        }
    }

    private void flush() throws Exception {
        connect();
        Map<UUID, Identity> identities;
        Map<Pair, Delta> batch;
        synchronized (this) {
            if (changes.isEmpty() && players.isEmpty()) return;
            identities = players;
            batch = changes;
            players = new HashMap<>();
            changes = new HashMap<>();
        }
        try {
            db.setAutoCommit(false);
            writePlayers(identities);
            writeLinks(batch);
            db.commit();
        } catch (SQLException | RuntimeException failure) {
            synchronized (this) {
                identities.forEach(players::putIfAbsent);
                batch.forEach((key, delta) -> changes.computeIfAbsent(key, ignored -> new Delta()).merge(delta));
            }
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
    }

    private void writePlayers(Map<UUID, Identity> identities) throws SQLException {
        if (identities.isEmpty()) return;
        try (var sql = db.prepareStatement("""
                INSERT INTO players(uuid,name,texture,skin,seen) VALUES(?,?,?,?,?)
                ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,
                texture=coalesce(excluded.texture,players.texture),
                skin=CASE WHEN excluded.texture IS NULL THEN players.skin ELSE excluded.skin END, seen=excluded.seen
                """)) {
            for (var entry : identities.entrySet()) {
                var player = entry.getValue();
                sql.setString(1, entry.getKey().toString());
                sql.setString(2, player.name());
                sql.setString(3, player.texture());
                sql.setString(4, skinKey(player.texture()));
                sql.setLong(5, player.seen());
                sql.addBatch();
            }
            sql.executeBatch();
        }
    }

    private static long playerId(UUID id, Map<UUID, Long> ids, PreparedStatement lookup) throws SQLException {
        var known = ids.get(id);
        if (known != null) return known;
        lookup.setString(1, id.toString());
        try (var rows = lookup.executeQuery()) {
            if (!rows.next()) throw new SQLException("Missing Society profile");
            long key = rows.getLong(1);
            ids.put(id, key);
            return key;
        }
    }

    private void writeLinks(Map<Pair, Delta> batch) throws SQLException {
        if (batch.isEmpty()) return;
        Map<UUID, Long> ids = new HashMap<>();
        try (var lookup = db.prepareStatement("SELECT id FROM players WHERE uuid=?");
             var previous = db.prepareStatement("SELECT strength,last_seen FROM links WHERE a=? AND b=?");
             var sql = db.prepareStatement("""
                INSERT INTO links(a,b,nearby,moving,transfers,assists,hits,kills,last_seen,strength)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(a,b) DO UPDATE SET nearby=nearby+excluded.nearby, moving=moving+excluded.moving,
                transfers=transfers+excluded.transfers, assists=assists+excluded.assists,
                hits=hits+excluded.hits, kills=kills+excluded.kills, last_seen=max(last_seen,excluded.last_seen),
                strength=excluded.strength
                """)) {
            int queued = 0;
            for (var entry : batch.entrySet()) {
                long a = playerId(entry.getKey().a(), ids, lookup);
                long b = playerId(entry.getKey().b(), ids, lookup);
                var delta = entry.getValue();
                var counts = delta.counts;
                previous.setLong(1, a);
                previous.setLong(2, b);
                double prior;
                try (var rows = previous.executeQuery()) {
                    prior = rows.next() ? SocietyRecord.fade(rows.getDouble(1), rows.getLong(2), delta.lastSeen) : 0;
                }
                sql.setLong(1, a);
                sql.setLong(2, b);
                for (int i = 0; i < counts.length; i++) sql.setLong(i + 3, counts[i]);
                sql.setLong(9, delta.lastSeen);
                sql.setDouble(10, SocietyRecord.update(prior, counts[0], counts[1], counts[2], counts[3], counts[4], counts[5]));
                sql.addBatch();
                if (++queued % 1024 == 0) sql.executeBatch();
            }
            if (queued % 1024 != 0) sql.executeBatch();
        }
    }

    private Profile read(UUID id, String name) throws SQLException {
        long key;
        try (PreparedStatement query = db.prepareStatement(id == null
                ? "SELECT id,uuid,name FROM players WHERE name=? ORDER BY seen DESC,id DESC LIMIT 1"
                : "SELECT id,uuid,name FROM players WHERE uuid=?")) {
            query.setString(1, id == null ? name : id.toString());
            try (var result = query.executeQuery()) {
                if (!result.next()) return null;
                key = result.getLong(1);
                id = UUID.fromString(result.getString(2));
                name = result.getString(3);
            }
        }
        var rows = new ArrayList<SocietyRecord>();
        try (var query = db.prepareStatement("""
                SELECT p.uuid,p.name,p.texture,l.nearby,l.moving,l.transfers,l.assists,l.hits,l.kills,l.last_seen,l.strength
                FROM links l JOIN players p ON p.id=CASE WHEN l.a=? THEN l.b ELSE l.a END
                WHERE l.a=? OR l.b=?
                """)) {
            for (int i = 1; i <= 3; i++) query.setLong(i, key);
            try (var rs = query.executeQuery()) {
                while (rs.next()) rows.add(new SocietyRecord(UUID.fromString(rs.getString(1)), rs.getString(2),
                        rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7),
                        rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getDouble(11)));
            }
        }
        long now = System.currentTimeMillis();
        rows.sort(Comparator.comparingDouble((SocietyRecord row) -> row.probability(now)).reversed()
                .thenComparing(SocietyRecord::name, String.CASE_INSENSITIVE_ORDER));
        return new Profile(id, name, List.copyOf(rows));
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        io.execute(() -> {
            save();
            if (db != null) try { db.close(); }
            catch (SQLException failure) { log.log(Level.WARNING, "Could not close Society", failure); }
        });
        io.shutdown();
        try {
            if (!io.awaitTermination(10, TimeUnit.SECONDS)) log.warning("Society is still flushing profiles");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
