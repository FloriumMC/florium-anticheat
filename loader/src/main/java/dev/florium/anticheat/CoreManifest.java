package dev.florium.anticheat;

import dev.florium.anticheat.api.config.CoreBranch;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

record CoreManifest(Entry current, Entry previous) {
    private static final URI SOURCE = URI.create(
            "https://raw.githubusercontent.com/FloriumMC/florium-anticheat/core-releases/");

    static URI source(CoreBranch branch) {
        return branch.main() ? SOURCE.resolve("floriumac-core.sha256") : null;
    }

    static CoreManifest fetch(CoreBranch branch) throws IOException {
        URI uri = source(branch);
        if (uri == null) return null;
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("GitHub core manifest returned HTTP " + status);
            try (var input = connection.getInputStream()) {
                return parse(new String(input.readNBytes(215), StandardCharsets.US_ASCII));
            }
        } finally {
            connection.disconnect();
        }
    }

    record Entry(String hash, String commit) {
        static Entry parse(String line) throws IOException {
            if (!line.matches("(?i)[a-f0-9]{64} [a-f0-9]{40}")) {
                throw new IOException("Invalid GitHub core hash or commit");
            }
            return new Entry(line.substring(0, 64), line.substring(65));
        }
    }

    static CoreManifest parse(String text) throws IOException {
        String[] lines = text.replaceFirst("\\r?\\n\\z", "").split("\\r?\\n", -1);
        if (lines.length > 2) throw new IOException("Too many GitHub core entries");
        return new CoreManifest(Entry.parse(lines[0]), lines.length == 2 ? Entry.parse(lines[1]) : null);
    }

    void requireCurrent(String actual) throws IOException {
        if (!current.hash().equalsIgnoreCase(actual)) {
            throw new IOException("Core SHA-256 differs from GitHub: expected " + current.hash() + ", got " + actual);
        }
    }

    String requireTrusted(String actual) throws IOException {
        if (current.hash().equalsIgnoreCase(actual)) return current.commit();
        if (previous != null && previous.hash().equalsIgnoreCase(actual)) return previous.commit();
        throw new IOException("Untrusted cached core SHA-256: " + actual);
    }
}
