package dev.florium.anticheat;

import dev.florium.anticheat.api.config.CoreBranch;
import dev.florium.anticheat.api.config.SaasEndpoint;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class CoreDownload {
    private CoreDownload() {}

    static boolean updateAvailable(DownloadResponse response, String currentHash) throws IOException {
        if (response.statusCode() == 304) return false;
        if (response.statusCode() != 200) throw new IOException("SaaS returned HTTP " + response.statusCode());
        String remoteHash = response.header("X-Florium-Sha256");
        if (remoteHash == null || !remoteHash.matches("(?i)[0-9a-f]{64}")) {
            throw new IOException("SaaS response has no valid core SHA-256");
        }
        return !remoteHash.equalsIgnoreCase(currentHash);
    }

    /** Reads synchronously: startup must not depend on HTTP worker threads
     * loading classes through Paper's plugin class loader during onLoad. */
    static DownloadResponse httpDownload(
            URI uri, String token, String currentHash,
            int connectTimeout, int requestTimeout, long maximum,
            Consumer<String> progress
    ) throws IOException {
        return httpRequest(uri, token, currentHash, connectTimeout, requestTimeout, maximum,
                progress, "GET", false);
    }

    static DownloadResponse httpCheck(URI uri, String token, String currentHash,
                                      int connectTimeout, int requestTimeout) throws IOException {
        DownloadResponse response = httpRequest(uri, token, currentHash, connectTimeout,
                requestTimeout, Long.MAX_VALUE, ignored -> {}, "HEAD", true);
        // Older SaaS releases only accept GET. Read their headers without installing a JAR.
        return response.statusCode() == 405 || response.statusCode() == 501
                ? httpRequest(uri, token, currentHash, connectTimeout, requestTimeout,
                        Long.MAX_VALUE, ignored -> {}, "GET", true) : response;
    }

    private static DownloadResponse httpRequest(
            URI uri, String token, String currentHash, int connectTimeout, int requestTimeout,
            long maximum, Consumer<String> progress, String method, boolean headersOnly
    ) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) SaasEndpoint.require(uri).toURL().openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(Math.min(connectTimeout, requestTimeout));
        connection.setReadTimeout(requestTimeout);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "application/java-archive");
        connection.setRequestProperty("Connection", "close");
        if (currentHash != null) {
            connection.setRequestProperty("If-None-Match", "\"" + currentHash + "\"");
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestTimeout);
        try {
            int status = connection.getResponseCode();
            progress.accept("HTTP headers received: status=" + status);
            Map<String, String> headers = new HashMap<>();
            connection.getHeaderFields().forEach((name, values) -> {
                if (name != null && !values.isEmpty()) {
                    headers.put(name.toLowerCase(Locale.ROOT), values.get(0));
                }
            });
            if (status != 200 || headersOnly) {
                return new DownloadResponse(status, headers, new byte[0]);
            }
            long expected = parseLongHeader(headers.get("content-length"), -1);
            if (expected > maximum) {
                throw new IOException("Core JAR exceeds configured size limit: " + expected);
            }
            try (InputStream input = connection.getInputStream();
                 var output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                while (expected < 0 || total < expected) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new SocketTimeoutException("Core download deadline exceeded");
                    connection.setReadTimeout((int) Math.max(1,
                            TimeUnit.NANOSECONDS.toMillis(remaining)));
                    int length = expected < 0 ? buffer.length
                            : (int) Math.min(buffer.length, expected - total);
                    int read = input.read(buffer, 0, length);
                    if (read == -1) {
                        if (expected >= 0) throw new IOException(
                                "Unexpected EOF: received " + total + " / " + expected);
                        break;
                    }
                    total += read;
                    if (total > maximum) throw new IOException("Core JAR exceeds configured size limit");
                    output.write(buffer, 0, read);
                    if (total % (1024 * 1024) < read) {
                        progress.accept("Download progress: " + total + " / " + expected + " bytes");
                    }
                }
                progress.accept("Download complete: " + total + " bytes");
                return new DownloadResponse(status, headers, output.toByteArray());
            }
        } finally {
            connection.disconnect();
        }
    }

    static long parseLongHeader(String value, long fallback)
            throws IOException {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException failure) {
            throw new IOException("Invalid Content-Length from SaaS: " + value,
                    failure);
        }
    }

    record DownloadResponse(
            int statusCode,
            Map<String, String> headers,
            byte[] body
    ) {
        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    static URI updateUri(String baseUrl) {
        return updateUri(baseUrl, new CoreBranch(null));
    }

    static URI updateUri(String baseUrl, CoreBranch branch) {
        String normalized = SaasEndpoint.parse(baseUrl).toASCIIString().replaceFirst("/+$", "");
        return URI.create(normalized + branch.endpoint());
    }
}
